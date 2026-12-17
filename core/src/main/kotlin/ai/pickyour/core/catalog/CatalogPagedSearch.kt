package ai.pickyour.core.catalog

import ai.pickyour.core.preview.PreviewCatalogItem
import ai.pickyour.core.preview.PreviewCatalogKinds
import ai.pickyour.core.preview.PreviewCatalogQuery
import ai.pickyour.core.preview.PreviewCatalogSort
import java.util.Collections

/**
 * Client-local identity of one search, not a wire contract. Every field keys the result list:
 * a change to the snapshot, query text, facet or sort starts a new search with its own pages.
 */
data class CatalogSearchRequest(
    val snapshot: String,
    val query: String = "",
    val tier: String? = null,
    val kind: String? = null,
    val sort: PreviewCatalogSort = PreviewCatalogSort.FIXTURE,
) {
    init {
        require(snapshot.matches(SNAPSHOT))
        require(query.length <= PreviewCatalogQuery.MAX_LENGTH)
        require(tier == null || tier in PreviewCatalogKinds.tiers)
        require(kind == null || PreviewCatalogKinds.all.any { it.id == kind && (tier == null || it.tier == tier) })
    }

    /** True when the item could belong to this search's typed facets. Text matching stays with the source. */
    fun admits(item: PreviewCatalogItem): Boolean =
        PreviewCatalogKinds.all.any { it.id == item.kind && it.tier == item.tier } &&
            (tier == null || item.tier == tier) && (kind == null || item.kind == kind)

    /** Keep the user's query out of incidental diagnostics. */
    override fun toString() = "CatalogSearchRequest([redacted])"

    private companion object { val SNAPSHOT = Regex("[a-f0-9]{64}") }
}

/** Opaque continuation from a page source. Offset and cursor sources both fit; no wire format is implied. */
class CatalogPageToken(val value: String) {
    init { require(value.isNotEmpty() && value.length <= MAX_LENGTH && value.none { it.isISOControl() }) }
    override fun equals(other: Any?) = other is CatalogPageToken && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = "CatalogPageToken([redacted])"
    companion object { const val MAX_LENGTH = 256 }
}

/** One page as a source returned it. A null next token means the source has no more pages. */
class CatalogSearchPage(items: List<PreviewCatalogItem>, val next: CatalogPageToken?) {
    val items: List<PreviewCatalogItem> = Collections.unmodifiableList(items.toList())
    override fun toString() = "CatalogSearchPage(${items.size} items)"
}

/** Adapter boundary: classify failures here; never put backend messages or throwable text in state. */
enum class CatalogSearchFailure { OFFLINE, TIMED_OUT, UNAUTHORIZED, SERVICE_UNAVAILABLE, INVALID_RESPONSE, RESULT_LIMIT }

/** Tickets are opaque capabilities: an equal request or token alone cannot complete a newer attempt. */
class CatalogPageTicket internal constructor(
    val sequence: Long,
    val request: CatalogSearchRequest,
    /** Null for the first page. */
    val token: CatalogPageToken?,
) {
    override fun toString() = "CatalogPageTicket($sequence)"
}

/** What the visible list may show for the current request. */
sealed interface CatalogSearchState {
    data object Idle : CatalogSearchState

    /** First page in flight. [snapshotChanged] tells the user the catalog differs from the previous list. */
    data class Loading(val request: CatalogSearchRequest, val snapshotChanged: Boolean) : CatalogSearchState

    /**
     * The first page failed; nothing from another query or snapshot is shown in its place.
     * When [retryable] is false, [CatalogPagedSearch.retry] refuses and only a new search can start over.
     */
    data class Failed(
        val request: CatalogSearchRequest,
        val failure: CatalogSearchFailure,
        val snapshotChanged: Boolean,
        val retryable: Boolean,
    ) : CatalogSearchState

    /** A completed search with no results, distinct from a failure or an unavailable catalog. */
    data class Empty(val request: CatalogSearchRequest, val snapshotChanged: Boolean) : CatalogSearchState

    data class Results(
        val request: CatalogSearchRequest,
        val items: List<PreviewCatalogItem>,
        val next: NextPage,
        val snapshotChanged: Boolean,
    ) : CatalogSearchState {
        override fun toString() = "Results(${items.size} items, $next)"
    }
}

/** State of the page after the loaded results. Earlier results stay visible whatever happens here. */
sealed interface NextPage {
    data object None : NextPage
    data object Available : NextPage
    data object Loading : NextPage
    /** When [retryable] is false, the rows shown are final for this search; only a new search continues. */
    data class Failed(val failure: CatalogSearchFailure, val retryable: Boolean) : NextPage
}

/**
 * Thread-safe, in-memory paging order for catalog search, with no transport. Adapters call a source
 * with each ticket's request and token, classify failures, and report back with [complete] or [fail].
 *
 * Only the newest ticket can change state, so a late page for an old query, snapshot, facet, sort or
 * superseded retry is rejected. Each search has at most one page in flight. Pages append in request
 * order and items already shown (same ID and version) are dropped. A repeated continuation token, a
 * run of pages that add no new rows, or the result limit stops loading with a failure that cannot be
 * retried, so a cut-off list never looks complete. Cancellation rejects late callbacks but does not
 * stop the transport.
 */
class CatalogPagedSearch(private val maxResults: Int = DEFAULT_MAX_RESULTS) {
    private var sequence = 0L
    private var active: CatalogPageTicket? = null
    private var current: CatalogSearchState = CatalogSearchState.Idle
    private var nextToken: CatalogPageToken? = null
    private val seenTokens = HashSet<CatalogPageToken>()
    private val loaded = ArrayList<PreviewCatalogItem>()
    private val loadedKeys = HashSet<Pair<String, String>>()
    private var lastSnapshot: String? = null
    private var snapshotChanged = false
    private var pagesWithoutRows = 0
    /** Set when the source misbehaved or the limit was reached; a retry would only repeat it. */
    private var terminal = false

    init { require(maxResults in 1..HARD_MAX_RESULTS) }

    @Synchronized
    fun snapshot(): CatalogSearchState = current

    /** Start a new search for the first page. Every call is a fresh attempt, even for an equal request. */
    @Synchronized
    fun search(request: CatalogSearchRequest): CatalogPageTicket {
        snapshotChanged = lastSnapshot != null && lastSnapshot != request.snapshot
        lastSnapshot = request.snapshot
        loaded.clear()
        loadedKeys.clear()
        seenTokens.clear()
        nextToken = null
        pagesWithoutRows = 0
        terminal = false
        current = CatalogSearchState.Loading(request, snapshotChanged)
        return issue(request, null)
    }

    /** Ticket for the next page, or null when there is none or one is already loading or failed (use [retry]). */
    @Synchronized
    fun loadNext(): CatalogPageTicket? {
        val results = current as? CatalogSearchState.Results ?: return null
        if (results.next != NextPage.Available) return null
        val token = nextToken ?: return null
        current = results.copy(next = NextPage.Loading)
        return issue(results.request, token)
    }

    /**
     * Fresh ticket for the failed first or next page. Loaded results are kept and never duplicated.
     * Null when the failure is marked not retryable (the result limit or a misbehaving source), where a
     * retry could only repeat it; screens read `retryable` from the state instead of calling this to find out.
     */
    @Synchronized
    fun retry(): CatalogPageTicket? = when (val state = current) {
        is CatalogSearchState.Failed -> if (!state.retryable) null else {
            // Start the list again from the first page, with no rows or continuations carried over.
            seenTokens.clear()
            nextToken = null
            pagesWithoutRows = 0
            current = CatalogSearchState.Loading(state.request, state.snapshotChanged)
            issue(state.request, null)
        }
        is CatalogSearchState.Results -> {
            val token = nextToken
            val next = state.next
            if (next !is NextPage.Failed || !next.retryable || token == null) null else {
                current = state.copy(next = NextPage.Loading)
                issue(state.request, token)
            }
        }
        else -> null
    }

    /** Apply a page for the active ticket only. Returns false for stale, cancelled or repeated callbacks. */
    @Synchronized
    fun complete(ticket: CatalogPageTicket, page: CatalogSearchPage): Boolean {
        if (active !== ticket) return false
        active = null
        val request = ticket.request
        if (page.items.size > MAX_PAGE_ITEMS || page.items.any { !request.admits(it) } ||
            page.items.map { it.id to it.version }.toSet().size != page.items.size
        ) {
            return rejectPage(ticket, CatalogSearchFailure.INVALID_RESPONSE)
        }
        val fresh = page.items.filter { (it.id to it.version) !in loadedKeys }
        if (loaded.size + fresh.size > maxResults) return stop(ticket, CatalogSearchFailure.RESULT_LIMIT)
        loaded.addAll(fresh)
        fresh.forEach { loadedKeys.add(it.id to it.version) }
        ticket.token?.let { seenTokens.add(it) }
        val next = page.next
        // A repeated continuation or endless pages without new rows would page forever. Stop with a
        // failure, not an end of results, because rows after that point may be missing.
        if (next != null && (next in seenTokens || next == ticket.token)) {
            return stop(ticket, CatalogSearchFailure.INVALID_RESPONSE)
        }
        pagesWithoutRows = if (fresh.isEmpty()) pagesWithoutRows + 1 else 0
        if (next != null && pagesWithoutRows > MAX_PAGES_WITHOUT_ROWS) {
            return stop(ticket, CatalogSearchFailure.INVALID_RESPONSE)
        }
        nextToken = next
        current = if (loaded.isEmpty() && next == null) {
            CatalogSearchState.Empty(request, snapshotChanged)
        } else {
            CatalogSearchState.Results(request, Collections.unmodifiableList(loaded.toList()),
                if (next == null) NextPage.None else NextPage.Available, snapshotChanged)
        }
        return true
    }

    @Synchronized
    fun fail(ticket: CatalogPageTicket, failure: CatalogSearchFailure): Boolean {
        if (active !== ticket) return false
        active = null
        return if (failure == CatalogSearchFailure.RESULT_LIMIT) stop(ticket, failure) else rejectPage(ticket, failure)
    }

    /** A delayed cancellation of an old attempt must not cancel a newer one. */
    @Synchronized
    fun cancel(ticket: CatalogPageTicket): Boolean {
        if (active !== ticket) return false
        active = null
        val state = current
        current = if (ticket.token == null || state !is CatalogSearchState.Results) {
            CatalogSearchState.Idle
        } else {
            state.copy(next = NextPage.Available)
        }
        return true
    }

    /** Detach from the screen, invalidating every outstanding ticket and the visible list. */
    @Synchronized
    fun clear() {
        active = null
        current = CatalogSearchState.Idle
        nextToken = null
        seenTokens.clear()
        loaded.clear()
        loadedKeys.clear()
        lastSnapshot = null
        snapshotChanged = false
        pagesWithoutRows = 0
        terminal = false
    }

    private fun issue(request: CatalogSearchRequest, token: CatalogPageToken?): CatalogPageTicket {
        val next = Math.incrementExact(sequence) // Fail closed rather than reuse an exhausted sequence.
        sequence = next
        return CatalogPageTicket(next, request, token).also { active = it }
    }

    /** End this search with a failure that [retry] refuses. Rows already shown stay visible. */
    private fun stop(ticket: CatalogPageTicket, failure: CatalogSearchFailure): Boolean {
        terminal = true
        nextToken = null
        return rejectPage(ticket, failure)
    }

    private fun rejectPage(ticket: CatalogPageTicket, failure: CatalogSearchFailure): Boolean {
        val state = current
        current = if (ticket.token == null || state !is CatalogSearchState.Results || loaded.isEmpty()) {
            loaded.clear()
            loadedKeys.clear()
            CatalogSearchState.Failed(ticket.request, failure, snapshotChanged, retryable = !terminal)
        } else {
            // Rows this page already added stay visible with the failure after them.
            state.copy(items = Collections.unmodifiableList(loaded.toList()),
                next = NextPage.Failed(failure, retryable = !terminal))
        }
        return true
    }

    companion object {
        const val MAX_PAGE_ITEMS = 100
        /** Consecutive pages that add no new rows while still offering a continuation. */
        const val MAX_PAGES_WITHOUT_ROWS = 3
        const val DEFAULT_MAX_RESULTS = 1_000
        const val HARD_MAX_RESULTS = 10_000
    }
}
