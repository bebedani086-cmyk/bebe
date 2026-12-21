package app.frase.probe

import android.content.Context

/** The user's choices. */
object Prefs {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** 1 = A1 … 5 = C1, 0 = not chosen yet. */
    fun level(ctx: Context) = prefs(ctx).getInt("level", 0)
    fun setLevel(ctx: Context, level: Int) = prefs(ctx).edit().putInt("level", level).apply()

    // WIDE first: that height is on the picture both in YouTube and in full-screen videos.
    fun spot(ctx: Context) = Spot.entries.getOrElse(prefs(ctx).getInt("spot", -1)) { Spot.WIDE }
    fun setSpot(ctx: Context, spot: Spot) = prefs(ctx).edit().putInt("spot", spot.ordinal).apply()

    /** Caption text size in sp. */
    fun textSize(ctx: Context) = prefs(ctx).getInt("size", 20)

    /** Makes the captions one step bigger (+1) or smaller (-1). */
    fun changeTextSize(ctx: Context, steps: Int) =
        prefs(ctx).edit().putInt("size", (textSize(ctx) + steps * 3).coerceIn(14, 38)).apply()

    /** Where the user dragged the captions for this kind of video: pixels from the bottom, or null. */
    fun height(ctx: Context, spot: Spot): Int? = prefs(ctx).getInt("y_$spot", -1).takeIf { it >= 0 }
    fun setHeight(ctx: Context, spot: Spot, y: Int) = prefs(ctx).edit().putInt("y_$spot", y).apply()
}

/** TALL: TikTok and Reels. WIDE: a YouTube video at the top of an upright phone. SIDEWAYS: phone turned. */
enum class Spot { TALL, WIDE, SIDEWAYS }
