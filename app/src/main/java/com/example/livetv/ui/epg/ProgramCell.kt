package com.example.livetv.ui.epg

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.widget.TextView

/**
 * One block in the TV guide. When the block starts off the left edge of the screen, its title is drawn at the
 * edge of what you can see (marked "‹": it started earlier) instead of being scrolled out of view with the start.
 * A block also shows the part of itself that is being recorded or scheduled (light red) or has a reminder
 * (light blue).
 */
class ProgramCell(context: Context) : TextView(context) {

    /**
     * A stretch of this block that is recorded: [from]..[to] in pixels from its left edge. [startEdge] and
     * [endEdge] say the recording starts or ends inside this block. [labels] are tried longest first.
     */
    class Span(
        val from: Float, val to: Float, val live: Boolean, val reminder: Boolean, val startEdge: Boolean, val endEdge: Boolean,
        val labels: List<String>
    )

    private var hidden = 0                  // how much of the block is off the left edge
    private var moved: StaticLayout? = null
    private var movedRoom = 0
    private var spans: List<Span> = emptyList()

    fun hideLeft(px: Int) {
        if (px == hidden) return
        hidden = px
        invalidate()
    }

    fun mark(list: List<Span>) {
        if (spans.isEmpty() && list.isEmpty()) return
        spans = list
        invalidate()
    }

    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, after: Int) {
        super.onTextChanged(text, start, before, after)
        moved = null
    }

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = 9f * resources.displayMetrics.scaledDensity
        color = 0xFFFFFFFF.toInt()
    }
    private val corners = Path()

    private fun drawMarks(canvas: Canvas) {
        if (spans.isEmpty()) return
        canvas.save()
        corners.reset()
        corners.addRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 6 * d, 6 * d, Path.Direction.CW)
        canvas.clipPath(corners)
        // the boxes first, then the labels on top of all of them
        for (s in spans) {
            val right = maxOf(s.to, s.from + 2 * d)
            fill.color = when { s.reminder -> 0x4D40C4FF; s.live -> 0x59FF1744; else -> 0x40FF1744 }
            canvas.drawRect(s.from, 0f, right, height.toFloat(), fill)
            if (s.live) {
                fill.color = RED
                canvas.drawRect(s.from, height - 3 * d, right, height.toFloat(), fill)
                if (s.startEdge) canvas.drawRect(s.from, 0f, s.from + 3 * d, height.toFloat(), fill)
                if (s.endEdge) canvas.drawRect(right - 3 * d, 0f, right, height.toFloat(), fill)
            }
        }
        var taken = 0f                                   // where the previous label ends
        for (s in spans) {
            // At the top, from the start of the stretch (or the screen's edge if that is off screen).
            val at = maxOf(maxOf(s.from, hidden.toFloat()) + 6 * d, taken + 4 * d)
            val room = maxOf(s.to, s.from) - at - 4 * d
            val label = s.labels.firstOrNull { words.measureText(it) + 8 * d <= room } ?: continue
            taken = at + words.measureText(label) + 8 * d
            fill.color = if (s.reminder) BLUE else RED
            canvas.drawRoundRect(RectF(at, 2 * d, taken, 14 * d), 3 * d, 3 * d, fill)
            canvas.drawText(label, at + 4 * d, 11.5f * d, words)
        }
        canvas.restore()
    }

    override fun onDraw(canvas: Canvas) {
        drawMarks(canvas)
        if (hidden <= 0) { super.onDraw(canvas); return }
        val room = width - hidden - paddingLeft - paddingRight
        if (room < paddingLeft * 4 || text.isEmpty()) return          // only a sliver left: nothing readable fits
        paint.color = currentTextColor                                // follows the highlight
        val layout = moved?.takeIf { movedRoom == room } ?: build(room).also { moved = it; movedRoom = room }
        canvas.save()
        canvas.translate((hidden + paddingLeft).toFloat(), paddingTop + (height - paddingTop - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun build(room: Int): StaticLayout {
        val title = if (tag != null) "‹ $text" else text.toString()  // empty stretches have no start to point to
        return StaticLayout.Builder.obtain(title, 0, title.length, paint, room)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
    }

    private companion object {
        const val RED = 0xFFD50032.toInt()
        const val BLUE = 0xFF0277BD.toInt()
    }
}
