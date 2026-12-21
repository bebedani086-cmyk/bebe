package app.frase.probe

import android.content.Context
import org.json.JSONArray

/** The last subtitle lines, kept on the phone only. */
object Transcript {
    private const val PREFS = "frase"
    private const val KEY = "lines"
    private const val KEEP = 100

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun lines(ctx: Context): List<String> {
        val a = runCatching { JSONArray(prefs(ctx).getString(KEY, "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).map { a.getString(it) }
    }

    @Synchronized
    fun add(ctx: Context, line: String) {
        prefs(ctx).edit().putString(KEY, JSONArray((lines(ctx) + line).takeLast(KEEP)).toString()).apply()
    }

    @Synchronized
    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY).apply()
    }
}
