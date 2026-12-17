package ai.pickyour.android.preview

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * The widest the preview form grows, in dp, including its 24 dp design spacing.
 *
 * It equals the first expanded width (840 dp), so compact and medium windows keep
 * filling the window while expanded and wider windows reuse the widest geometry a
 * medium window already shows. See docs/ADAPTIVE_FORM_WIDTH.md.
 */
internal const val PREVIEW_FORM_MAX_WIDTH_DP = 840

/** The form's widest width in pixels at [density], rounded to the nearest pixel. */
internal fun previewFormMaxWidthPx(density: Float): Int = (PREVIEW_FORM_MAX_WIDTH_DP * density + 0.5f).toInt()

/**
 * A width offered by a parent, clamped to the form's widest width.
 * The mode is kept, so an exact parent width stays exact and a limit stays a limit;
 * an unspecified width becomes a limit at the widest width.
 */
internal fun previewFormWidthSpec(widthMeasureSpec: Int, density: Float): Int {
    val cap = previewFormMaxWidthPx(density)
    val mode = View.MeasureSpec.getMode(widthMeasureSpec)
    val size = View.MeasureSpec.getSize(widthMeasureSpec)
    return when {
        mode == View.MeasureSpec.UNSPECIFIED ->
            View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST)
        size > cap -> View.MeasureSpec.makeMeasureSpec(cap, mode)
        else -> widthMeasureSpec
    }
}

/** Fills the scroll viewport's width and centres the form when the form stops growing. */
internal fun previewFormLayoutParams(): FrameLayout.LayoutParams = FrameLayout.LayoutParams(
    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)

/**
 * The preview's vertical form. It measures like a [LinearLayout] up to
 * [PREVIEW_FORM_MAX_WIDTH_DP] and no wider, from the width it is actually given, so
 * window insets, split-screen and freeform windows are respected without reading the
 * screen size. Its children, order, focus and saved state are unchanged.
 */
internal class PreviewFormLayout(context: Context) : LinearLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(previewFormWidthSpec(widthMeasureSpec, resources.displayMetrics.density), heightMeasureSpec)
    }
}
