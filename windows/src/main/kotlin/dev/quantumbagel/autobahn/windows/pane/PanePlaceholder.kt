// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible

/**
 * The words over a pane that does not show its app: the app's icon and name, one line, at most one more, and up to three
 * buttons. Drawn in the host's [PaneLook]. It takes every touch on it, so none reaches an app underneath. In a small
 * window the icon goes first and the rest scrolls, so a button can always be reached.
 */
@SuppressLint("ViewConstructor")
internal class PanePlaceholder(context: Context, look: PaneLook) : ScrollView(context) {
    var onAction: (() -> Unit)? = null
    var onSecondAction: (() -> Unit)? = null
    var onThirdAction: (() -> Unit)? = null

    private val icon = ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val name = line().apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val message = line().apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val detail = line()
    private val first = button { onAction?.invoke() }
    private val second = button { onSecondAction?.invoke() }
    private val third = button { onThirdAction?.invoke() }
    private val buttons = LinearLayout(context).apply { gravity = Gravity.CENTER }
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }

    val text: CharSequence get() = message.text

    var look: PaneLook = look
        set(value) {
            if (field == value) return
            field = value
            dress()
        }

    init {
        isFillViewport = true
        // It can hold the focus while its app is away. Only its buttons are something to press.
        defaultFocusHighlightEnabled = false
        listOf(icon, name, message, detail).forEach { column.addView(it) }
        listOf(first, second, third).forEach { buttons.addView(it) }
        column.addView(buttons, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, WRAP_CONTENT))
        dress()
    }

    fun say(words: PaneCover) {
        put(message, words.message)
        put(detail, words.detail)
        put(first, words.action)
        put(second, words.secondAction)
        put(third, words.thirdAction)
        buttons.isVisible = first.isVisible || second.isVisible || third.isVisible
    }

    fun identify(label: CharSequence, picture: Drawable?) {
        name.text = label
        icon.setImageDrawable(picture)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val beside = MeasureSpec.getSize(widthMeasureSpec) >= look.targetPx * BESIDE_FROM_TARGETS * (if (third.isVisible) 3 else 2) / 2
        val orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (buttons.orientation != orientation) buttons.orientation = orientation
        // The icon goes where the words and buttons would not all fit under it.
        column.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val withIcon = column.measuredHeight + if (icon.isVisible) 0 else look.iconPx + look.spacePx
        val room = withIcon <= MeasureSpec.getSize(heightMeasureSpec)
        if (icon.isVisible != room) icon.isVisible = room
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun dress() {
        val l = look
        setBackgroundColor(l.background)
        column.setPadding(l.spacePx * 2, l.spacePx, l.spacePx * 2, l.spacePx)
        icon.layoutParams = LinearLayout.LayoutParams(l.iconPx, l.iconPx).apply { bottomMargin = l.spacePx }
        style(name, l.titlePx, l.text, l.titleFont)
        style(message, l.textPx, l.text, l.textFont)
        style(detail, l.textPx, l.mutedText, l.textFont)
        (buttons.layoutParams as LinearLayout.LayoutParams).topMargin = l.spacePx
        style(first, l.button, l.buttonText)
        style(second, l.secondButton, l.secondButtonText)
        style(third, l.secondButton, l.secondButtonText)
        requestLayout()
    }

    private fun style(view: TextView, px: Float, color: Int, font: Typeface?) {
        view.typeface = font ?: Typeface.DEFAULT
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
        view.setTextColor(color)
    }

    private fun style(view: Button, ground: Int, ink: Int) {
        val l = look
        style(view, l.buttonTextPx, ink, l.buttonFont)
        val shape = GradientDrawable().apply {
            setColor(ground)
            cornerRadius = l.cornerPx
        }
        view.background = RippleDrawable(ColorStateList.valueOf((ink and 0xffffff) or (0x33 shl 24)), shape, null)
        view.minimumHeight = l.targetPx
        view.minHeight = l.targetPx
        view.minWidth = l.targetPx * 2
        view.setPadding(l.spacePx * 2, l.spacePx, l.spacePx * 2, l.spacePx)
        view.layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            setMargins(l.spacePx / 2, l.spacePx / 2, l.spacePx / 2, l.spacePx / 2)
        }
    }

    private fun put(view: TextView, words: CharSequence?) {
        view.text = words
        view.isVisible = !words.isNullOrBlank()
    }

    private fun line() = TextView(context).apply { gravity = Gravity.CENTER }

    private fun button(click: () -> Unit) = Button(context).apply {
        isAllCaps = false
        stateListAnimator = null
        visibility = View.GONE
        setOnClickListener { click() }
    }

    private companion object {
        /** Two buttons go beside each other from a window this many button heights wide, and three from half as much again. */
        const val BESIDE_FROM_TARGETS = 6
    }
}
