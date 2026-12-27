package com.example.livetv.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The right-hand panel over the picture (Channel options, Display mode, Closed captions): a title and a list of rows.
 * The highlighted row is a light box with dark text; Up and Down loop; Back closes.
 */
class SidePanel(private val activity: Activity, private val title: String, private val rows: () -> List<Row>) {

    /** [radio] null = ordinary row; true/false = a choice that is on or off. */
    class Row(
        val title: String,
        val subtitle: String? = null,
        val radio: Boolean? = null,
        val dimmed: Boolean = false,
        val onClick: () -> Unit
    )

    private val dialog = Dialog(activity)
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    fun show(focusIndex: Int = 0): SidePanel {
        val palette = Themes.current(activity)
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                // Always solid enough to read, even with a very see-through theme setting.
                setColor((palette.groupsPanel(255) and 0x00FFFFFF) or (Themes.panelAlpha(activity).coerceAtLeast(205) shl 24))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(10), dp(14), dp(10), dp(10))
        }
        panel.addView(TextView(activity).apply {
            text = title; textSize = 20f; setTextColor(palette.text); maxLines = 2
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(14), 0, dp(14), dp(10))
        })
        list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(activity).apply { isFocusable = false; addView(list) }
        panel.addView(scroll)

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(panel)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)          // keep the picture visible
            setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            val lp = attributes
            lp.width = (activity.resources.displayMetrics.widthPixels * 0.36f).toInt()
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT
            lp.x = dp(16)
            attributes = lp
        }
        fill(focusIndex)
        dialog.show()
        return this
    }

    private fun fill(focusIndex: Int) {
        val palette = Themes.current(activity)
        list.removeAllViews()
        val views = rows().map { row ->
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isFocusableInTouchMode = false; isClickable = true
                background = palette.rowBackground(dp(8).toFloat())
                setPadding(dp(14), dp(7), dp(14), dp(7))
                alpha = if (row.dimmed) 0.55f else 1f
                setOnClickListener { row.onClick() }
            }
            if (row.radio != null) box.addView(TextView(activity).apply {
                text = if (row.radio) "◉" else "○"
                textSize = 18f; setTextColor(palette.titleColors()); isDuplicateParentStateEnabled = true
                setPadding(0, 0, dp(14), 0)
            })
            val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
            texts.addView(TextView(activity).apply {
                text = row.title; textSize = 15f; setTextColor(palette.titleColors()); isDuplicateParentStateEnabled = true
            })
            if (!row.subtitle.isNullOrBlank()) texts.addView(TextView(activity).apply {
                text = row.subtitle; textSize = 12f; setTextColor(palette.dimColors()); isDuplicateParentStateEnabled = true
            })
            box.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(box, LinearLayout.LayoutParams(-1, -2))
            box as View
        }
        views.chainVertically()
        views.getOrNull(focusIndex.coerceIn(0, (views.size - 1).coerceAtLeast(0)))?.let { v -> v.post { v.requestFocus() } }
    }

    /** Redraws the rows after a change, keeping the highlight where it was. */
    fun refresh() {
        val at = (0 until list.childCount).firstOrNull { list.getChildAt(it).hasFocus() } ?: 0
        fill(at)
    }

    fun dismiss() = dialog.dismiss()
}
