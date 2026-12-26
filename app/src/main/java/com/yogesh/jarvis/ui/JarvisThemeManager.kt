package com.yogesh.jarvis.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import androidx.compose.ui.graphics.Color
import java.io.File
import java.io.FileOutputStream

data class AnimeTheme(
    val id: String,
    val name: String,
    val subtitle: String,
    val primaryHex: String,
    val accentHex: String,
    val bgTopHex: String,
    val bgMidHex: String,
    val bubbleSymbol: String
) {
    val primaryColor: Color get() = Color(android.graphics.Color.parseColor(primaryHex))
    val accentColor: Color get() = Color(android.graphics.Color.parseColor(accentHex))
    val bgTopColor: Color get() = Color(android.graphics.Color.parseColor(bgTopHex))
    val bgMidColor: Color get() = Color(android.graphics.Color.parseColor(bgMidHex))
}

object JarvisThemeManager {
    private const val PREF_NAME = "jarvis_ultra_prefs"
    private const val KEY_THEME_ID = "anime_theme_id"
    private const val AVATAR_FILE = "jarvis_custom_avatar.png"

    val themes = listOf(
        AnimeTheme(
            id = "gojo",
            name = "Gojo Satoru",
            subtitle = "HOLLOW PURPLE • SIX EYES",
            primaryHex = "#A855F7",
            accentHex = "#38BDF8",
            bgTopHex = "#090214",
            bgMidHex = "#1A0A33",
            bubbleSymbol = "∞"
        ),
        AnimeTheme(
            id = "jinwoo",
            name = "Sung Jin-Woo",
            subtitle = "SHADOW MONARCH • ARISE",
            primaryHex = "#6366F1",
            accentHex = "#60A5FA",
            bgTopHex = "#030512",
            bgMidHex = "#0F1035",
            bubbleSymbol = "⚔"
        ),
        AnimeTheme(
            id = "itachi",
            name = "Itachi Uchiha",
            subtitle = "MANGEKYO SHARINGAN",
            primaryHex = "#EF4444",
            accentHex = "#FCA5A5",
            bgTopHex = "#0F0202",
            bgMidHex = "#290707",
            bubbleSymbol = "◉"
        ),
        AnimeTheme(
            id = "goku",
            name = "Goku UI",
            subtitle = "ULTRA INSTINCT AURA",
            primaryHex = "#E2E8F0",
            accentHex = "#22D3EE",
            bgTopHex = "#030712",
            bgMidHex = "#0D1B2A",
            bubbleSymbol = "⚡"
        ),
        AnimeTheme(
            id = "ironman",
            name = "Iron Man",
            subtitle = "ARC REACTOR MARK VI",
            primaryHex = "#00E5FF",
            accentHex = "#00FFB2",
            bgTopHex = "#020611",
            bgMidHex = "#061529",
            bubbleSymbol = "J"
        )
    )

    fun getSelectedTheme(context: Context): AnimeTheme {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY_THEME_ID, "gojo") ?: "gojo"
        return themes.firstOrNull { it.id == id } ?: themes.first()
    }

    fun saveThemeId(context: Context, id: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_ID, id)
            .apply()
    }

    fun saveCustomAvatar(context: Context, source: Bitmap): Bitmap {
        val circular = makeCircularBitmap(source, 320)
        val file = File(context.filesDir, AVATAR_FILE)
        FileOutputStream(file).use { out ->
            circular.compress(Bitmap.CompressFormat.PNG, 95, out)
        }
        return circular
    }

    fun loadCustomAvatar(context: Context): Bitmap? {
        val file = File(context.filesDir, AVATAR_FILE)
        if (!file.exists()) return null
        return try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            null
        }
    }

    fun clearCustomAvatar(context: Context) {
        val file = File(context.filesDir, AVATAR_FILE)
        if (file.exists()) file.delete()
    }

    private fun makeCircularBitmap(src: Bitmap, sizePx: Int): Bitmap {
        val minDim = minOf(src.width, src.height)
        val xOff = (src.width - minDim) / 2
        val yOff = (src.height - minDim) / 2
        val square = Bitmap.createBitmap(src, xOff, yOff, minDim, minDim)
        val scaled = Bitmap.createScaledBitmap(square, sizePx, sizePx, true)

        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, sizePx, sizePx)
        canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(scaled, rect, rect, paint)
        return output
    }
}
