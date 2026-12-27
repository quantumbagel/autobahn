// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * The probe's whole UI, built in code so the same panel can live in an Activity window or inside a
 * SurfaceControlViewHost owned by the probe's own service.
 *
 * It shows, and publishes to [ProbeStateStore] and logcat, everything an experiment needs to know
 * without a screenshot: tap count, last touch, window bounds in px and dp, density, display id,
 * restored-state marker, IME focus and the last audio route.
 */
class ProbePanel(
    private val context: Context,
    val variant: String,
    private val displayId: () -> Int,
    private val windowBounds: () -> Rect,
) {
    /** Free-form facts set by the host (lifecycle, config changes, multi-window state). Main thread only. */
    val extras = LinkedHashMap<String, String>()

    var count = 0
        private set
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var lastRawX = Float.NaN
    private var lastRawY = Float.NaN
    private var lastAction = "none"
    private var restored = false
    private var restoredFromCount = -1
    private var imeFocus = false
    private var imeVisible = false
    private var audioRoute = "not played"

    private val title = TextView(context).apply {
        text = "Autobahn probe: $variant"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(Color.BLACK)
    }
    private val counterText = TextView(context).apply {
        tag = "probe.counter"
        setAutoSizeTextTypeUniformWithConfiguration(12, 72, 2, TypedValue.COMPLEX_UNIT_SP)
        setTextColor(Color.BLACK)
        gravity = Gravity.CENTER
    }
    private val restoredMarker = TextView(context).apply {
        tag = "probe.restoredMarker"
        text = "RESTORED"
        setTextColor(Color.rgb(0, 110, 0))
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val tapRegion = FrameLayout(context).apply {
        tag = "probe.tapRegion"
        contentDescription = "probe tap region"
        setBackgroundColor(Color.rgb(200, 225, 255))
        addView(
            counterText,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        addView(
            restoredMarker,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ),
        )
    }
    private val info = TextView(context).apply {
        tag = "probe.info"
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setTextColor(Color.DKGRAY)
    }
    private val edit = EditText(context).apply {
        tag = "probe.edit"
        hint = "type here (IME focus test)"
        setSingleLine(true)
    }
    private val toneButton = Button(context).apply {
        tag = "probe.toneButton"
        text = "Play tone"
    }

    /**
     * A deterministic stand-in for a hosted app that opens another screen by itself (a real app's banner into Settings):
     * this button, or the provider call `open_app_info`, opens this app's own system app-info page from the activity in
     * the pane. It is the bottom-most child, so a test with no access to the provider can tap it at the pane's bottom.
     */
    private val appInfoButton = Button(context).apply {
        tag = "probe.appInfoButton"
        text = "Open own app info"
        maxLines = 1
        setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP)
    }

    val root: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
        // Tablet-sized controls used to squeeze the target to zero height on a short car display.
        // Split the available height above the fixed app-info button; let diagnostics scroll.
        addView(tapRegion, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f))
        val details = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(info)
            addView(edit)
            addView(toneButton)
            if (context is ProbeActivityBase &&
                context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                addView(Button(context).apply {
                    setText(R.string.fixture_schedule)
                    setOnClickListener { NotificationFixture.schedule(context) }
                })
            }
        }
        addView(
            ScrollView(context).apply { addView(details) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f),
        )
        addView(appInfoButton)
    }

    init {
        ProbeStateStore.registerPanel(variant, this)
        installTouch()
        edit.setOnFocusChangeListener { _, hasFocus ->
            imeFocus = hasFocus
            refresh()
        }
        toneButton.setOnClickListener { playTone() }
        appInfoButton.setOnClickListener { openOwnAppInfo() }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                imeVisible = insets.isVisible(WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            }
            refresh()
            insets
        }
        root.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) refresh()
        }
        tapRegion.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refresh() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installTouch() {
        tapRegion.setOnTouchListener { _, event ->
            lastX = event.x
            lastY = event.y
            lastRawX = event.rawX
            lastRawY = event.rawY
            lastAction = MotionEvent.actionToString(event.actionMasked)
            if (event.actionMasked == MotionEvent.ACTION_UP) count++
            refresh()
            true
        }
    }

    fun saveInto(out: Bundle) {
        out.putInt(KEY_COUNT, count)
    }

    fun restoreFrom(saved: Bundle?) {
        if (saved != null && saved.containsKey(KEY_COUNT)) {
            count = saved.getInt(KEY_COUNT)
            restored = true
            restoredFromCount = count
        }
    }

    /** A programmatic tap, used only by the state-restoration experiment; real touch goes through [installTouch]. */
    fun tapInternally() {
        count++
        lastAction = "internal"
        refresh()
    }

    /** Asks for focus in the EditText and for the soft keyboard, as any app would. */
    fun requestEditFocus() {
        edit.requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(edit, 0)
        refresh()
    }

    /**
     * Opens this package's own app-info page in Settings, from the context this panel lives in (so it opens on the
     * display and in the task of the activity, as a real app's own link would). Returns whether a screen took it.
     */
    fun openOwnAppInfo(): Boolean {
        val intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        if (!isActivityContext(context)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        extras["appInfoRequested"] = "true"
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            extras["appInfoError"] = e.javaClass.simpleName
            refresh()
            false
        }
    }

    private fun isActivityContext(c: Context): Boolean {
        var current: Context? = c
        while (current is ContextWrapper) {
            if (current is Activity) return true
            current = current.baseContext
        }
        return false
    }

    fun playTone() {
        audioRoute = "playing"
        refresh()
        ToneRunner.play(context) { route ->
            root.post {
                audioRoute = route
                refresh()
            }
        }
    }

    fun refresh() {
        val bounds = windowBounds()
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val cfg = context.resources.configuration
        val imm = context.getSystemService(InputMethodManager::class.java)
        val imeActive = imm?.isActive(edit) == true
        counterText.text = count.toString()
        val tapLocation = IntArray(2)
        tapRegion.getLocationOnScreen(tapLocation)
        restoredMarker.visibility = if (restored) View.VISIBLE else View.GONE
        val state = Bundle().apply {
            putString("variant", variant)
            putInt("count", count)
            putFloat("lastX", lastX)
            putFloat("lastY", lastY)
            putFloat("lastRawX", lastRawX)
            putFloat("lastRawY", lastRawY)
            putString("lastAction", lastAction)
            putInt("boundsWidthPx", bounds.width())
            putInt("boundsHeightPx", bounds.height())
            putFloat("boundsWidthDp", bounds.width() / density)
            putFloat("boundsHeightDp", bounds.height() / density)
            putFloat("density", density)
            putInt("densityDpi", metrics.densityDpi)
            putInt("configWidthDp", cfg.screenWidthDp)
            putInt("configHeightDp", cfg.screenHeightDp)
            putInt("displayId", displayId())
            putInt("tapWidthPx", tapRegion.width)
            putInt("tapHeightPx", tapRegion.height)
            putInt("tapCenterX", tapLocation[0] + tapRegion.width / 2)
            putInt("tapCenterY", tapLocation[1] + tapRegion.height / 2)
            putBoolean("restored", restored)
            putInt("restoredFromCount", restoredFromCount)
            putBoolean("imeFocus", imeFocus)
            putBoolean("imeVisible", imeVisible)
            putBoolean("imeActive", imeActive)
            putString("audioRoute", audioRoute)
            putInt("pid", Process.myPid())
            putInt("uid", Process.myUid())
            putLong("updatedAtMs", System.currentTimeMillis())
            extras.forEach { (k, v) -> putString("x.$k", v) }
        }
        info.text = buildString {
            append("count=$count lastTouch=(${fmt(lastX)},${fmt(lastY)}) $lastAction\n")
            append("bounds=${bounds.width()}x${bounds.height()}px ")
            append("${fmt(bounds.width() / density)}x${fmt(bounds.height() / density)}dp d=$density\n")
            append("display=${displayId()} pid=${Process.myPid()} restored=$restored ime(focus=$imeFocus vis=$imeVisible)\n")
            append("audio=$audioRoute")
        }
        ProbeStateStore.publish(variant, state)
    }

    private fun fmt(v: Float): String = if (v.isNaN()) "-" else String.format(Locale.ROOT, "%.1f", v)

    companion object {
        private const val KEY_COUNT = "probe.count"
    }
}
