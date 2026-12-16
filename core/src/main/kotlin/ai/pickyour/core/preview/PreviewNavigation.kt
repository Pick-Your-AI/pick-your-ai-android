package ai.pickyour.core.preview

import java.util.Collections

/** The five named Android #76 destinations. Wire names are stable saved-state identities. */
enum class PreviewDestination(val wireName: String) {
    CATALOG("catalog"), LIBRARY("library"), BUILDER("builder"), COMPARISON("comparison"), SHARED_ENTRY("shared"),
}

/**
 * Stable navigation identity only. A route never selects the active draft, acknowledges a save,
 * grants fetch/share authority or carries a remote token. Transient screen state (query text,
 * scroll, open dialogs, pending field text) stays with its owning section's saved state.
 */
sealed interface PreviewRoute {
    val destination: PreviewDestination
    /** Local draft this route is bound to; null for routes that are not bound to one build. */
    val draftId: PreviewDraftId? get() = null
    /** Hierarchical Up parent, independent of the chronological Back history. */
    val parent: PreviewRoute?

    data object Catalog : PreviewRoute {
        override val destination = PreviewDestination.CATALOG
        override val parent: PreviewRoute? = null
    }
    data object Library : PreviewRoute {
        override val destination = PreviewDestination.LIBRARY
        override val parent: PreviewRoute = Catalog
    }
    data class Builder(override val draftId: PreviewDraftId) : PreviewRoute {
        override val destination = PreviewDestination.BUILDER
        override val parent: PreviewRoute = Library
    }
    /** Revision comparison of one local build; always reached from that build's editor. */
    data class Comparison(override val draftId: PreviewDraftId) : PreviewRoute {
        override val destination = PreviewDestination.COMPARISON
        override val parent: PreviewRoute get() = Builder(draftId)
    }
    /** Read-only incoming shared-build view. It holds no token and cannot open or edit a local build. */
    data object SharedEntry : PreviewRoute {
        override val destination = PreviewDestination.SHARED_ENTRY
        override val parent: PreviewRoute = Catalog
    }
}

enum class PreviewNavigationRefusal { COMPARISON_WITHOUT_EDITOR, UNSUPPORTED_EXTERNAL_TARGET, AT_ROOT }

sealed interface PreviewNavigation {
    /**
     * [removed] lists routes taken off the stack, top first. A caller holding pending editor input
     * applies its existing Stay/Leave guard before committing a move that removes the editor.
     */
    class Moved(val stack: PreviewBackStack, removed: List<PreviewRoute>) : PreviewNavigation {
        val removed: List<PreviewRoute> = Collections.unmodifiableList(ArrayList(removed))
        val removesEditor: Boolean get() = removed.any { it is PreviewRoute.Builder }
    }
    data class Refused(val reason: PreviewNavigationRefusal) : PreviewNavigation
}

/** Durable state of the build a restored editor route names, read by the caller from local storage. */
enum class PreviewRouteTarget { AVAILABLE, MISSING, DELETION_PENDING, UNREADABLE }

enum class PreviewRouteDrop { IDENTITY_UNRESOLVED, ACTIVE_DRAFT_MISMATCH, MISSING, DELETION_PENDING, UNREADABLE }

sealed interface PreviewRouteReconciliation {
    val stack: PreviewBackStack
    data class Unchanged(override val stack: PreviewBackStack) : PreviewRouteReconciliation
    /** The editor route and everything above it were dropped; the user lands on the library to choose. */
    class Dropped(override val stack: PreviewBackStack, val draftId: PreviewDraftId, val reason: PreviewRouteDrop) :
        PreviewRouteReconciliation
}

enum class PreviewRouteRestoreFailure { MALFORMED, UNSUPPORTED_VERSION, INVALID_STRUCTURE }

sealed interface PreviewRouteRestore {
    val stack: PreviewBackStack
    data class Fresh(override val stack: PreviewBackStack) : PreviewRouteRestore
    data class Restored(override val stack: PreviewBackStack) : PreviewRouteRestore
    /** Saved navigation was rejected whole and replaced by the root; nothing was guessed from it. */
    data class Reset(override val stack: PreviewBackStack, val reason: PreviewRouteRestoreFailure) : PreviewRouteRestore
}

/**
 * Immutable chronological Back history for the preview. Invariants: the catalog is the only root;
 * each destination appears at most once, so there is never more than one editor; a comparison sits
 * above the editor of the same build. The bound is therefore the number of destinations.
 * SDK-independent: the Activity maps [encode]/[restore] to its saved-state Bundle.
 */
class PreviewBackStack private constructor(entries: List<PreviewRoute>) {
    val entries: List<PreviewRoute> = Collections.unmodifiableList(ArrayList(entries))
    val top: PreviewRoute get() = entries.last()
    val editor: PreviewRoute.Builder? get() = entries.filterIsInstance<PreviewRoute.Builder>().singleOrNull()

    /** In-app navigation. Re-entering a destination already on the stack returns to it, never duplicates it. */
    fun navigate(route: PreviewRoute): PreviewNavigation {
        val existing = entries.indexOf(route)
        if (existing >= 0) return popTo(existing)
        return when (route) {
            PreviewRoute.Catalog -> popTo(0)
            // Only the editor of the same build opens its comparison; a shared view above it never does.
            is PreviewRoute.Comparison -> {
                val at = entries.indexOfFirst { it is PreviewRoute.Builder && it.draftId == route.draftId }
                if (at >= 0 && entries.subList(at, entries.size).none { it is PreviewRoute.SharedEntry }) push(entries, route)
                else PreviewNavigation.Refused(PreviewNavigationRefusal.COMPARISON_WITHOUT_EDITOR)
            }
            // Opening another build replaces the editor (and its comparison) rather than adding a second one.
            is PreviewRoute.Builder -> push(entries.subList(0, entries.indexOfFirst { it.destination == route.destination }
                .takeIf { it >= 0 } ?: entries.size), route)
            else -> push(entries, route)
        }
    }

    /** Chronological Back. At the root the platform default (finish or background the task) applies. */
    fun back(): PreviewNavigation = if (entries.size == 1) PreviewNavigation.Refused(PreviewNavigationRefusal.AT_ROOT)
        else popTo(entries.size - 2)

    /** Hierarchical Up: return to the top route's parent, inserting it when it is not already in history. */
    fun up(): PreviewNavigation {
        val parent = top.parent ?: return PreviewNavigation.Refused(PreviewNavigationRefusal.AT_ROOT)
        val existing = entries.indexOf(parent)
        if (existing >= 0) return popTo(existing)
        val below = entries.subList(0, entries.size - 1)
        val base = PreviewBackStack(below)
        return when (val moved = base.navigate(parent)) {
            is PreviewNavigation.Moved -> PreviewNavigation.Moved(moved.stack, listOf(top) + moved.removed)
            is PreviewNavigation.Refused -> moved
        }
    }

    /**
     * Warm external entry. Only targets that need no local-build authority are admitted. The existing
     * editor stays underneath only for a [PreviewRoute.SharedEntry] that is not already in history, so
     * Back returns to it with its pending fields. A warm [PreviewRoute.Catalog] entry, or a shared view
     * already below the editor, returns to that route and reports `removesEditor = true`, so the caller
     * applies its Stay/Leave guard first. A launcher re-tap keeps the existing local-entry path and must
     * not go through `receiveExternal(Catalog)`.
     */
    fun receiveExternal(route: PreviewRoute): PreviewNavigation =
        if (isExternalTarget(route)) navigate(route) else PreviewNavigation.Refused(PreviewNavigationRefusal.UNSUPPORTED_EXTERNAL_TARGET)

    /**
     * Revalidate the editor route against the durable active-draft pointer and storage. A route can only
     * be dropped, never redirected to another build. [target] is read once, for the editor's own ID.
     * The caller resolves an absent active pointer to the legacy `guest-draft` before calling, as the
     * preview's cold start already does; [activeDraftId] is null only for an identity that truly cannot
     * be resolved, which drops the editor as [PreviewRouteDrop.IDENTITY_UNRESOLVED].
     */
    fun reconcile(activeDraftId: PreviewDraftId?, target: (PreviewDraftId) -> PreviewRouteTarget): PreviewRouteReconciliation {
        val editor = editor ?: return PreviewRouteReconciliation.Unchanged(this)
        val reason = when {
            activeDraftId == null -> PreviewRouteDrop.IDENTITY_UNRESOLVED
            activeDraftId != editor.draftId -> PreviewRouteDrop.ACTIVE_DRAFT_MISMATCH
            else -> when (target(editor.draftId)) {
                PreviewRouteTarget.AVAILABLE -> return PreviewRouteReconciliation.Unchanged(this)
                PreviewRouteTarget.MISSING -> PreviewRouteDrop.MISSING
                PreviewRouteTarget.DELETION_PENDING -> PreviewRouteDrop.DELETION_PENDING
                PreviewRouteTarget.UNREADABLE -> PreviewRouteDrop.UNREADABLE
            }
        }
        val kept = entries.subList(0, entries.indexOf(editor)).filterNot { it == PreviewRoute.Library }
        return PreviewRouteReconciliation.Dropped(PreviewBackStack(kept + PreviewRoute.Library), editor.draftId, reason)
    }

    /** Versioned saved-state tokens; IDs are local directory names, never titles or share tokens. */
    fun encode(): List<String> = listOf(VERSION) + entries.map { route ->
        route.draftId?.let { "${route.destination.wireName}:${it.value}" } ?: route.destination.wireName
    }

    private fun popTo(index: Int) = PreviewNavigation.Moved(PreviewBackStack(entries.subList(0, index + 1)),
        entries.subList(index + 1, entries.size).asReversed())

    private fun push(base: List<PreviewRoute>, route: PreviewRoute) =
        PreviewNavigation.Moved(PreviewBackStack(base + route), entries.drop(base.size).asReversed())

    override fun equals(other: Any?) = other is PreviewBackStack && other.entries == entries
    override fun hashCode() = entries.hashCode()
    override fun toString() = "PreviewBackStack(${entries.joinToString { it.destination.wireName }})"

    companion object {
        const val VERSION = "v1"
        private const val MAX_TOKEN_LENGTH = 64
        val root = PreviewBackStack(listOf(PreviewRoute.Catalog))

        fun isExternalTarget(route: PreviewRoute) = route == PreviewRoute.Catalog || route == PreviewRoute.SharedEntry

        /** Cold external entry: a synthetic parent history, never a restored or guessed editor. */
        fun forExternalEntry(route: PreviewRoute): PreviewNavigation = root.receiveExternal(route)

        /** Restore exactly or reset to the root; a partially valid history is rejected whole. */
        fun restore(tokens: List<String?>?): PreviewRouteRestore {
            if (tokens == null) return PreviewRouteRestore.Fresh(root)
            if (tokens.isEmpty() || tokens.size > PreviewDestination.entries.size + 1 ||
                tokens.any { it == null || it.isEmpty() || it.length > MAX_TOKEN_LENGTH || it.any { c -> c.code !in 33..126 } })
                return PreviewRouteRestore.Reset(root, PreviewRouteRestoreFailure.MALFORMED)
            if (tokens[0] != VERSION) return PreviewRouteRestore.Reset(root, PreviewRouteRestoreFailure.UNSUPPORTED_VERSION)
            val routes = tokens.drop(1).map { parse(it!!) ?: return PreviewRouteRestore.Reset(root, PreviewRouteRestoreFailure.MALFORMED) }
            return if (valid(routes)) PreviewRouteRestore.Restored(PreviewBackStack(routes))
            else PreviewRouteRestore.Reset(root, PreviewRouteRestoreFailure.INVALID_STRUCTURE)
        }

        private fun parse(token: String): PreviewRoute? {
            val separator = token.indexOf(':')
            val name = if (separator < 0) token else token.substring(0, separator)
            val id = if (separator < 0) null else token.substring(separator + 1)
            val destination = PreviewDestination.entries.firstOrNull { it.wireName == name } ?: return null
            val draftId = id?.let { runCatching { PreviewDraftId(it) }.getOrNull() ?: return null }
            return when (destination) {
                PreviewDestination.CATALOG -> PreviewRoute.Catalog.takeIf { id == null }
                PreviewDestination.LIBRARY -> PreviewRoute.Library.takeIf { id == null }
                PreviewDestination.SHARED_ENTRY -> PreviewRoute.SharedEntry.takeIf { id == null }
                PreviewDestination.BUILDER -> draftId?.let { PreviewRoute.Builder(it) }
                PreviewDestination.COMPARISON -> draftId?.let { PreviewRoute.Comparison(it) }
            }
        }

        private fun valid(routes: List<PreviewRoute>): Boolean {
            if (routes.firstOrNull() != PreviewRoute.Catalog) return false
            if (routes.map { it.destination }.toSet().size != routes.size) return false
            val comparison = routes.indexOfFirst { it is PreviewRoute.Comparison }
            if (comparison < 0) return true
            val editor = routes.indexOfFirst { it is PreviewRoute.Builder }
            return editor in 0 until comparison && routes[editor].draftId == routes[comparison].draftId &&
                routes.subList(editor + 1, comparison).none { it is PreviewRoute.SharedEntry }
        }
    }
}
