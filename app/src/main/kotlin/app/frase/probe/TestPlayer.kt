package app.frase.probe
import android.app.Activity
import android.media.*
import android.os.Bundle
class TestPlayer : Activity() {
    override fun onCreate(b: Bundle?) { super.onCreate(b)
        val w = resources.displayMetrics
        val wide = w.widthPixels > w.heightPixels
        setContentView(android.widget.FrameLayout(this).apply { setBackgroundColor(-1); fitsSystemWindows = true
            addView(android.view.View(context).apply { setBackgroundColor(0xFF3A6EA5.toInt()) }, -1, if (wide) -1 else w.widthPixels * 9 / 16) })
        if (playing) return; playing = true
        val f = assets.openFd("test.wav")
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            setDataSource(f.fileDescriptor, f.startOffset, f.length); isLooping = true; prepare(); start() }
        session = android.media.session.MediaSession(this, "t").apply {
            setCallback(object : android.media.session.MediaSession.Callback() {
                override fun onPause() { player?.pause(); android.util.Log.i("Frase", "TEST paused") }
                override fun onPlay() { player?.start(); android.util.Log.i("Frase", "TEST resumed") }
            })
            setPlaybackState(android.media.session.PlaybackState.Builder().setActions(android.media.session.PlaybackState.ACTION_PAUSE or android.media.session.PlaybackState.ACTION_PLAY).setState(android.media.session.PlaybackState.STATE_PLAYING, 0, 1f).build())
            isActive = true }
    }
    companion object { var playing = false; var player: MediaPlayer? = null; var session: android.media.session.MediaSession? = null }
}
