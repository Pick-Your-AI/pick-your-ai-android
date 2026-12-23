package ai.pickyour.android.preview

import android.app.Dialog
import android.view.ViewTreeObserver

/**
 * The width, in pixels, that a separate preview window must take instead of [laidOutWidthPx],
 * or null when it may keep its own width.
 *
 * A window wider than the form's widest width ([PREVIEW_FORM_MAX_WIDTH_DP], 840 dp) stops there.
 * A window already held at that width, or narrower than it, keeps its width, so compact and medium
 * windows and short dialogs stay exactly as the platform lays them out. See docs/ADAPTIVE_FORM_WIDTH.md.
 */
internal fun previewWindowWidthLimit(laidOutWidthPx: Int, requestedWidth: Int, density: Float): Int? {
    val cap = previewFormMaxWidthPx(density)
    return if (laidOutWidthPx > cap && requestedWidth != cap) cap else null
}

/**
 * Keeps a shown inspection or comparison window no wider than the preview form.
 *
 * The platform sizes an alert window from its content and a minimum share of the display, so on an
 * expanded window a long value could stretch it across up to 1600 dp. Before each draw, a window laid
 * out wider than 840 dp is given exactly 840 dp and that draw is skipped, so the wide frame is never
 * shown. Its height, content, order, focus and dismissal are unchanged, and nothing reads the screen
 * size: the rule uses the width the window was actually laid out at. Call it after [Dialog.show].
 */
internal fun limitPreviewWindowWidth(dialog: Dialog) {
    val window = dialog.window ?: return
    val decor = window.decorView
    val observer = decor.viewTreeObserver
    if (!observer.isAlive) return
    observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (!dialog.isShowing) {
                decor.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                return true
            }
            val attributes = window.attributes
            val width = previewWindowWidthLimit(decor.width, attributes.width, decor.resources.displayMetrics.density)
                ?: return true
            window.setLayout(width, attributes.height)
            return false
        }
    })
}
