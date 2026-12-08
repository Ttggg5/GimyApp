package app.gimy.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/** A mouse-pointer overlay used in "cursor mode" (D-pad moves a pointer). */
class CursorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var cx = -1f
        private set
    var cy = -1f
        private set

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2f * d
        strokeJoin = Paint.Join.ROUND
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66D8302B
        style = Paint.Style.FILL
    }
    private val arrow = Path().apply {
        val s = 26f * d
        moveTo(0f, 0f)
        lineTo(0f, s)
        lineTo(s * 0.28f, s * 0.75f)
        lineTo(s * 0.48f, s * 1.12f)
        lineTo(s * 0.62f, s * 1.05f)
        lineTo(s * 0.43f, s * 0.70f)
        lineTo(s * 0.75f, s * 0.70f)
        close()
    }

    init {
        isClickable = false
        isFocusable = false
    }

    fun centerIfUnset() {
        if (cx < 0 || cy < 0 || cx > width || cy > height) {
            cx = width / 2f
            cy = height / 2f
        }
        invalidate()
    }

    fun moveTo(x: Float, y: Float) {
        cx = x.coerceIn(0f, (width - 1).coerceAtLeast(0).toFloat())
        cy = y.coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (cx < 0) return
        canvas.drawCircle(cx, cy, 14f * d, ring)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, stroke)
        canvas.restore()
    }
}
