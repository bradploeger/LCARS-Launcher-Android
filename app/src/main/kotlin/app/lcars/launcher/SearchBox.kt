package app.lcars.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.EditText

/** The search field. It draws the rest of the best match, dimmed, after what was typed. */
class SearchBox(context: Context) : EditText(context) {
    private val completionPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    var completion = ""
        set(value) { field = value; invalidate() }

    /** Which letters come next depends on where the cursor is, as well as on the text. */
    var onCursorMoved: () -> Unit = {}

    override fun onSelectionChanged(start: Int, end: Int) {
        super.onSelectionChanged(start, end)
        // The base class calls this before this class is set up.
        @Suppress("UNNECESSARY_SAFE_CALL")
        onCursorMoved?.invoke()
    }

    /** The text as it would be with [added] typed at the cursor. */
    fun textWith(added: String): String {
        val start = minOf(selectionStart, selectionEnd).coerceAtLeast(0)
        val end = maxOf(selectionStart, selectionEnd).coerceAtLeast(0)
        return text.replaceRange(start, end, added).toString()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val lines = layout ?: return
        if (completion.isEmpty() || length() == 0) return
        completionPaint.set(paint)
        completionPaint.color = currentTextColor
        completionPaint.alpha = 120
        val x = totalPaddingLeft + lines.getPrimaryHorizontal(length())
        canvas.drawText(completion, x, baseline.toFloat(), completionPaint)
    }
}

/** The part of [app]'s name that is still to type after [query], or nothing if it starts differently. */
fun completionOf(app: AppEntry?, query: String): String {
    if (app == null || query.isBlank() || !app.searchText.startsWith(plain(query))) return ""
    val rest = app.label.drop(query.length)
    return if (query.any { it.isLowerCase() }) rest else rest.uppercase()
}
