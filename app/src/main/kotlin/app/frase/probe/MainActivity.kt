package app.frase.probe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Frase — overlay test (milestone 1). Three permissions, then a test session: a floating panel over
 * YouTube / TikTok / Instagram that shows whether it can hear their sound. Results stay on the phone.
 */
class MainActivity : Activity() {

    private lateinit var body: LinearLayout
    private var player: MediaPlayer? = null

    private val captureRequest = 7
    private val permRequest = 8

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(36))
        }
        scroll.addView(body)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, size: Float = 15f, bold: Boolean = false, color: Int = Color.rgb(30, 30, 30), top: Int = 6) =
        TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
        }

    private fun button(label: String, enabled: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        isEnabled = enabled
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
    }

    private val overlayOk get() = Settings.canDrawOverlays(this)
    private val audioOk get() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private val notifOk get() = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("SetTextI18n")
    private fun render() {
        body.removeAllViews()
        val green = Color.rgb(30, 130, 60)
        body.addView(text("Frase — overlay test", 24f, true, top = 0))
        body.addView(text("Checks one thing: can a floating panel hear the videos you watch in other apps? No AI, nothing is sent anywhere.", 14f, color = Color.DKGRAY))
        body.addView(text("This phone: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}", 13f, color = Color.GRAY))

        body.addView(text("SETUP", 13f, true, Color.GRAY, top = 20))
        body.addView(button(if (overlayOk) "✓ 1. Floating panel allowed" else "1. Allow the floating panel", !overlayOk) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        body.addView(text("Opens Android settings: turn on “Allow display over other apps” for Frase test, then come back.", 12f, color = Color.GRAY, top = 0))
        val permsOk = audioOk && notifOk
        body.addView(button(if (permsOk) "✓ 2. Audio permission allowed" else "2. Allow audio permission", !permsOk) {
            val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(list.toTypedArray(), permRequest)
        })
        body.addView(text("Android calls it “record audio” — it’s what lets an app hear other apps’ sound. The microphone isn’t used.", 12f, color = Color.GRAY, top = 0))

        if (ProbeService.running) {
            body.addView(button("■ Stop the test") { startService(Intent(this, ProbeService::class.java).setAction(ProbeService.ACTION_STOP)); body.postDelayed({ render() }, 400) })
        } else {
            body.addView(button("3. Start the test", overlayOk && permsOk) {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                @Suppress("DEPRECATION")
                startActivityForResult(mpm.createScreenCaptureIntent(), captureRequest)
            })
            body.addView(text("Android will ask to start “recording or casting”. If it offers a choice, pick “Entire screen” — the test only listens to sound; nothing is recorded or saved unless you tap Save.", 12f, color = Color.GRAY, top = 0))
        }

        body.addView(text("HOW TO TEST (about 5 minutes)", 13f, true, Color.GRAY, top = 20))
        body.addView(
            text(
                "1. Start the test. A dark panel appears.\n" +
                    "2. Open YouTube, play a Spanish video with sound, then tap “YouTube” on the panel. Watch for about 20 seconds: does it say ✓ Hearing sound and does the bar move?\n" +
                    "3. Tap “Save last 10 s”.\n" +
                    "4. Do the same in TikTok and in Instagram (Reels).\n" +
                    "5. Optional: tap “Subtitles: off” to try the phone’s own Spanish subtitles (Android 13+).\n" +
                    "6. Come back here, play the clips, and send me a screenshot of the results.",
                14f,
            ),
        )

        body.addView(text("RESULTS", 13f, true, Color.GRAY, top = 20))
        val apps = Results.apps(this)
        if (apps.isEmpty()) body.addView(text("No results yet.", 14f, color = Color.GRAY))
        ProbeService.TAGS.forEach { t ->
            val a = apps[t] ?: return@forEach
            val heardPct = if (a.totalMs > 0) (a.heardMs * 100 / a.totalMs) else 0
            val ok = a.heardMs >= 3000
            body.addView(
                text(
                    "${if (ok) "✓" else "✗"} $t — sound heard ${a.heardMs / 1000} of ${a.totalMs / 1000} s ($heardPct%) · loudest ${"%.0f".format(a.peakDb)} dB",
                    15f,
                    true,
                    if (ok) green else Color.rgb(180, 60, 40),
                ),
            )
        }

        val clips = Results.clips(this)
        if (clips.isNotEmpty()) {
            body.addView(text("SAVED CLIPS — play them: is it the video’s sound?", 13f, true, Color.GRAY, top = 16))
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            clips.takeLast(8).reversed().forEach { c ->
                body.addView(button("▶ ${c.tag} · ${fmt.format(Date(c.at))}") { play(c.file) })
            }
        }

        val subs = Results.subs(this)
        if (subs.isNotEmpty()) {
            body.addView(text("SUBTITLES HEARD (experimental)", 13f, true, Color.GRAY, top = 16))
            subs.takeLast(15).forEach { s -> body.addView(text("${s.tag}: ${s.text}", 14f)) }
        }

        body.addView(button("Refresh") { render() }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(20) })
        body.addView(button("Clear results") { Results.reset(this); render() })
    }

    private fun play(file: String) {
        player?.release()
        player = MediaPlayer().apply {
            setDataSource(file)
            setOnCompletionListener { it.release(); if (player === it) player = null }
            prepare()
            start()
        }
    }

    @Deprecated("Activity result API (plain Activity, no AndroidX)")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != captureRequest) return
        if (resultCode != RESULT_OK || data == null) {
            android.widget.Toast.makeText(this, "The test needs that permission to hear other apps.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val i = Intent(this, ProbeService::class.java).putExtra(ProbeService.EXTRA_CODE, resultCode).putExtra(ProbeService.EXTRA_DATA, data)
        startForegroundService(i)
        // Go home so the user can open YouTube; the panel floats on top.
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
