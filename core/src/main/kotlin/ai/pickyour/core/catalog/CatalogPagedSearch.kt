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

    /** The first page failed; nothing from another query or snapshot is shown in its place. */
    data class Failed(val request: CatalogSearchRequest, val failure: CatalogSearchFailure, val snapshotChanged: Boolean) :
        CatalogSearchState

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
    data class Failed(val failure: CatalogSearchFailure) : NextPage
}

/**
 * Thread-safe, in-memory paging order for catalog search, with no transport. Adapters call a source
 * with each ticket's request and token, classify failures, and report back with [complete] or [fail].
 *
 * Only the newest ticket can change state, so a late page for an old query, snapshot, facet, sort or
 * superseded retry is rejected. Each search has at most one page in flight. Pages append in request
 * order, items already shown (same ID and version) are dropped, and a repeated continuation token ends
 * the list instead of looping. Cancellation rejects late callbacks but does not stop the transport.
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

    /** Fresh ticket for the failed first or next page. Loaded results are kept and never duplicated. */
    @Synchronized
    fun retry(): CatalogPageTicket? = when (val state = current) {
        is CatalogSearchState.Failed -> {
            current = CatalogSearchState.Loading(state.request, state.snapshotChanged)
            issue(state.request, null)
        }
        is CatalogSearchState.Results -> {
            val failed = state.next as? NextPage.Failed
            val token = nextToken
            if (failed == null || failed.failure == CatalogSearchFailure.RESULT_LIMIT || token == null) null else {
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
        if (loaded.size + fresh.size > maxResults) return rejectPage(ticket, CatalogSearchFailure.RESULT_LIMIT)
        loaded.addAll(fresh)
        fresh.forEach { loadedKeys.add(it.id to it.version) }
        ticket.token?.let { seenTokens.add(it) }
        // A source that repeats a continuation would otherwise page forever over the same rows.
        val next = page.next?.takeUnless { it in seenTokens || it == ticket.token }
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
        return rejectPage(ticket, failure)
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
    }

    private fun issue(request: CatalogSearchRequest, token: CatalogPageToken?): CatalogPageTicket {
        val next = Math.incrementExact(sequence) // Fail closed rather than reuse an exhausted sequence.
        sequence = next
        return CatalogPageTicket(next, request, token).also { active = it }
    }

    private fun rejectPage(ticket: CatalogPageTicket, failure: CatalogSearchFailure): Boolean {
        val state = current
        current = if (ticket.token == null || state !is CatalogSearchState.Results) {
            loaded.clear()
            loadedKeys.clear()
            CatalogSearchState.Failed(ticket.request, failure, snapshotChanged)
        } else {
            state.copy(next = NextPage.Failed(failure))
        }
        return true
    }

    companion object {
        const val MAX_PAGE_ITEMS = 100
        const val DEFAULT_MAX_RESULTS = 1_000
        const val HARD_MAX_RESULTS = 10_000
    }
}
