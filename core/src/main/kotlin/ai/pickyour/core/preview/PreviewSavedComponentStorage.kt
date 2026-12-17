package ai.pickyour.core.preview

import java.util.Collections

/** Whether one recorded exact catalog item/version reference is held in the loaded on-device snapshot. */
enum class PreviewLocalComponentStorage {
    /** This exact item ID and version is an entry in the loaded local snapshot. */
    STORED,
    /** A local snapshot is loaded but has no entry for this exact pair: missing local coverage, not absence. */
    NOT_STORED,
    /** No validated local snapshot is loaded, so local storage cannot be stated either way. */
    UNKNOWN,
}

/** One recorded reference, kept literal. No name, kind or latest-version matching is applied. */
data class PreviewSavedComponentReference(val catalogItemId: String, val catalogItemVersion: String) {
    override fun toString() = "PreviewSavedComponentReference"
}

/**
 * Local storage of a saved revision's component references against the exact on-device snapshot, in record
 * order. It is a local-coverage observation only: it does not check suitability, current availability,
 * prices, rights or freshness, and it never fills a missing reference from another version or name.
 */
class PreviewSavedComponentStorage private constructor(
    /** Recorded identity of the snapshot checked, or null when none is loaded or its rows carry no identity. */
    val snapshot: PreviewCatalogSnapshotIdentity?,
    /** True only when a validated local snapshot was available to check against. */
    val loaded: Boolean,
    states: List<PreviewLocalComponentStorage>,
) {
    val states: List<PreviewLocalComponentStorage> = Collections.unmodifiableList(states.toList())
    val stored: Int get() = states.count { it == PreviewLocalComponentStorage.STORED }
    val notStored: Int get() = states.count { it == PreviewLocalComponentStorage.NOT_STORED }

    override fun toString() = "PreviewSavedComponentStorage"

    companion object {
        fun of(browser: PreviewCatalogBrowser?, references: List<PreviewSavedComponentReference>): PreviewSavedComponentStorage {
            if (browser == null) {
                return PreviewSavedComponentStorage(null, false, references.map { PreviewLocalComponentStorage.UNKNOWN })
            }
            val pairs = browser.items.mapTo(HashSet()) { it.id to it.version }
            return PreviewSavedComponentStorage(browser.identity, true, references.map {
                if ((it.catalogItemId to it.catalogItemVersion) in pairs) PreviewLocalComponentStorage.STORED
                else PreviewLocalComponentStorage.NOT_STORED
            })
        }
    }
}
