package app.frase.probe

import android.content.Context

/** The user's choices. */
object Prefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** 1 = A1 … 5 = C1, 0 = not chosen yet. */
    fun level(ctx: Context) = prefs(ctx).getInt("level", 0)
    fun setLevel(ctx: Context, level: Int) = prefs(ctx).edit().putInt("level", level).apply()

    fun spot(ctx: Context) = Spot.entries.getOrElse(prefs(ctx).getInt("spot", 0)) { Spot.TALL }
    fun setSpot(ctx: Context, spot: Spot) = prefs(ctx).edit().putInt("spot", spot.ordinal).apply()

    /** Where the user dragged the captions for this kind of video: pixels from the bottom, or null. */
    fun height(ctx: Context, spot: Spot): Int? = prefs(ctx).getInt("y_$spot", -1).takeIf { it >= 0 }
    fun setHeight(ctx: Context, spot: Spot, y: Int) = prefs(ctx).edit().putInt("y_$spot", y).apply()
}

/** TALL: TikTok and Reels. WIDE: a YouTube video at the top of an upright phone. SIDEWAYS: phone turned. */
enum class Spot { TALL, WIDE, SIDEWAYS }
