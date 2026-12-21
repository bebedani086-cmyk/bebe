package app.frase.probe

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The words and phrases the user saved, newest first. Kept on the phone only. */
object StudyList {
    /** [phrase] is the phrase's number, or null for a word. */
    data class Item(val text: String, val meaning: String, val phrase: String?)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("study", Context.MODE_PRIVATE)

    @Synchronized
    fun all(ctx: Context): List<Item> {
        val a = runCatching { JSONArray(prefs(ctx).getString("items", "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).map { a.getJSONObject(it) }
            .map { Item(it.getString("text"), it.getString("meaning"), it.optString("phrase").ifEmpty { null }) }
    }

    fun has(ctx: Context, text: String) = all(ctx).any { it.text == text }

    /** Adds the item, or removes it if it is already there. */
    @Synchronized
    fun toggle(ctx: Context, item: Item) {
        val items = all(ctx)
        val rest = items.filter { it.text != item.text }
        val now = if (rest.size == items.size) listOf(item) + items else rest
        val a = JSONArray()
        now.forEach { a.put(JSONObject().put("text", it.text).put("meaning", it.meaning).put("phrase", it.phrase ?: "")) }
        prefs(ctx).edit().putString("items", a.toString()).apply()
    }
}
