package app.frase.probe

import android.annotation.SuppressLint
import android.app.Service
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Two caption lines near the bottom of the video, like ordinary subtitles. Invisible when nobody speaks.
 * Drag to move. Tap for the buttons. Main thread only.
 */
class Captions(private val ctx: Service, private val onStop: () -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    private val caption = TextView(ctx).apply {
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        maxLines = 2
        setPadding(dp(10), dp(4), dp(10), dp(6))
        background = box(Color.argb(200, 0, 0, 0), 6)
        visibility = View.GONE
    }
    private val spotButton = button("") { switchSpot() }
    private val controls = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, dp(6))
        visibility = View.GONE
        addView(spotButton)
        listOf(
            button("A−") { resize(-1) }.apply { contentDescription = "Smaller text" },
            button("A+") { resize(1) }.apply { contentDescription = "Bigger text" },
            button("✕") { onStop() }.apply { contentDescription = "Stop subtitles" },
        ).forEach { addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(8) }) }
    }
    private val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(controls, LinearLayout.LayoutParams(WRAP, WRAP))
        addView(caption, LinearLayout.LayoutParams(WRAP, WRAP))
    }
    private val params = WindowManager.LayoutParams(
        WRAP,
        WRAP,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0 // measure from the real edge of the screen
    }

    private var size = 0
    private var sentence: CharSequence = ""
    private var lastLine: CharSequence? = null
    private var speaking = false
    private var failed = false
    private val hideCaption = Runnable {
        speaking = false
        lastLine = null
        setVisible(caption, false)
    }
    private val hideControls = Runnable { setVisible(controls, false) }

    init {
        makeTouchable()
        applySize()
        place()
        wm.addView(root, params)
    }

    /** Shows the sentence so far. Only its last two lines are visible, and a full line never re-wraps. */
    fun show(text: CharSequence, done: Boolean, clearAfterMs: Long) {
        if (failed) return
        applySize()
        val lines = wrap(text)
        if (lines.isEmpty()) return
        sentence = text
        speaking = true
        put(lastTwo(listOfNotNull(lastLine) + lines), clearAfterMs)
        if (done) lastLine = lines.last()
    }

    private fun wrap(text: CharSequence): List<CharSequence> {
        val room = params.width - caption.paddingLeft - caption.paddingRight - dp(2)
        return Lines.wrap(text.toString()) { caption.paint.measureText(it) <= room }
            .map { text.subSequence(it.first, it.last + 1) }
    }

    private fun lastTwo(lines: List<CharSequence>) = SpannableStringBuilder().apply {
        lines.takeLast(2).forEach {
            if (isNotEmpty()) append("\n")
            append(it)
        }
    }

    /** Picks up the chosen size, which can also change on the main screen. */
    private fun applySize() {
        val wanted = Prefs.textSize(ctx)
        if (wanted == size) return
        size = wanted
        lastLine = null // it was cut to fit the old size
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, size.toFloat())
    }

    private fun resize(steps: Int) {
        Prefs.changeTextSize(ctx, steps)
        applySize()
        if (speaking) put(lastTwo(wrap(sentence)), 5000) else hint("Subtítulos", 3000)
        showControls(5000)
    }

    /** A short message for when there is no speech to show. [ms] 0 keeps it until something replaces it. */
    fun hint(text: String, ms: Long) {
        if (speaking || failed) return
        applySize()
        put(text, ms)
    }

    fun fail(text: String) {
        failed = true
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        caption.maxLines = 4
        put(text, 0)
        main.removeCallbacks(hideControls)
        setVisible(controls, true)
    }

    private fun put(text: CharSequence, ms: Long) {
        caption.text = text
        setVisible(caption, true)
        main.removeCallbacks(hideCaption)
        if (ms > 0) main.postDelayed(hideCaption, ms)
    }

    /** Hides the whole window when it is empty: Android leaves the old picture on screen if it only shrinks to nothing. */
    private fun setVisible(v: View, visible: Boolean) {
        v.visibility = if (visible) View.VISIBLE else View.GONE
        val empty = caption.visibility == View.GONE && controls.visibility == View.GONE
        root.visibility = if (empty || covered) View.GONE else View.VISIBLE
    }

    /** True while Frase's own screen is open, so the captions don't sit on its buttons. */
    var covered = SubtitleService.appOpen
        set(value) {
            field = value
            setVisible(caption, caption.visibility == View.VISIBLE)
        }

    fun showControls(ms: Long) {
        setVisible(controls, true)
        main.removeCallbacks(hideControls)
        if (!failed) main.postDelayed(hideControls, ms)
    }

    fun remove() {
        main.removeCallbacksAndMessages(null)
        runCatching { wm.removeView(root) }
    }

    /* ── Position ── */

    private fun screen() = Point().also {
        @Suppress("DEPRECATION")
        display.getRealSize(it)
    }

    private fun spot(): Spot {
        val s = screen()
        return if (s.x > s.y) Spot.SIDEWAYS else Prefs.spot(ctx)
    }

    /** Puts the captions where they belong for this kind of video. Call after the phone is turned. */
    fun place() {
        val s = screen()
        val spot = spot()
        val normal = when (spot) {
            Spot.SIDEWAYS -> dp(20)
            Spot.TALL -> s.y * 22 / 100 // above the names and buttons in TikTok and Reels
            Spot.WIDE -> s.y - statusBar() - s.x * 9 / 16 + dp(6) // the bottom edge of a 16:9 video at the top
        }
        lastLine = null // the room for a line may have changed
        // An exact width: with "wrap content" Android would squeeze the lines to a dialog's width.
        params.width = min(s.x * 92 / 100, dp(640))
        params.y = (Prefs.height(ctx, spot) ?: normal).coerceIn(0, max(0, s.y - dp(60)))
        spotButton.visibility = if (spot == Spot.SIDEWAYS) View.GONE else View.VISIBLE
        spotButton.text = if (spot == Spot.WIDE) "↓ Lower" else "↑ Higher"
        update()
    }

    private fun switchSpot() {
        Prefs.setSpot(ctx, if (Prefs.spot(ctx) == Spot.WIDE) Spot.TALL else Spot.WIDE)
        place()
        showControls(5000)
    }

    private fun update() {
        if (root.isAttachedToWindow) wm.updateViewLayout(root, params)
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun statusBar(): Int {
        val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else dp(24)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeTouchable() {
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var startY = 0
        var touchY = 0f
        var dragging = false
        root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = params.y
                    touchY = e.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = e.rawY - touchY
                    if (abs(moved) > slop) dragging = true
                    if (dragging) {
                        params.y = (startY - moved.toInt()).coerceIn(0, max(0, screen().y - dp(60)))
                        update()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) Prefs.setHeight(ctx, spot(), params.y) else showControls(5000)
            }
            true
        }
    }

    /* ── Looks ── */

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun box(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }

    private fun button(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f) // not sp: the row must fit on small phones
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(16), 0, dp(16), 0)
        background = box(Color.argb(225, 45, 49, 62), 22)
        setOnClickListener { onClick() }
    }

    private companion object {
        const val WRAP = WindowManager.LayoutParams.WRAP_CONTENT
    }
}
