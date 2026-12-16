package ai.pickyour.core.preview

import ai.pickyour.core.preview.PreviewRoute.Builder
import ai.pickyour.core.preview.PreviewRoute.Catalog
import ai.pickyour.core.preview.PreviewRoute.Comparison
import ai.pickyour.core.preview.PreviewRoute.Library
import ai.pickyour.core.preview.PreviewRoute.SharedEntry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.random.Random

class PreviewNavigationTest {
    private val a = PreviewDraftId("draft-00000000-0000-4000-8000-00000000000a")
    private val b = PreviewDraftId("draft-00000000-0000-4000-8000-00000000000b")
    private val guest = PreviewDraftId("guest-draft")

    private fun PreviewNavigation.moved() = this as PreviewNavigation.Moved
    private fun PreviewBackStack.go(vararg routes: PreviewRoute) = routes.fold(this) { stack, route -> stack.navigate(route).moved().stack }
    private fun refusal(result: PreviewNavigation) = (result as PreviewNavigation.Refused).reason

    @Test fun `every named destination has a distinct stable wire identity`() {
        assertEquals(listOf("catalog", "library", "builder", "comparison", "shared"), PreviewDestination.entries.map { it.wireName })
        val routes = listOf(Catalog, Library, Builder(a), Comparison(a), SharedEntry)
        assertEquals(PreviewDestination.entries, routes.map { it.destination })
        assertEquals(listOf(null, null, a, a, null), routes.map { it.draftId })
        assertEquals(listOf(null, Catalog, Library, Builder(a), Catalog), routes.map { it.parent })
    }

    @Test fun `catalog picker builder journey backs out in order and stops at the root`() {
        val stack = PreviewBackStack.root.go(Builder(a), Comparison(a))
        assertEquals(listOf(Catalog, Builder(a), Comparison(a)), stack.entries)
        val first = stack.back().moved()
        assertEquals(listOf(Comparison(a)), first.removed)
        assertFalse(first.removesEditor)
        val second = first.stack.back().moved()
        assertEquals(listOf(Catalog), second.stack.entries)
        assertTrue(second.removesEditor)
        assertEquals(PreviewNavigationRefusal.AT_ROOT, refusal(second.stack.back()))
    }

    @Test fun `up follows the hierarchy rather than history`() {
        val fromCatalog = PreviewBackStack.root.go(Builder(a))
        val up = fromCatalog.up().moved()
        assertEquals(listOf(Catalog, Library), up.stack.entries)
        assertEquals(listOf(Builder(a)), up.removed)
        assertTrue(up.removesEditor)

        val comparison = PreviewBackStack.root.go(Library, Builder(a), Comparison(a)).up().moved()
        assertEquals(listOf(Catalog, Library, Builder(a)), comparison.stack.entries)
        assertEquals(listOf(Catalog, Library), comparison.stack.up().moved().stack.entries)
        assertEquals(listOf(Catalog), PreviewBackStack.root.go(Library, Builder(a), SharedEntry).up().moved().stack.entries)
        assertEquals(PreviewNavigationRefusal.AT_ROOT, refusal(PreviewBackStack.root.up()))
    }

    @Test fun `re-entering an open destination returns to it and never adds a second editor`() {
        val stack = PreviewBackStack.root.go(Library, Builder(a), Comparison(a))
        val again = stack.navigate(Builder(a)).moved()
        assertEquals(listOf(Catalog, Library, Builder(a)), again.stack.entries)
        assertEquals(listOf(Comparison(a)), again.removed)

        val other = stack.navigate(Builder(b)).moved()
        assertEquals(listOf(Catalog, Library, Builder(b)), other.stack.entries)
        assertEquals(listOf(Comparison(a), Builder(a)), other.removed)
        assertTrue(other.removesEditor)
        assertEquals(1, other.stack.entries.count { it is Builder })

        assertEquals(listOf(Catalog), stack.navigate(Catalog).moved().stack.entries)
        assertEquals(listOf(Catalog, Library), stack.navigate(Library).moved().stack.entries)
    }

    @Test fun `comparison requires the editor of the same build below it`() {
        assertEquals(PreviewNavigationRefusal.COMPARISON_WITHOUT_EDITOR, refusal(PreviewBackStack.root.navigate(Comparison(a))))
        val editing = PreviewBackStack.root.go(Builder(a))
        assertEquals(PreviewNavigationRefusal.COMPARISON_WITHOUT_EDITOR, refusal(editing.navigate(Comparison(b))))
        val shared = editing.go(SharedEntry)
        assertEquals(PreviewNavigationRefusal.COMPARISON_WITHOUT_EDITOR, refusal(shared.navigate(Comparison(a))))
        assertEquals(PreviewNavigationRefusal.COMPARISON_WITHOUT_EDITOR, refusal(shared.go(Library).navigate(Comparison(a))))
    }

    @Test fun `warm shared entry keeps the editor underneath for Back`() {
        val editing = PreviewBackStack.root.go(Library, Builder(a))
        val entered = editing.receiveExternal(SharedEntry).moved()
        assertEquals(listOf(Catalog, Library, Builder(a), SharedEntry), entered.stack.entries)
        assertTrue(entered.removed.isEmpty())
        val back = entered.stack.back().moved()
        assertEquals(editing, back.stack)
        assertFalse(back.removesEditor)
        // A second shared entry returns to the open shared view instead of stacking another one.
        assertEquals(entered.stack, entered.stack.receiveExternal(SharedEntry).moved().stack)
    }

    @Test fun `warm catalog entry or a shared view already below the editor removes the editor`() {
        val catalog = PreviewBackStack.root.go(Library, Builder(a)).receiveExternal(Catalog).moved()
        assertEquals(listOf(Catalog), catalog.stack.entries)
        assertEquals(listOf(Builder(a), Library), catalog.removed)
        assertTrue(catalog.removesEditor)

        val shared = PreviewBackStack.root.go(SharedEntry, Library, Builder(a)).receiveExternal(SharedEntry).moved()
        assertEquals(listOf(Catalog, SharedEntry), shared.stack.entries)
        assertEquals(listOf(Builder(a), Library), shared.removed)
        assertTrue(shared.removesEditor)
    }

    @Test fun `external entry never opens or replaces a local build`() {
        val editing = PreviewBackStack.root.go(Builder(a))
        listOf(Builder(a), Builder(b), Comparison(a), Library).forEach {
            assertEquals(PreviewNavigationRefusal.UNSUPPORTED_EXTERNAL_TARGET, refusal(editing.receiveExternal(it)), it.toString())
            assertEquals(PreviewNavigationRefusal.UNSUPPORTED_EXTERNAL_TARGET, refusal(PreviewBackStack.forExternalEntry(it)))
        }
        assertEquals(listOf(Catalog, SharedEntry), PreviewBackStack.forExternalEntry(SharedEntry).moved().stack.entries)
        assertEquals(PreviewBackStack.root, PreviewBackStack.forExternalEntry(Catalog).moved().stack)
        assertTrue(PreviewBackStack.forExternalEntry(SharedEntry).moved().stack.editor == null)
    }

    @Test fun `saved state round trips every reachable history`() {
        val stacks = listOf(PreviewBackStack.root, PreviewBackStack.root.go(Library, Builder(guest)),
            PreviewBackStack.root.go(Builder(a), Comparison(a)), PreviewBackStack.root.go(SharedEntry, Library, Builder(b), Comparison(b)),
            PreviewBackStack.root.go(Library, Builder(a), SharedEntry))
        stacks.forEach {
            val tokens = it.encode()
            assertEquals(PreviewBackStack.VERSION, tokens.first())
            assertEquals(PreviewRouteRestore.Restored(it), PreviewBackStack.restore(tokens))
        }
        assertEquals(listOf("v1", "catalog", "builder:${a.value}", "comparison:${a.value}"),
            PreviewBackStack.root.go(Builder(a), Comparison(a)).encode())
        assertEquals(PreviewRouteRestore.Fresh(PreviewBackStack.root), PreviewBackStack.restore(null))
    }

    @Test fun `malformed or unsupported saved state resets whole to the root`() {
        val id = a.value
        mapOf(
            listOf<String?>() to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", null) to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "editor") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "builder") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "builder:") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "builder:draft-1") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "builder:$id:x") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "library:$id") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "shared:token") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "Catalog") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog ") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "builder:${"a".repeat(80)}") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v1", "catalog", "library", "builder:$id", "comparison:$id", "shared", "library") to PreviewRouteRestoreFailure.MALFORMED,
            listOf("v2", "catalog") to PreviewRouteRestoreFailure.UNSUPPORTED_VERSION,
            listOf("catalog") to PreviewRouteRestoreFailure.UNSUPPORTED_VERSION,
            listOf("v1") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
            listOf("v1", "library") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
            listOf("v1", "catalog", "catalog") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
            listOf("v1", "catalog", "builder:$id", "builder:${b.value}") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
            listOf("v1", "catalog", "comparison:$id") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
            listOf("v1", "catalog", "comparison:$id", "builder:$id") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
            listOf("v1", "catalog", "builder:${b.value}", "comparison:$id") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
            listOf("v1", "catalog", "builder:$id", "shared", "comparison:$id") to PreviewRouteRestoreFailure.INVALID_STRUCTURE,
        ).forEach { (tokens, reason) ->
            assertEquals(PreviewRouteRestore.Reset(PreviewBackStack.root, reason), PreviewBackStack.restore(tokens), tokens.toString())
        }
    }

    @Test fun `restored editor survives only when it matches the active draft and storage`() {
        val stack = PreviewBackStack.root.go(Library, Builder(a), Comparison(a))
        var reads = 0
        val unchanged = stack.reconcile(a) { reads++; assertEquals(a, it); PreviewRouteTarget.AVAILABLE }
        assertEquals(PreviewRouteReconciliation.Unchanged(stack), unchanged)
        assertEquals(1, reads)

        val noEditor = PreviewBackStack.root.go(SharedEntry)
        assertEquals(PreviewRouteReconciliation.Unchanged(noEditor), noEditor.reconcile(null) { fail("no storage read") })
    }

    @Test fun `a resolved guest pointer keeps the recreated guest editor and only null drops it`() {
        val stack = PreviewBackStack.root.go(Library, Builder(guest))
        val kept = stack.reconcile(guest) { assertEquals(guest, it); PreviewRouteTarget.AVAILABLE }
        assertEquals(PreviewRouteReconciliation.Unchanged(stack), kept)
        assertEquals(Builder(guest), kept.stack.top)

        val unresolved = stack.reconcile(null) { fail("unresolved identity must not read storage") } as PreviewRouteReconciliation.Dropped
        assertEquals(PreviewRouteDrop.IDENTITY_UNRESOLVED, unresolved.reason)
        assertEquals(guest, unresolved.draftId)
        assertEquals(listOf(Catalog, Library), unresolved.stack.entries)
    }

    @Test fun `missing deleted unreadable or mismatched targets drop to the library without another build`() {
        val stack = PreviewBackStack.root.go(Builder(a), Comparison(a))
        val cases = mapOf(
            PreviewRouteTarget.MISSING to PreviewRouteDrop.MISSING,
            PreviewRouteTarget.DELETION_PENDING to PreviewRouteDrop.DELETION_PENDING,
            PreviewRouteTarget.UNREADABLE to PreviewRouteDrop.UNREADABLE,
        )
        cases.forEach { (target, reason) ->
            val dropped = stack.reconcile(a) { target } as PreviewRouteReconciliation.Dropped
            assertEquals(reason, dropped.reason)
            assertEquals(a, dropped.draftId)
            assertEquals(listOf(Catalog, Library), dropped.stack.entries)
            assertNull(dropped.stack.editor)
        }
        val mismatch = stack.reconcile(b) { fail("mismatch must not read storage") } as PreviewRouteReconciliation.Dropped
        assertEquals(PreviewRouteDrop.ACTIVE_DRAFT_MISMATCH, mismatch.reason)
        assertNull(mismatch.stack.editor)
        val unresolved = stack.reconcile(null) { fail("unresolved identity must not read storage") } as PreviewRouteReconciliation.Dropped
        assertEquals(PreviewRouteDrop.IDENTITY_UNRESOLVED, unresolved.reason)

        val withLibrary = PreviewBackStack.root.go(SharedEntry, Library, Builder(a)).reconcile(a) { PreviewRouteTarget.MISSING }
        assertEquals(listOf(Catalog, SharedEntry, Library), withLibrary.stack.entries)
    }

    @Test fun `process restart journey restores the same build route or drops it`() {
        val beforeDeath = PreviewBackStack.root.go(Library, Builder(a)).encode()
        val restored = (PreviewBackStack.restore(ArrayList(beforeDeath)) as PreviewRouteRestore.Restored).stack
        assertEquals(Builder(a), restored.top)
        assertEquals(Builder(a), restored.reconcile(a) { PreviewRouteTarget.AVAILABLE }.stack.top)
        // The build was deleted while the process was gone: land on the library, never on another draft.
        assertEquals(Library, restored.reconcile(a) { PreviewRouteTarget.MISSING }.stack.top)
    }

    @Test fun `random walks keep every invariant and remain restorable`() {
        val ids = listOf(a, b, guest)
        val random = Random(76)
        repeat(200) {
            var stack = PreviewBackStack.root
            repeat(40) {
                val route = when (random.nextInt(6)) {
                    0 -> Catalog
                    1 -> Library
                    2 -> Builder(ids.random(random))
                    3 -> Comparison(ids.random(random))
                    4 -> SharedEntry
                    else -> null
                }
                val result = when {
                    route == null -> if (random.nextBoolean()) stack.back() else stack.up()
                    random.nextInt(4) == 0 -> stack.receiveExternal(route)
                    else -> stack.navigate(route)
                }
                if (result is PreviewNavigation.Moved) stack = result.stack
                assertEquals(Catalog, stack.entries.first())
                assertEquals(stack.entries.size, stack.entries.map { it.destination }.toSet().size)
                assertTrue(stack.entries.size <= PreviewDestination.entries.size)
                assertEquals(PreviewRouteRestore.Restored(stack), PreviewBackStack.restore(stack.encode()), stack.toString())
            }
        }
    }

    @Test fun `route and stack text never expose local draft identifiers`() {
        val stack = PreviewBackStack.root.go(Builder(a), Comparison(a))
        assertFalse(stack.toString().contains(a.value))
        assertFalse(Builder(a).toString().contains(a.value))
        assertEquals("PreviewBackStack(catalog, builder, comparison)", stack.toString())
    }

    @Test fun `exposed history is a read-only copy`() {
        val stack = PreviewBackStack.root.go(Builder(a))
        @Suppress("UNCHECKED_CAST")
        assertThrows(UnsupportedOperationException::class.java) { (stack.entries as MutableList<PreviewRoute>).add(SharedEntry) }
        val moved = stack.back().moved()
        @Suppress("UNCHECKED_CAST")
        assertThrows(UnsupportedOperationException::class.java) { (moved.removed as MutableList<PreviewRoute>).clear() }
    }
}
