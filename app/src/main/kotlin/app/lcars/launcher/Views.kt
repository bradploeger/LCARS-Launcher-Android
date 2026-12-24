package app.lcars.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

fun View.dp(value: Float): Float = value * resources.displayMetrics.density
fun View.dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

/** Scaled text size in px. Capped, because LCARS blocks have a fixed height. */
fun View.sp(value: Float): Float =
    dp(value) * min(resources.configuration.fontScale, 1.3f)

fun lighten(color: Int): Int {
    fun up(shift: Int) = ((color shr shift and 0xFF) + 255) / 2 shl shift
    return (0xFF shl 24) or up(16) or up(8) or up(0)
}

object LcarsFont {
    private var cached: Typeface? = null
    fun get(context: Context): Typeface =
        cached ?: context.resources.getFont(R.font.antonio).also { cached = it }
}

class Battery(val percent: Int, val charging: Boolean) {
    /** Out of ten. */
    val litCells: Int get() = (percent + 9) / 10
}

/**
 * The swept corner that joins the side column to a horizontal bar.
 * [top] true: the bar is at the top and the column goes down. False: the reverse.
 */
class ElbowView(
    context: Context,
    private val top: Boolean,
    private val columnWidth: Float,
    private val barHeight: Float,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val bolt = Path()
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = LcarsFont.get(context)
        color = 0xFF000000.toInt()
    }

    /** Written at the top of the column. */
    var label = ""
        set(value) { field = value; invalidate() }

    /** Lights up the corner while it is pressed. */
    var lit = false
        set(value) { field = value; invalidate() }

    /** When set, the long part of the bar is a battery gauge, with the number in the box at its end. */
    var battery: Battery? = null
        set(value) { field = value; invalidate() }
    var palette: Palette = Palette.ALL[0]
        set(value) { field = value; invalidate() }

    init {
        // Room for both curves.
        minimumHeight = dp(76)
    }

    /** Takes only the height it is given, so it never stretches a wrap_content parent. */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) = setMeasuredDimension(
        MeasureSpec.getSize(widthSpec), resolveSize(suggestedMinimumHeight, heightSpec),
    )

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = buildPath(w.toFloat(), h.toFloat())

    private fun elbowEnd(w: Float) = columnWidth + (w - columnWidth) * 0.42f

    private fun buildPath(w: Float, h: Float) {
        val outer = min(dp(48f), h)
        val inner = min(dp(24f), h - barHeight)
        val end = elbowEnd(w)
        // Drawn as the "bar on top" version, then flipped if needed.
        path.reset()
        path.moveTo(0f, h)
        path.lineTo(0f, outer)
        path.arcTo(RectF(0f, 0f, 2 * outer, 2 * outer), 180f, 90f)
        path.lineTo(end, 0f)
        path.lineTo(end, barHeight)
        path.lineTo(columnWidth + inner, barHeight)
        path.arcTo(
            RectF(columnWidth, barHeight, columnWidth + 2 * inner, barHeight + 2 * inner), 270f, -90f,
        )
        path.lineTo(columnWidth, h)
        path.close()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val gap = dp(5f)
        val corner = if (top) palette.secondary else palette.primary
        paint.color = if (lit) lighten(corner) else corner
        canvas.save()
        if (!top) canvas.scale(1f, -1f, 0f, height / 2f)
        canvas.drawPath(path, paint)
        canvas.restore()

        val barTop = if (top) 0f else height - barHeight
        val start = elbowEnd(w) + gap
        val smallEnd = start + (w - start) * 0.16f
        val longEnd = start + (w - start) * 0.76f
        val small = RectF(start, barTop, smallEnd - gap, barTop + barHeight)
        val long = RectF(smallEnd, barTop, longEnd - gap, barTop + barHeight)
        val end = RectF(longEnd, barTop, w, barTop + barHeight)
        paint.color = palette.highlight
        canvas.drawRect(small, paint)
        paint.color = palette.secondary
        canvas.drawRect(end, paint)
        val charge = battery
        if (charge == null) {
            paint.color = palette.primary
            canvas.drawRect(long, paint)
        } else {
            drawCells(canvas, long, charge)
            drawText(canvas, "${charge.percent}%", end.centerX(), end.centerY(), Paint.Align.CENTER)
            if (charge.charging) drawBolt(canvas, small)
        }
        if (label.isNotEmpty()) drawText(canvas, label, columnWidth - dp(8f), dp(16f), Paint.Align.RIGHT)
    }

    /** Ten cells, one for each tenth of the charge. The last one to go out is still lit at 1%. */
    private fun drawCells(canvas: Canvas, area: RectF, charge: Battery) {
        val cellGap = dp(2f)
        val cell = (area.width() + cellGap) / 10
        val low = charge.percent <= 15 && !charge.charging
        for (i in 0 until 10) {
            paint.color = if (low) LOW_BATTERY else palette.primary
            paint.alpha = if (i < charge.litCells) 255 else 70
            val x = area.left + i * cell
            canvas.drawRect(x, area.top, x + cell - cellGap, area.bottom, paint)
        }
        paint.alpha = 255
    }

    private fun drawBolt(canvas: Canvas, area: RectF) {
        val u = area.height() * 0.4f
        val x = area.centerX()
        val y = area.centerY()
        bolt.rewind()
        bolt.moveTo(x + u * 0.25f, y - u)
        bolt.lineTo(x - u * 0.6f, y + u * 0.15f)
        bolt.lineTo(x - u * 0.05f, y + u * 0.15f)
        bolt.lineTo(x - u * 0.25f, y + u)
        bolt.lineTo(x + u * 0.6f, y - u * 0.15f)
        bolt.lineTo(x + u * 0.05f, y - u * 0.15f)
        bolt.close()
        paint.color = 0xFF000000.toInt()
        canvas.drawPath(bolt, paint)
    }

    private fun drawText(canvas: Canvas, text: String, x: Float, middle: Float, align: Paint.Align) {
        // Not scaled with the system font size: the bar has a fixed height.
        textPaint.textSize = dp(16f)
        textPaint.textAlign = align
        canvas.drawText(text, x, middle - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
    }

    private companion object {
        const val LOW_BATTERY = 0xFFFF4433.toInt()
    }
}

/** A solid block with a black label in its lower right corner. */
class BlockView(context: Context, private val rounded: Boolean = false) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = LcarsFont.get(context)
        textAlign = Paint.Align.RIGHT
        color = 0xFF000000.toInt()
    }
    var color: Int = 0
        set(value) { field = value; invalidate() }
    var label: String = ""
        set(value) { field = value; invalidate() }

    /** Makes the block as wide as its label. */
    fun fitLabel() {
        textPaint.textSize = sp(17f)
        // The same room at the end as onDraw leaves, so the label is never shrunk.
        minimumWidth = (textPaint.measureText(label.uppercase()) + dp(8f) * 1.5f + 1).toInt().coerceIn(dp(48), dp(180))
    }

    /** Takes only the space it is given, so it never stretches a wrap_content parent. */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) = setMeasuredDimension(
        resolveSize(suggestedMinimumWidth, widthSpec), resolveSize(suggestedMinimumHeight, heightSpec),
    )

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = if (isPressed || isFocused || isSelected) lighten(color) else color
        val w = width.toFloat()
        val h = height.toFloat()
        val r = if (rounded) h / 2 else 0f
        canvas.drawRoundRect(0f, 0f, w, h, r, r, paint)
        if (label.isEmpty()) return
        textPaint.textSize = sp(17f)
        val end = if (rounded) dp(24f) else dp(8f)
        val space = w - end * 1.5f
        // Shrink a longer label a little before cutting it off.
        val needed = textPaint.measureText(label.uppercase())
        if (needed > space) textPaint.textSize *= (space / needed * 0.98f).coerceAtLeast(0.7f)
        val text = TextUtils.ellipsize(label.uppercase(), textPaint, space, TextUtils.TruncateAt.END)
        val y = if (rounded) h / 2 - (textPaint.ascent() + textPaint.descent()) / 2 else h - dp(7f)
        canvas.drawText(text, 0, text.length, w - end, y, textPaint)
    }
}

/** One app: a rounded cap, the app's own icon on black, then the label block. */
class AppButton(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = LcarsFont.get(context)
        color = 0xFF000000.toInt()
    }
    private val path = Path()
    private var color = 0
    private var label = ""
    private var layout: StaticLayout? = null
    var app: AppEntry? = null
        private set
    var icon: Drawable? = null
        set(value) { field = value; invalidate() }

    fun bind(entry: AppEntry, color: Int, dimmed: Boolean) {
        app = entry
        this.color = color
        label = entry.label
        contentDescription = entry.label
        alpha = if (dimmed) 0.45f else 1f
        layout = null
        icon = null
    }

    private val iconSize get() = dp(38f)
    private val capWidth get() = dp(14f)
    private val bodyStart get() = capWidth + iconSize + dp(8f)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), dp(54))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { layout = null }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    private fun textLayout(): StaticLayout = layout ?: run {
        textPaint.textSize = sp(15f)
        val space = (width - bodyStart - dp(18f)).toInt().coerceAtLeast(1)
        // Shrink a little rather than break a long word across lines.
        val longest = label.split(' ').maxOf { textPaint.measureText(it) }
        if (longest > space) textPaint.textSize *= (space / longest * 0.98f).coerceAtLeast(0.7f)
        StaticLayout.Builder.obtain(label, 0, label.length, textPaint, space)
            .setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
            .setIncludePad(false)
            .setLineSpacing(0f, 0.92f)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
            .also { layout = it }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.color = if (isPressed || isFocused || isSelected) lighten(color) else color

        val r = dp(20f)
        path.rewind()
        path.addRoundRect(0f, 0f, capWidth, h, floatArrayOf(capWidth, r, 0f, 0f, 0f, 0f, capWidth, r), Path.Direction.CW)
        path.addRoundRect(bodyStart, 0f, w, h, floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f), Path.Direction.CW)
        canvas.drawPath(path, paint)

        icon?.let {
            val left = (capWidth + dp(4f)).toInt()
            val topEdge = ((h - iconSize) / 2).toInt()
            it.setBounds(left, topEdge, left + iconSize.toInt(), topEdge + iconSize.toInt())
            it.draw(canvas)
        }

        val text = textLayout()
        canvas.save()
        canvas.translate(bodyStart + dp(6f), (h - text.height) / 2)
        text.draw(canvas)
        canvas.restore()
    }
}

/** The A to Z strip beside the full app list. Tap or drag to jump. */
class IndexRail(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = LcarsFont.get(context)
        textAlign = Paint.Align.CENTER
    }
    private var active = -1
    var onLetter: (Char) -> Unit = {}
    var color: Int = 0
        set(value) { field = value; invalidate() }
    var letters: List<Char> = emptyList()
        set(value) { field = value; active = -1; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (letters.isEmpty()) return
        val cell = height.toFloat() / letters.size
        textPaint.textSize = min(sp(14f), cell * 0.85f)
        for ((i, letter) in letters.withIndex()) {
            if (i == active) {
                paint.color = color
                canvas.drawRect(0f, i * cell, width.toFloat(), (i + 1) * cell, paint)
            }
            textPaint.color = if (i == active) 0xFF000000.toInt() else color
            val y = (i + 0.5f) * cell - (textPaint.ascent() + textPaint.descent()) / 2
            canvas.drawText(letter.toString(), width / 2f, y, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (letters.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val i = (event.y / height * letters.size).toInt().coerceIn(0, letters.lastIndex)
                if (i != active) {
                    active = i
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onLetter(letters[i])
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = -1
                invalidate()
            }
        }
        return true
    }
}
