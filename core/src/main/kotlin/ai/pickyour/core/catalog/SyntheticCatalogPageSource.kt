package ai.pickyour.core.catalog

import ai.pickyour.core.preview.PreviewCatalogBrowseState
import ai.pickyour.core.preview.PreviewCatalogBrowser

/**
 * Visibly synthetic page source over the bundled preview snapshot, for development and tests only.
 * It is not the adopted catalog API: tokens are local page numbers and no transport is involved.
 */
class SyntheticCatalogPageSource(private val browser: PreviewCatalogBrowser) {
    /** Null when the request names another snapshot or the token is not one this source issued. */
    fun page(request: CatalogSearchRequest, token: CatalogPageToken?): CatalogSearchPage? {
        if (request.snapshot != browser.hash) return null
        val index = if (token == null) 0 else parse(token) ?: return null
        val state = PreviewCatalogBrowseState(request.query, request.tier, request.kind, request.sort, index)
        val result = browser.browse(state)
        if (result.page != index) return null // The browser clamps out-of-range pages; never repeat the last one.
        val next = if (index + 1 < result.pages && index + 1 <= MAX_PAGE) CatalogPageToken("$PREFIX${index + 1}") else null
        return CatalogSearchPage(result.items, next)
    }

    private fun parse(token: CatalogPageToken): Int? =
        token.value.removePrefix(PREFIX).takeIf { token.value.startsWith(PREFIX) && it.matches(Regex("[1-9][0-9]?")) }
            ?.toInt()?.takeIf { it <= MAX_PAGE }

    private companion object {
        const val PREFIX = "synthetic-page:"
        const val MAX_PAGE = 25
    }
}
