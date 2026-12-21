package app.frase.probe

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What the test found, kept on the phone only (nothing is sent anywhere):
 * per app tested — how long sound was heard vs how long it was tested, and the loudest level;
 * saved 10-second clips; and the experimental subtitle lines.
 */
object Results {
    private const val PREFS = "frase-probe"
    private const val KEY = "results"

    data class AppStat(val heardMs: Long, val totalMs: Long, val peakDb: Double)
    data class Clip(val file: String, val tag: String, val at: Long)
    data class Sub(val tag: String, val text: String, val at: Long)

    @Synchronized
    private fun load(ctx: Context): JSONObject =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let {
            runCatching { JSONObject(it) }.getOrNull()
        } ?: JSONObject().put("apps", JSONObject()).put("clips", JSONArray()).put("subs", JSONArray())

    @Synchronized
    private fun save(ctx: Context, o: JSONObject) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, o.toString()).apply()
    }

    @Synchronized
    fun addListening(ctx: Context, tag: String, heardMs: Long, totalMs: Long, peakDb: Double) {
        if (totalMs <= 0) return
        val o = load(ctx)
        val apps = o.getJSONObject("apps")
        val cur = apps.optJSONObject(tag) ?: JSONObject().put("heardMs", 0L).put("totalMs", 0L).put("peakDb", -120.0)
        cur.put("heardMs", cur.getLong("heardMs") + heardMs)
        cur.put("totalMs", cur.getLong("totalMs") + totalMs)
        cur.put("peakDb", maxOf(cur.getDouble("peakDb"), peakDb))
        apps.put(tag, cur)
        save(ctx, o)
    }

    @Synchronized
    fun addClip(ctx: Context, file: String, tag: String) {
        val o = load(ctx)
        o.getJSONArray("clips").put(JSONObject().put("file", file).put("tag", tag).put("at", System.currentTimeMillis()))
        save(ctx, o)
    }

    @Synchronized
    fun addSub(ctx: Context, tag: String, text: String) {
        val o = load(ctx)
        val subs = o.getJSONArray("subs")
        subs.put(JSONObject().put("tag", tag).put("text", text).put("at", System.currentTimeMillis()))
        // Keep the last 60 lines.
        while (subs.length() > 60) subs.remove(0)
        save(ctx, o)
    }

    fun apps(ctx: Context): Map<String, AppStat> {
        val apps = load(ctx).getJSONObject("apps")
        return apps.keys().asSequence().associateWith { k ->
            val a = apps.getJSONObject(k)
            AppStat(a.getLong("heardMs"), a.getLong("totalMs"), a.getDouble("peakDb"))
        }
    }

    fun clips(ctx: Context): List<Clip> {
        val a = load(ctx).getJSONArray("clips")
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Clip(it.getString("file"), it.getString("tag"), it.getLong("at")) }.filter { File(it.file).exists() }
    }

    fun subs(ctx: Context): List<Sub> {
        val a = load(ctx).getJSONArray("subs")
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Sub(it.getString("tag"), it.getString("text"), it.getLong("at")) }
    }

    @Synchronized
    fun reset(ctx: Context) {
        clips(ctx).forEach { File(it.file).delete() }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
