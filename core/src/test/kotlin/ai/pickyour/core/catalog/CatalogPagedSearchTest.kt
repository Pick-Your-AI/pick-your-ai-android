package ai.pickyour.core.catalog

import ai.pickyour.core.preview.PreviewCatalogBrowser
import ai.pickyour.core.preview.PreviewCatalogItem
import ai.pickyour.core.preview.PreviewCatalogKinds
import ai.pickyour.core.preview.PreviewCatalogSort
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CatalogPagedSearchTest {
    private val hash = "a".repeat(64)
    private val otherHash = "b".repeat(64)
    private fun fixture() = requireNotNull(javaClass.getResourceAsStream("/contracts/v1/examples/catalog.json")).use { it.readBytes() }
    private fun bundled() = requireNotNull(PreviewCatalogBrowser.read(fixture()))

    /** 25 rows over every kind with a shared display label and no detail specs. */
    private fun duplicateLabels(snapshot: String = hash): PreviewCatalogBrowser =
        PreviewCatalogBrowser(snapshot, (0 until 25).map { index ->
            val kind = PreviewCatalogKinds.all[index % PreviewCatalogKinds.all.size]
            PreviewCatalogItem("cat.dup.$index", "Same label", kind.id, "v1", kind.tier)
        })

    private fun item(id: String, kind: String = "model") =
        PreviewCatalogItem(id, id, kind, "v1", PreviewCatalogKinds.all.first { it.id == kind }.tier)

    /** Drive every page through the coordinator in order, as an adapter would. */
    private fun drain(search: CatalogPagedSearch, source: SyntheticCatalogPageSource, request: CatalogSearchRequest): CatalogSearchState {
        var ticket: CatalogPageTicket? = search.search(request)
        while (ticket != null) {
            assertTrue(search.complete(ticket, requireNotNull(source.page(ticket.request, ticket.token))))
            ticket = search.loadNext()
        }
        return search.snapshot()
    }

    @Test
    fun `multi page fixture with duplicate labels and missing specs loads every row once in source order`() {
        val browser = duplicateLabels()
        val search = CatalogPagedSearch()
        val state = drain(search, SyntheticCatalogPageSource(browser), CatalogSearchRequest(hash)) as CatalogSearchState.Results
        assertEquals(browser.items, state.items)
        assertEquals(25, state.items.map { it.id }.distinct().size)
        assertEquals(NextPage.None, state.next)
        assertNull(search.loadNext())
        assertFalse(state.snapshotChanged)
    }

    @Test
    fun `all canonical kinds are reachable and an empty facet is empty rather than failed`() {
        val browser = bundled()
        val source = SyntheticCatalogPageSource(browser)
        for (kind in PreviewCatalogKinds.all) {
            val state = drain(CatalogPagedSearch(), source, CatalogSearchRequest(browser.hash, tier = kind.tier, kind = kind.id))
            assertEquals(kind.id, (state as CatalogSearchState.Results).items.single().kind)
        }
        val all = drain(CatalogPagedSearch(), source, CatalogSearchRequest(browser.hash)) as CatalogSearchState.Results
        assertEquals(29, all.items.size)
        val empty = drain(CatalogPagedSearch(), source, CatalogSearchRequest(browser.hash, query = "no such component"))
        assertTrue(empty is CatalogSearchState.Empty)
    }

    @Test
    fun `query facets and sort combine across pages`() {
        val browser = bundled()
        val source = SyntheticCatalogPageSource(browser)
        val sorted = drain(CatalogPagedSearch(), source, CatalogSearchRequest(browser.hash, sort = PreviewCatalogSort.NAME))
            as CatalogSearchState.Results
        assertEquals(sorted.items.sortedBy { it.name.lowercase() }.map { it.id }, sorted.items.map { it.id })
        val tier = drain(CatalogPagedSearch(), source, CatalogSearchRequest(browser.hash, tier = "T1")) as CatalogSearchState.Results
        assertTrue(tier.items.isNotEmpty() && tier.items.all { it.tier == "T1" })
        assertThrows(IllegalArgumentException::class.java) { CatalogSearchRequest(hash, tier = "T0", kind = "model") }
        assertThrows(IllegalArgumentException::class.java) { CatalogSearchRequest(hash, kind = "invented_kind") }
        assertThrows(IllegalArgumentException::class.java) { CatalogSearchRequest(hash, tier = "T7") }
    }

    @Test
    fun `late pages returned in reverse order cannot append to the active query`() {
        val browser = duplicateLabels()
        val source = SyntheticCatalogPageSource(browser)
        val search = CatalogPagedSearch()
        val oldRequest = CatalogSearchRequest(hash, query = "cat.dup.1")
        val oldFirst = search.search(oldRequest)
        assertTrue(search.complete(oldFirst, source.page(oldRequest, null)!!))
        val oldSecond = requireNotNull(search.loadNext())

        val newRequest = CatalogSearchRequest(hash, query = "cat.dup.2")
        val newFirst = search.search(newRequest)
        val newPage = source.page(newRequest, null)!!
        // Responses arrive newest first, then the old query's pages in reverse.
        assertTrue(search.complete(newFirst, newPage))
        assertFalse(search.complete(oldSecond, source.page(oldRequest, oldSecond.token)!!))
        assertFalse(search.complete(oldFirst, source.page(oldRequest, null)!!))
        assertFalse(search.fail(oldSecond, CatalogSearchFailure.OFFLINE))
        assertFalse(search.cancel(oldSecond))

        val state = search.snapshot() as CatalogSearchState.Results
        assertSame(newRequest, state.request)
        assertEquals(newPage.items, state.items)
        assertTrue(state.items.all { "cat.dup.2" in it.id })
    }

    @Test
    fun `an intermediate page failure keeps earlier rows and a retry adds no duplicate ids`() {
        val browser = duplicateLabels()
        val source = SyntheticCatalogPageSource(browser)
        val search = CatalogPagedSearch()
        val request = CatalogSearchRequest(hash)
        assertTrue(search.complete(search.search(request), source.page(request, null)!!))
        val failing = requireNotNull(search.loadNext())
        assertTrue(search.fail(failing, CatalogSearchFailure.TIMED_OUT))
        val failed = search.snapshot() as CatalogSearchState.Results
        assertEquals(10, failed.items.size)
        assertEquals(NextPage.Failed(CatalogSearchFailure.TIMED_OUT, retryable = true), failed.next)
        assertNull(search.loadNext()) // A failed page is retried explicitly, never skipped.

        val retry = requireNotNull(search.retry())
        assertEquals(failing.token, retry.token)
        assertNotSame(failing, retry)
        assertFalse(search.complete(failing, source.page(request, failing.token)!!)) // The failed attempt's late success.
        // The retried page overlaps what is already shown, as a shifting source might return.
        val overlap = CatalogSearchPage(failed.items.takeLast(3) + source.page(request, retry.token)!!.items,
            source.page(request, retry.token)!!.next)
        assertTrue(search.complete(retry, overlap))
        assertFalse(search.complete(retry, overlap)) // A duplicate callback.
        var ticket = search.loadNext()
        while (ticket != null) {
            assertTrue(search.complete(ticket, source.page(request, ticket.token)!!))
            ticket = search.loadNext()
        }
        val done = search.snapshot() as CatalogSearchState.Results
        assertEquals(browser.items.map { it.id }, done.items.map { it.id })
        assertEquals(done.items.size, done.items.map { it.id to it.version }.toSet().size)
    }

    @Test
    fun `first page failure, retry and cancellation keep distinct states`() {
        val search = CatalogPagedSearch()
        val request = CatalogSearchRequest(hash, query = "x")
        val first = search.search(request)
        assertEquals(CatalogSearchState.Loading(request, false), search.snapshot())
        assertTrue(search.fail(first, CatalogSearchFailure.OFFLINE))
        assertEquals(CatalogSearchState.Failed(request, CatalogSearchFailure.OFFLINE, false, retryable = true), search.snapshot())
        val retry = requireNotNull(search.retry())
        assertNull(retry.token)
        assertTrue(search.cancel(retry))
        assertEquals(CatalogSearchState.Idle, search.snapshot())
        assertFalse(search.complete(retry, CatalogSearchPage(listOf(item("late")), null)))

        val again = search.search(request)
        assertTrue(search.complete(again, CatalogSearchPage(listOf(item("a")), CatalogPageToken("p2"))))
        val next = requireNotNull(search.loadNext())
        assertNull(search.loadNext()) // Only one page in flight.
        assertTrue(search.cancel(next))
        assertEquals(NextPage.Available, (search.snapshot() as CatalogSearchState.Results).next)
        assertNotNull(search.loadNext())
        search.clear()
        assertEquals(CatalogSearchState.Idle, search.snapshot())
    }

    @Test
    fun `a snapshot change is identified and old snapshot pages are rejected`() {
        val search = CatalogPagedSearch()
        val oldRequest = CatalogSearchRequest(hash)
        val old = search.search(oldRequest)
        val replacement = CatalogSearchRequest(otherHash)
        val current = search.search(replacement)
        assertEquals(CatalogSearchState.Loading(replacement, true), search.snapshot())
        assertFalse(search.complete(old, CatalogSearchPage(listOf(item("old")), null)))
        assertTrue(search.complete(current, CatalogSearchPage(listOf(item("new")), null)))
        assertTrue((search.snapshot() as CatalogSearchState.Results).snapshotChanged)
        // Further searches in the same snapshot are no longer marked as changed.
        search.search(replacement.copy(query = "n"))
        assertEquals(CatalogSearchState.Loading(replacement.copy(query = "n"), false), search.snapshot())
        // The synthetic source refuses a request for a snapshot it does not hold.
        assertNull(SyntheticCatalogPageSource(duplicateLabels()).page(replacement, null))
    }

    @Test
    fun `malformed pages, repeated tokens and the result limit fail closed`() {
        val request = CatalogSearchRequest(hash, kind = "model")
        val invalid = CatalogPagedSearch()
        assertTrue(invalid.complete(invalid.search(request), CatalogSearchPage(listOf(item("w", "workload")), null)))
        assertEquals(CatalogSearchState.Failed(request, CatalogSearchFailure.INVALID_RESPONSE, false, retryable = true), invalid.snapshot())
        assertTrue(invalid.complete(invalid.retry()!!, CatalogSearchPage(listOf(item("m"), item("m")), null)))
        assertEquals(CatalogSearchFailure.INVALID_RESPONSE, (invalid.snapshot() as CatalogSearchState.Failed).failure)
        val tooBig = List(CatalogPagedSearch.MAX_PAGE_ITEMS + 1) { item("m$it") }
        assertTrue(invalid.complete(invalid.retry()!!, CatalogSearchPage(tooBig, null)))
        assertEquals(CatalogSearchFailure.INVALID_RESPONSE, (invalid.snapshot() as CatalogSearchState.Failed).failure)

        val looping = CatalogPagedSearch()
        val token = CatalogPageToken("same")
        assertTrue(looping.complete(looping.search(request), CatalogSearchPage(listOf(item("a")), token)))
        assertTrue(looping.complete(looping.loadNext()!!, CatalogSearchPage(listOf(item("b")), token)))
        assertEquals(NextPage.Failed(CatalogSearchFailure.INVALID_RESPONSE, retryable = false), (looping.snapshot() as CatalogSearchState.Results).next)
        assertNull(looping.retry())

        val limited = CatalogPagedSearch(maxResults = 2)
        assertTrue(limited.complete(limited.search(request), CatalogSearchPage(listOf(item("a"), item("b")), CatalogPageToken("2"))))
        assertTrue(limited.complete(limited.loadNext()!!, CatalogSearchPage(listOf(item("c")), null)))
        val capped = limited.snapshot() as CatalogSearchState.Results
        assertEquals(listOf("a", "b"), capped.items.map { it.id })
        assertEquals(NextPage.Failed(CatalogSearchFailure.RESULT_LIMIT, retryable = false), capped.next)
        assertNull(limited.retry())
        assertThrows(IllegalArgumentException::class.java) { CatalogPageToken("") }
        assertThrows(IllegalArgumentException::class.java) { CatalogPageToken("a\nb") }
        assertNull(SyntheticCatalogPageSource(duplicateLabels()).page(CatalogSearchRequest(hash), CatalogPageToken("synthetic-page:9")))
        assertNull(SyntheticCatalogPageSource(duplicateLabels()).page(CatalogSearchRequest(hash), CatalogPageToken("other:1")))
    }

    @Test
    fun `a first page over the result limit cannot be retried`() {
        val request = CatalogSearchRequest(hash)
        val search = CatalogPagedSearch(maxResults = 1)
        assertTrue(search.complete(search.search(request), CatalogSearchPage(listOf(item("a"), item("b")), null)))
        assertEquals(CatalogSearchState.Failed(request, CatalogSearchFailure.RESULT_LIMIT, false, retryable = false), search.snapshot())
        assertNull(search.retry())
        // An adapter that reports the limit itself gets the same terminal outcome.
        val reported = CatalogPagedSearch()
        assertTrue(reported.fail(reported.search(request), CatalogSearchFailure.RESULT_LIMIT))
        assertEquals(CatalogSearchFailure.RESULT_LIMIT, (reported.snapshot() as CatalogSearchState.Failed).failure)
        assertNull(reported.retry())
        // A new search starts over and can be retried again after an ordinary failure.
        assertTrue(reported.fail(reported.search(request), CatalogSearchFailure.OFFLINE))
        assertNotNull(reported.retry())
    }

    @Test
    fun `pages that add no rows while offering new tokens stop and cannot be retried`() {
        val request = CatalogSearchRequest(hash)
        val empty = CatalogPagedSearch()
        var ticket = empty.search(request)
        for (n in 1..4) {
            assertTrue(empty.complete(ticket, CatalogSearchPage(emptyList(), CatalogPageToken("p$n"))))
            if (n < 4) ticket = requireNotNull(empty.loadNext())
        }
        assertEquals(CatalogSearchState.Failed(request, CatalogSearchFailure.INVALID_RESPONSE, false, retryable = false), empty.snapshot())
        assertNull(empty.retry())
        assertNull(empty.loadNext())

        // After rows, pages that only repeat them count the same way and keep the rows visible.
        val repeating = CatalogPagedSearch()
        assertTrue(repeating.complete(repeating.search(request), CatalogSearchPage(listOf(item("a")), CatalogPageToken("p1"))))
        for (n in 2..5) assertTrue(repeating.complete(repeating.loadNext()!!, CatalogSearchPage(listOf(item("a")), CatalogPageToken("p$n"))))
        val stopped = repeating.snapshot() as CatalogSearchState.Results
        assertEquals(listOf("a"), stopped.items.map { it.id })
        assertEquals(NextPage.Failed(CatalogSearchFailure.INVALID_RESPONSE, retryable = false), stopped.next)
        assertNull(repeating.retry())

        // A source that returns a new row within the allowance keeps paging normally, ending at a null token.
        val sparse = CatalogPagedSearch()
        assertTrue(sparse.complete(sparse.search(request), CatalogSearchPage(emptyList(), CatalogPageToken("p1"))))
        for (n in 2..3) assertTrue(sparse.complete(sparse.loadNext()!!, CatalogSearchPage(emptyList(), CatalogPageToken("p$n"))))
        assertTrue(sparse.complete(sparse.loadNext()!!, CatalogSearchPage(listOf(item("late")), null)))
        val done = sparse.snapshot() as CatalogSearchState.Results
        assertEquals(listOf("late"), done.items.map { it.id })
        assertEquals(NextPage.None, done.next)
    }

    @Test
    fun `a repeated continuation token fails instead of looking complete`() {
        val request = CatalogSearchRequest(hash)
        val search = CatalogPagedSearch()
        assertTrue(search.complete(search.search(request), CatalogSearchPage(listOf(item("a")), CatalogPageToken("p1"))))
        assertTrue(search.complete(search.loadNext()!!, CatalogSearchPage(listOf(item("b")), CatalogPageToken("p2"))))
        // The source points back to an earlier page: the new row stays, but the list is not called complete.
        assertTrue(search.complete(search.loadNext()!!, CatalogSearchPage(listOf(item("c")), CatalogPageToken("p1"))))
        val state = search.snapshot() as CatalogSearchState.Results
        assertEquals(listOf("a", "b", "c"), state.items.map { it.id })
        assertNotEquals(NextPage.None, state.next)
        assertEquals(NextPage.Failed(CatalogSearchFailure.INVALID_RESPONSE, retryable = false), state.next)
        assertNull(search.retry())
        assertNull(search.loadNext())

        // A retried first page after an ordinary failure may reuse the same continuations without tripping the guard.
        val restart = CatalogPagedSearch()
        assertTrue(restart.complete(restart.search(request), CatalogSearchPage(emptyList(), CatalogPageToken("p1"))))
        assertTrue(restart.fail(restart.loadNext()!!, CatalogSearchFailure.OFFLINE))
        assertTrue(restart.snapshot() is CatalogSearchState.Failed)
        assertTrue(restart.complete(restart.retry()!!, CatalogSearchPage(listOf(item("a")), CatalogPageToken("p1"))))
        assertTrue(restart.complete(restart.loadNext()!!, CatalogSearchPage(listOf(item("b")), null)))
        assertEquals(NextPage.None, (restart.snapshot() as CatalogSearchState.Results).next)
    }

    @Test
    fun `failure states say whether a retry is possible without calling retry`() {
        val request = CatalogSearchRequest(hash, kind = "model")
        val search = CatalogPagedSearch()
        assertTrue(search.complete(search.search(request), CatalogSearchPage(listOf(item("a")), CatalogPageToken("p1"))))
        // A malformed next page and an adapter-reported failure are both retryable.
        assertTrue(search.complete(search.loadNext()!!, CatalogSearchPage(listOf(item("w", "workload")), null)))
        val malformed = search.snapshot() as CatalogSearchState.Results
        assertEquals(NextPage.Failed(CatalogSearchFailure.INVALID_RESPONSE, retryable = true), malformed.next)
        assertTrue(search.fail(search.retry()!!, CatalogSearchFailure.SERVICE_UNAVAILABLE))
        assertEquals(NextPage.Failed(CatalogSearchFailure.SERVICE_UNAVAILABLE, retryable = true),
            (search.snapshot() as CatalogSearchState.Results).next)
        // The same failure value from a terminal stop is marked, and retry leaves the state untouched.
        assertTrue(search.complete(search.retry()!!, CatalogSearchPage(listOf(item("b")), CatalogPageToken("p1"))))
        val stopped = search.snapshot()
        assertEquals(NextPage.Failed(CatalogSearchFailure.INVALID_RESPONSE, retryable = false),
            (stopped as CatalogSearchState.Results).next)
        assertEquals(listOf("a", "b"), stopped.items.map { it.id })
        assertNull(search.retry())
        assertSame(stopped, search.snapshot())
        // A new search starts over and is retryable again.
        assertTrue(search.fail(search.search(request), CatalogSearchFailure.TIMED_OUT))
        assertEquals(CatalogSearchState.Failed(request, CatalogSearchFailure.TIMED_OUT, false, retryable = true), search.snapshot())
        assertNotNull(search.retry())
    }

    @Test
    fun `diagnostics do not expose the query or tokens`() {
        val request = CatalogSearchRequest(hash, query = "private words")
        assertFalse("private words" in request.toString())
        assertFalse("secret" in CatalogPageToken("secret").toString())
        val search = CatalogPagedSearch()
        search.search(request)
        assertFalse("private words" in search.snapshot().toString())
    }

    @Test
    fun `concurrent completions for many superseded queries leave only the newest`() {
        val search = CatalogPagedSearch()
        val tickets = (0 until 50).map { search.search(CatalogSearchRequest(hash, query = "q$it")) }
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val accepted = java.util.concurrent.atomic.AtomicInteger()
        try {
            tickets.shuffled().forEach { ticket ->
                pool.execute {
                    start.await()
                    if (search.complete(ticket, CatalogSearchPage(listOf(item(ticket.request.query)), null))) accepted.incrementAndGet()
                }
            }
            start.countDown()
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
        assertEquals(1, accepted.get())
        assertEquals(listOf("q49"), (search.snapshot() as CatalogSearchState.Results).items.map { it.id })
    }
}
