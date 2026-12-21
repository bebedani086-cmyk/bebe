package app.frase.probe

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Two caption lines near the bottom of the video, like ordinary subtitles. Invisible when nobody speaks.
 * Drag to move. Tap a word to see what it means; the gear beside them opens the settings. Main thread only.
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
    private val levelButtons = listOf("A1", "A2", "B1", "B2", "C1").mapIndexed { i, name -> button(name) { setLevel(i + 1) } }

    /** Opened with the gear. */
    private val settings = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = box(Color.argb(235, 16, 18, 24), 18)
        visibility = View.GONE
        addView(
            row(
                button("A−") { resize(-1) }.apply { contentDescription = "Smaller text" },
                button("A+") { resize(1) }.apply { contentDescription = "Bigger text" },
                spotButton,
                button("Stop") { onStop() }.apply { contentDescription = "Stop subtitles" },
            ),
        )
        addView(row(*levelButtons.toTypedArray()), LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
    }

    // Home and the gear sit beside the captions; an equal gap on the left keeps the text centred.
    private val gap = View(ctx).apply { visibility = View.GONE }
    private val gear = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(icon(R.drawable.ic_home, "Open Frase to practice") { goHome() })
        addView(icon(R.drawable.ic_gear, "Subtitle settings") { toggleSettings() })
    }
    private val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        addView(settings, LinearLayout.LayoutParams(WRAP, WRAP).apply { bottomMargin = dp(6) })
        addView(
            LinearLayout(ctx).apply {
                gravity = Gravity.BOTTOM
                addView(gap, LinearLayout.LayoutParams(dp(SIDE), 1))
                addView(caption, LinearLayout.LayoutParams(WRAP, WRAP))
                addView(gear, LinearLayout.LayoutParams(dp(SIDE), WRAP))
            },
            LinearLayout.LayoutParams(WRAP, WRAP),
        )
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

    private var captionWidth = 0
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
    private val hideGear = Runnable {
        settings.visibility = View.GONE
        setVisible(gear, false)
    }

    private var card: WordCard? = null
    private var tapped: IntRange? = null
    private var waiting: (() -> Unit)? = null
    private var pausedVideo = false
    private var playOnReturn = false
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val checkPaused = Runnable { pausedVideo = card != null && !audio.isMusicActive }

    /** True while Frase's own screen is open, so the captions don't sit on its buttons. */
    var covered = SubtitleService.appOpen
        set(value) {
            field = value
            if (value) closeCard()
            setVisible(caption, caption.visibility == View.VISIBLE)
        }

    init {
        makeTouchable()
        applySize()
        place()
        wm.addView(root, params)
    }

    /** Shows the sentence so far. Only its last two lines are visible, and a full line never re-wraps. */
    fun show(text: CharSequence, done: Boolean, clearAfterMs: Long) {
        if (failed) return
        if (card != null) { // hold the caption still while a word is being read about
            waiting = { show(text, done, clearAfterMs) }
            return
        }
        applySize()
        val lines = wrap(text)
        if (lines.isEmpty()) return
        sentence = text
        speaking = true
        put(lastTwo(listOfNotNull(lastLine) + lines), clearAfterMs)
        if (done) lastLine = lines.last()
    }

    private fun wrap(text: CharSequence): List<CharSequence> {
        val room = captionWidth - caption.paddingLeft - caption.paddingRight - dp(2)
        val phrases = Language.loaded?.highlighter?.phrases(text.toString()).orEmpty().map { it.start until it.end }
        return Lines.wrap(text.toString(), phrases) { caption.paint.measureText(it) <= room }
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
        closeCard()
        Prefs.changeTextSize(ctx, steps)
        applySize()
        if (speaking) put(lastTwo(wrap(sentence)), 5000) else hint("Subtítulos", 3000)
        showGear(SETTINGS_MS)
    }

    /** A short message for when there is no speech to show. [ms] 0 keeps it until something replaces it. */
    fun hint(text: String, ms: Long) {
        if (speaking || failed || card != null) return
        applySize()
        put(text, ms)
    }

    fun fail(text: String) {
        failed = true
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        caption.maxLines = 4
        put(text, 0)
        main.removeCallbacks(hideGear)
        settings.visibility = View.VISIBLE
        setVisible(gear, true)
    }

    private fun put(text: CharSequence, ms: Long) {
        caption.text = text
        setVisible(caption, true)
        main.removeCallbacks(hideCaption)
        if (ms > 0) main.postDelayed(hideCaption, ms)
    }

    /**
     * Shows or hides one part, and the whole window when nothing is left: Android leaves the old
     * picture on screen if a window only shrinks to nothing.
     */
    private fun setVisible(v: View, visible: Boolean) {
        v.visibility = if (visible) View.VISIBLE else View.GONE
        gap.visibility = gear.visibility
        // Full width while the gear shows, so it stays put for tapping as the words change.
        caption.minWidth = if (gear.visibility == View.VISIBLE) captionWidth else 0
        val empty = listOf(caption, gear, settings).all { it.visibility == View.GONE }
        root.visibility = if (empty || covered) View.GONE else View.VISIBLE
        // Only as wide as needed, so the video app's own buttons beside the captions keep working.
        val width = captionWidth + if (gear.visibility == View.VISIBLE) 2 * dp(SIDE) else 0
        if (params.width != width) {
            params.width = width
            update()
        }
    }

    /** Shows the gear for a while. */
    fun showGear(ms: Long) {
        setVisible(gear, true)
        main.removeCallbacks(hideGear)
        if (!failed) main.postDelayed(hideGear, ms)
    }

    private fun goHome() {
        playOnReturn = pausedVideo || audio.isMusicActive
        closeCard(resume = false)
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        ctx.startActivity(
            Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_FROM_VIDEO, true),
        )
    }

    /** Starts the video again if it was playing when the user left it for Frase. */
    fun returnToVideo() {
        if (playOnReturn) main.postDelayed({ mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY) }, 700)
        playOnReturn = false
    }

    private fun toggleSettings() {
        val open = settings.visibility == View.GONE
        closeCard()
        if (open) markLevel()
        setVisible(settings, open)
        showGear(if (open) SETTINGS_MS else GEAR_MS)
    }

    private fun setLevel(level: Int) {
        Prefs.setLevel(ctx, level)
        closeCard()
        markLevel()
        if (speaking) {
            sentence = Language.style(sentence.toString(), level)
            lastLine = null
            put(lastTwo(wrap(sentence)), 5000)
        }
        showGear(SETTINGS_MS)
    }

    private fun markLevel() {
        val level = Prefs.level(ctx)
        levelButtons.forEachIndexed { i, b ->
            val chosen = level == i + 1
            b.isSelected = chosen
            b.setTextColor(if (chosen) Color.rgb(16, 18, 24) else Color.WHITE)
            b.background = box(if (chosen) Language.FIXED else BUTTON, 22)
        }
    }

    fun remove() {
        waiting = null
        closeCard()
        main.removeCallbacksAndMessages(null)
        runCatching { wm.removeView(root) }
    }

    /* ── Tapping a word ── */

    private fun explain(x: Float, y: Float) {
        val data = Language.loaded ?: return
        if (!speaking || failed || caption.visibility == View.GONE) return
        val at = IntArray(2).also { caption.getLocationOnScreen(it) }
        val inX = x - at[0]
        val inY = y - at[1]
        if (inX < 0 || inY < 0 || inX > caption.width || inY > caption.height) return
        val text = caption.text.toString()
        val position = caption.getOffsetForPosition(inX, inY).coerceIn(0, max(0, text.length - 1))
        // A tap just beside a word still counts as that word.
        val word = listOf(position, position - 1, position + 1).firstNotNullOfOrNull { data.highlighter.wordAt(text, it) } ?: return
        val phrase = data.highlighter.phrases(text).firstOrNull { word.start >= it.start && word.start < it.end }
        val range = (phrase?.start ?: word.start) until (phrase?.end ?: word.end)
        if (range == tapped) { // a second tap on the same word closes it
            closeCard()
            return
        }
        val first = card == null
        if (!first) card?.let { runCatching { wm.removeViewImmediate(it.view) } }
        settings.visibility = View.GONE
        main.removeCallbacks(hideCaption)
        tapped = range
        val shown = SpannableStringBuilder(caption.text)
        shown.getSpans(0, shown.length, BackgroundColorSpan::class.java).forEach { shown.removeSpan(it) }
        shown.setSpan(BackgroundColorSpan(Color.argb(110, 255, 255, 255)), range.first, range.last + 1, 0)
        caption.text = shown
        val c = WordCard(ctx, data, onClose = { closeCard() }, onChange = { placeCard() })
        card = c
        c.showAt(text, word.start)
        c.view.setOnTouchListener { _, e ->
            // A touch anywhere else closes the card, except on the captions, which handle their own taps.
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && !touchesCaptions(e.rawX, e.rawY)) closeCard()
            false
        }
        if (first) pauseVideo()
        main.post { placeCard() } // after the captions have settled
    }

    private fun touchesCaptions(x: Float, y: Float): Boolean {
        val at = IntArray(2).also { root.getLocationOnScreen(it) }
        return x >= at[0] && x <= at[0] + root.width && y >= at[1] && y <= at[1] + root.height
    }

    /** Puts the card where there is most room: usually under a YouTube video, or above the captions. */
    private fun placeCard() {
        val c = card ?: return
        val s = screen()
        val width = min(s.x - dp(20), dp(440))
        c.view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val bottom = s.y - params.y
        val top = bottom - max(root.height, caption.height)
        val above = top - statusBar() - dp(6)
        val below = s.y - bottom - dp(6) - dp(28)
        val under = below >= min(c.view.measuredHeight, above) && below >= dp(160)
        val height = min(c.view.measuredHeight, if (under) below else above)
        val p = WindowManager.LayoutParams().apply {
            copyFrom(params)
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            this.width = width
            this.height = height
            y = if (under) bottom + dp(6) else top - dp(6) - height
        }
        if (c.view.isAttachedToWindow) wm.updateViewLayout(c.view, p) else if (c.view.parent == null) wm.addView(c.view, p)
    }

    private fun closeCard(resume: Boolean = true) {
        val c = card ?: return
        card = null
        tapped = null
        runCatching { wm.removeViewImmediate(c.view) }
        caption.text = SpannableStringBuilder(caption.text).apply {
            getSpans(0, length, BackgroundColorSpan::class.java).forEach { removeSpan(it) }
        }
        main.postDelayed(hideCaption, 3000)
        waiting?.let {
            waiting = null
            it()
        }
        main.removeCallbacks(checkPaused)
        if (pausedVideo && resume) mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        pausedVideo = false
    }

    /** Asks the video app to pause. Not every app listens, so only press play again later if it really stopped. */
    private fun pauseVideo() {
        if (!audio.isMusicActive) return
        mediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        main.postDelayed(checkPaused, 900)
    }

    private fun mediaKey(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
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
        closeCard()
        val s = screen()
        val spot = spot()
        val normal = when (spot) {
            Spot.SIDEWAYS -> dp(20)
            Spot.TALL -> s.y * 22 / 100 // above the names and buttons in TikTok and Reels
            Spot.WIDE -> s.y - statusBar() - s.x * 9 / 16 + dp(6) // the bottom edge of a 16:9 video at the top
        }
        lastLine = null // the room for a line may have changed
        // An exact width: with "wrap content" Android would squeeze the lines to a dialog's width.
        captionWidth = min(s.x - 2 * dp(SIDE), dp(640))
        if (gear.visibility == View.VISIBLE) caption.minWidth = captionWidth
        params.width = captionWidth + if (gear.visibility == View.VISIBLE) 2 * dp(SIDE) else 0
        params.y = (Prefs.height(ctx, spot) ?: normal).coerceIn(0, max(0, s.y - dp(60)))
        spotButton.visibility = if (spot == Spot.SIDEWAYS) View.GONE else View.VISIBLE
        spotButton.text = if (spot == Spot.WIDE) "↓ Lower" else "↑ Higher"
        update()
    }

    private fun switchSpot() {
        Prefs.setSpot(ctx, if (Prefs.spot(ctx) == Spot.WIDE) Spot.TALL else Spot.WIDE)
        place()
        showGear(SETTINGS_MS)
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
                    if (!dragging && abs(moved) > slop) {
                        dragging = true
                        closeCard()
                    }
                    if (dragging) {
                        params.y = (startY - moved.toInt()).coerceIn(0, max(0, screen().y - dp(60)))
                        update()
                    }
                }
                MotionEvent.ACTION_UP -> if (dragging) {
                    Prefs.setHeight(ctx, spot(), params.y)
                } else {
                    explain(e.rawX, e.rawY)
                    if (settings.visibility == View.GONE) showGear(GEAR_MS)
                }
            }
            true
        }
        // A mouse or stylus can point without touching.
        root.setOnHoverListener { _, _ ->
            if (settings.visibility == View.GONE) showGear(GEAR_MS)
            false
        }
    }

    /* ── Looks ── */

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun box(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }

    private fun icon(image: Int, name: String, onClick: () -> Unit) = ImageView(ctx).apply {
        setImageResource(image)
        contentDescription = name
        setPadding(dp(8), dp(8), dp(8), dp(8))
        background = InsetDrawable(box(Color.argb(200, 0, 0, 0), 16), dp(3))
        layoutParams = LinearLayout.LayoutParams(dp(SIDE), dp(SIDE))
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER
        views.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(WRAP, WRAP).apply { if (i > 0) marginStart = dp(6) }) }
    }

    private fun button(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f) // not sp: the row must fit on small phones
        gravity = Gravity.CENTER
        minHeight = dp(44)
        minWidth = dp(48)
        setPadding(dp(13), 0, dp(13), 0)
        background = box(BUTTON, 22)
        setOnClickListener { onClick() }
    }

    private companion object {
        const val WRAP = WindowManager.LayoutParams.WRAP_CONTENT
        const val SIDE = 38 // dp beside the captions, for the gear
        const val GEAR_MS = 4000L
        const val SETTINGS_MS = 8000L
        val BUTTON = Color.rgb(52, 56, 70)
    }
}
