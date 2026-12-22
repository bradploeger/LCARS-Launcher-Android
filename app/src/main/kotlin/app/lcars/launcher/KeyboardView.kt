package app.lcars.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

enum class KeyAction { TEXT, CLEAR, DELETE, ANDROID_KEYBOARD, OPEN }

/** One key. [weight] is its width, where a letter is 1. [labelShift] moves the label, in letter widths. */
class Key(val action: KeyAction, val text: String = "", val weight: Float = 1f, val labelShift: Float = 0f)

/**
 * The keyboard for app search. It only has what finding an app needs: search ignores case and
 * accents, so there is no shift and there are no accented letters.
 */
class KeyboardView(context: Context) : View(context) {
    private class Placed(val key: Key, val row: Int, val cell: RectF, val face: RectF, val first: Boolean, val last: Boolean)

    var onKey: (Key) -> Unit = {}

    /** Keys that would do something now. The others are gray and ignore touches. */
    var live: Set<Key> = emptySet()
        set(value) { field = value; invalidate() }
    var palette = Palette.ALL[0]
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = LcarsFont.get(context)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val timer = Handler(Looper.getMainLooper())
    private var placed: List<Placed> = emptyList()

    // The key under the finger that went down last.
    private var pointer = NO_POINTER
    private var pressed: Placed? = null
    private var repeated = false

    // A phone on its side has little height, so it gets lower keys and no number row.
    private val short = resources.configuration.screenHeightDp < 480
    val rows: List<List<Key>> = if (short) ROWS.drop(1) else ROWS
    private val rowHeight = dp(if (short) 38f else 50f)
    private val gap = dp(4f)
    private val barHeight = dp(10f)
    private val top = barHeight + dp(6f)

    init {
        contentDescription = context.getString(R.string.keyboard)
    }

    // ---- Size ----

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (top + rows.size * rowHeight).toInt())

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val margin = gap / 2
        placed = rows.flatMapIndexed { r, row ->
            val unit = (w - 2 * margin) / row.sumOf { it.weight.toDouble() }.toFloat()
            var x = margin
            row.mapIndexed { i, key ->
                val y = top + r * rowHeight
                val cell = RectF(x, y, x + key.weight * unit, y + rowHeight)
                x = cell.right
                Placed(key, r, cell, RectF(cell).apply { inset(gap / 2, gap / 2) }, i == 0, i == row.lastIndex)
            }
        }
    }

    // ---- Drawing ----

    private fun colorOf(p: Placed): Int = if (p.key in live) liveColorOf(p) else DEAD_KEY

    private fun liveColorOf(p: Placed): Int = when (p.key.action) {
        KeyAction.CLEAR, KeyAction.DELETE -> palette.buttons[4]
        KeyAction.ANDROID_KEYBOARD -> palette.buttons[3]
        KeyAction.OPEN -> palette.primary
        KeyAction.TEXT -> when (rows.size - p.row) {
            4 -> palette.primary
            3 -> palette.buttons[1]
            2 -> palette.highlight
            else -> palette.secondary
        }
    }

    private fun labelOf(key: Key): String = when (key.action) {
        KeyAction.TEXT -> key.text.trim()
        KeyAction.CLEAR -> context.getString(R.string.key_clear)
        KeyAction.DELETE -> context.getString(R.string.key_delete)
        KeyAction.OPEN -> context.getString(R.string.key_open)
        KeyAction.ANDROID_KEYBOARD -> ""
    }

    override fun onDraw(canvas: Canvas) {
        drawBar(canvas)
        for (p in placed) {
            val color = colorOf(p)
            paint.color = if (p === pressed) lighten(color) else color
            drawFace(canvas, p.face, p.first, p.last)
            textPaint.color = if (p.key in live) Color.BLACK else DEAD_LABEL
            if (p.key.action == KeyAction.ANDROID_KEYBOARD) drawGlobe(canvas, p.face)
            drawLabel(canvas, labelOf(p.key), p.face, p.key.labelShift * p.cell.width() / p.key.weight)
        }
        drawPreview(canvas)
    }

    private fun drawBar(canvas: Canvas) {
        val colors = intArrayOf(palette.secondary, palette.highlight, palette.primary, palette.secondary)
        val ends = floatArrayOf(0.4f, 0.47f, 0.86f, 1f)
        var x = 0f
        for (i in colors.indices) {
            val end = width * ends[i]
            paint.color = colors[i]
            canvas.drawRect(x, 0f, if (i == colors.lastIndex) end else end - gap, barHeight, paint)
            x = end
        }
    }

    private fun drawFace(canvas: Canvas, face: RectF, roundLeft: Boolean, roundRight: Boolean) {
        val small = dp(4f)
        val large = dp(18f)
        val l = if (roundLeft) large else small
        val r = if (roundRight) large else small
        path.rewind()
        path.addRoundRect(face, floatArrayOf(l, l, r, r, r, r, l, l), Path.Direction.CW)
        canvas.drawPath(path, paint)
    }

    private fun drawLabel(canvas: Canvas, label: String, face: RectF, shiftX: Float) {
        if (label.isEmpty()) return
        textPaint.textSize = minOf(dp(if (label.length == 1) 24f else 17f), face.height() * 0.62f)
        val space = face.width() - dp(8f)
        val needed = textPaint.measureText(label)
        if (needed > space) textPaint.textSize *= space / needed
        val y = face.centerY() - (textPaint.ascent() + textPaint.descent()) / 2
        canvas.drawText(label, face.centerX() + shiftX, y, textPaint)
    }

    private fun drawGlobe(canvas: Canvas, face: RectF) {
        val r = dp(9f)
        val x = face.centerX()
        val y = face.centerY()
        paint.color = Color.BLACK
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.6f)
        canvas.drawCircle(x, y, r, paint)
        canvas.drawOval(x - r * 0.45f, y - r, x + r * 0.45f, y + r, paint)
        canvas.drawLine(x - r, y, x + r, y, paint)
        paint.style = Paint.Style.FILL
    }

    /** Repeats the pressed letter above the finger that hides it. */
    private fun drawPreview(canvas: Canvas) {
        val p = pressed ?: return
        if (p.key.action != KeyAction.TEXT || p.key.text == " " || p.row == 0) return
        val unit = p.cell.width() / p.key.weight
        val middle = p.cell.centerX() + p.key.labelShift * unit
        val half = unit * 0.6f
        val x = middle.coerceIn(half, width - half)
        val face = RectF(x - half, p.cell.top - rowHeight, x + half, p.cell.top)
        paint.color = Color.BLACK
        canvas.drawRect(face.left - gap, face.top - gap, face.right + gap, face.bottom, paint)
        paint.color = Color.WHITE
        drawFace(canvas, face, roundLeft = true, roundRight = true)
        textPaint.color = Color.BLACK
        drawLabel(canvas, labelOf(p.key), face, 0f)
    }

    // ---- Touch ----

    /** The live key at a point. A touch in a gap or just past an edge counts for the nearest key. */
    private fun keyAt(x: Float, y: Float): Placed? {
        val row = ((y - top) / rowHeight).toInt().coerceIn(0, rows.lastIndex)
        val inRow = placed.filter { it.row == row }
        return (inRow.firstOrNull { x < it.cell.right } ?: inRow.lastOrNull())?.takeIf { it.key in live }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Fast typing puts the next finger down before the last one is up. Type that key now.
                if (pointer != NO_POINTER) release()
                val i = event.actionIndex
                pointer = event.getPointerId(i)
                press(keyAt(event.getX(i), event.getY(i)))
                if (pressed != null) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            MotionEvent.ACTION_MOVE -> {
                val i = event.findPointerIndex(pointer)
                val key = if (i >= 0) keyAt(event.getX(i), event.getY(i)) else pressed
                if (key !== pressed && !repeated) press(key)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                if (event.getPointerId(event.actionIndex) == pointer) release()
            MotionEvent.ACTION_CANCEL -> cancelTouch()
        }
        return true
    }

    private fun press(p: Placed?) {
        timer.removeCallbacksAndMessages(null)
        pressed = p
        repeated = false
        if (p?.key?.action == KeyAction.DELETE) {
            timer.postDelayed({ repeatDelete(p.key) }, ViewConfiguration.getLongPressTimeout().toLong())
        }
        invalidate()
    }

    private fun repeatDelete(key: Key) {
        repeated = true
        timer.postDelayed({ repeatDelete(key) }, REPEAT_MS)
        onKey(key)
    }

    private fun release() {
        val key = pressed?.key.takeIf { !repeated }
        cancelTouch()
        key?.let(onKey)
    }

    private fun cancelTouch() {
        press(null)
        pointer = NO_POINTER
    }

    override fun onDetachedFromWindow() {
        cancelTouch()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val NO_POINTER = -1
        const val REPEAT_MS = 50L
        const val DEAD_KEY = 0xFF2B2B2E.toInt()
        const val DEAD_LABEL = 0xFF77777C.toInt()

        fun letters(chars: String) = chars.map { Key(KeyAction.TEXT, it.toString()) }

        val ROWS: List<List<Key>> = listOf(
            letters("1234567890"),
            letters("QWERTYUIOP"),
            // A and L fill the space at the edges, but keep their usual place under the finger.
            listOf(Key(KeyAction.TEXT, "A", 1.5f, 0.25f)) + letters("SDFGHJK") + Key(KeyAction.TEXT, "L", 1.5f, -0.25f),
            listOf(Key(KeyAction.CLEAR, weight = 1.5f)) + letters("ZXCVBNM") + Key(KeyAction.DELETE, weight = 1.5f),
            listOf(
                Key(KeyAction.ANDROID_KEYBOARD, weight = 1.5f),
                Key(KeyAction.TEXT, " ", 6f),
                Key(KeyAction.OPEN, weight = 2.5f),
            ),
        )
    }
}
