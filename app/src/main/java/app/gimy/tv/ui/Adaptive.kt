package app.gimy.tv.ui

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Phone layouts that follow the window width while the app runs: foldables
 * (folded / unfolded), split screen, rotation. The screens are not recreated
 * on these changes (lists, scroll position and playback stay), so they adapt
 * to the measured width instead of resource qualifiers.
 */
object Adaptive {

    /** From here on the layouts use the room (unfolded foldables, tablets). */
    const val WIDE_DP = 600f

    /** Columns of list rows (poster + text): one on a phone, two or three when wider. */
    fun listColumns(widthDp: Float): Int = (widthDp / 300f).toInt().coerceIn(1, 3)

    /** Columns of posters in the home sections: 3 on a phone, more when wider. */
    fun posterColumns(widthDp: Float): Int = (widthDp / 125f).toInt().coerceIn(3, 8)

    fun widthDp(v: View): Float = v.width / v.resources.displayMetrics.density

    /**
     * Calls [onWidth] (dp) after the first layout and whenever [v]'s width
     * changes. Runs on a later frame, so it may request layout.
     */
    fun onWidth(v: View, onWidth: (Float) -> Unit) {
        v.addOnLayoutChangeListener { view, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol && r > l) view.post { onWidth((r - l) / view.resources.displayMetrics.density) }
        }
        if (v.width > 0) v.post { onWidth(widthDp(v)) }
    }

    /** A list of rows that becomes a multi-column list on wide windows. */
    fun adaptiveList(list: RecyclerView) {
        val layout = GridLayoutManager(list.context, 1)
        list.layoutManager = layout
        onWidth(list) { w ->
            val n = listColumns(w)
            if (layout.spanCount != n) layout.spanCount = n
        }
    }

    /** Keeps [v]'s content at most [maxDp] wide, centred (extra side padding). */
    fun limitWidth(v: View, maxDp: Float) {
        val baseLeft = v.paddingLeft
        val baseRight = v.paddingRight
        onWidth(v) { w ->
            val extra = (((w - maxDp) / 2f).coerceAtLeast(0f) * v.resources.displayMetrics.density).toInt()
            if (v.paddingLeft != baseLeft + extra) v.setPadding(baseLeft + extra, v.paddingTop, baseRight + extra, v.paddingBottom)
        }
    }

    /** Max width (px) for a bottom sheet on a wide window. */
    fun sheetWidth(v: View): Int {
        val dm = v.resources.displayMetrics
        val max = (560 * dm.density).toInt()
        return if (dm.widthPixels > max) max else ViewGroup.LayoutParams.MATCH_PARENT
    }
}
