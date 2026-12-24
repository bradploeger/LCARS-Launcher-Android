package app.lcars.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.min

/** One file: a cap with its type or a small picture of it, then a block with its name and details. */
class FileRow(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = LcarsFont.get(context)
        color = 0xFF000000.toInt()
    }
    private val path = Path()
    private var color = 0
    private var tag = ""
    private var detail = ""

    /** Read by the thread that loads pictures, to skip rows that have scrolled away. */
    @Volatile
    var item: FileItem? = null
        private set
    var picture: Bitmap? = null
        set(value) { field = value; invalidate() }

    fun bind(item: FileItem, color: Int, tag: String, detail: String) {
        this.item = item
        this.color = color
        this.tag = tag
        this.detail = detail
        contentDescription = "${item.name}, $detail"
        picture = null
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), dp(54))

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val item = item ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        val cap = dp(54f)
        val start = cap + dp(5f)
        val r = dp(20f)
        paint.color = if (isPressed || isFocused || isSelected) lighten(color) else color
        path.rewind()
        path.addRoundRect(0f, 0f, cap, h, floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r), Path.Direction.CW)
        canvas.save()
        val image = picture
        if (image == null) {
            canvas.drawPath(path, paint)
            textPaint.textSize = sp(17f)
            textPaint.textAlign = Paint.Align.CENTER
            val needed = textPaint.measureText(tag)
            textPaint.textSize *= min(1f, (cap - dp(10f)) / needed.coerceAtLeast(1f))
            canvas.drawText(tag, cap / 2, h / 2 - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
        } else {
            canvas.clipPath(path)
            val side = min(image.width, image.height)
            val x = (image.width - side) / 2
            val y = (image.height - side) / 2
            canvas.drawBitmap(image, Rect(x, y, x + side, y + side), RectF(0f, 0f, cap, h), paint)
        }
        canvas.restore()

        path.rewind()
        path.addRoundRect(start, 0f, w, h, floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f), Path.Direction.CW)
        canvas.drawPath(path, paint)
        textPaint.textAlign = Paint.Align.LEFT
        val space = w - start - dp(24f)
        fun line(text: String, size: Float, y: Float) {
            textPaint.textSize = sp(size)
            // Cut in the middle, because the end of a file name often tells files apart.
            val fitted = TextUtils.ellipsize(text, textPaint, space, TextUtils.TruncateAt.MIDDLE)
            canvas.drawText(fitted, 0, fitted.length, start + dp(10f), y, textPaint)
        }
        line(item.name, 17f, h * 0.45f)
        line(detail, 13f, h * 0.84f)
    }
}
