package com.yogesh.jarvis.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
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

data class HomeIconOption(
    val aliasName: String,
    val label: String,
    val accentHex: String
)

object JarvisThemeManager {
    private const val PREF_NAME = "jarvis_ultra_prefs"
    private const val KEY_THEME_ID = "anime_theme_id"
    private const val KEY_ICON_ALIAS = "home_icon_alias"
    private const val AVATAR_FILE = "jarvis_custom_avatar.png"

    val homeIcons = listOf(
        HomeIconOption("IconGojo", "Gojo ∞", "#A855F7"),
        HomeIconOption("IconSharingan", "Sharingan", "#EF4444"),
        HomeIconOption("IconJinwoo", "Jin-Woo", "#6366F1"),
        HomeIconOption("IconIronman", "Arc Core", "#00E5FF")
    )

    val themes = listOf(
        AnimeTheme("gojo", "Gojo Satoru", "HOLLOW PURPLE • SIX EYES", "#A855F7", "#38BDF8", "#090214", "#1A0A33", "∞"),
        AnimeTheme("jinwoo", "Sung Jin-Woo", "SHADOW MONARCH • ARISE", "#6366F1", "#60A5FA", "#030512", "#0F1035", "⚔"),
        AnimeTheme("itachi", "Itachi Uchiha", "MANGEKYO SHARINGAN", "#EF4444", "#FCA5A5", "#0F0202", "#290707", "◉"),
        AnimeTheme("goku", "Goku UI", "ULTRA INSTINCT AURA", "#E2E8F0", "#22D3EE", "#030712", "#0D1B2A", "⚡"),
        AnimeTheme("ironman", "Iron Man", "ARC REACTOR MARK VII", "#00E5FF", "#00FFB2", "#020611", "#061529", "J")
    )

    fun getSelectedTheme(context: Context): AnimeTheme {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY_THEME_ID, "gojo") ?: "gojo"
        return themes.firstOrNull { it.id == id } ?: themes.first()
    }

    fun saveThemeId(context: Context, id: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_THEME_ID, id).apply()
    }

    fun getSelectedIconAlias(context: Context): String {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ICON_ALIAS, "IconGojo") ?: "IconGojo"
    }

    fun setHomeScreenIcon(context: Context, chosenAlias: String) {
        val pm = context.packageManager
        val pkg = context.packageName
        homeIcons.forEach { opt ->
            val comp = ComponentName(pkg, "$pkg.${opt.aliasName}")
            val state = if (opt.aliasName == chosenAlias) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            try {
                pm.setComponentEnabledSetting(comp, state, PackageManager.DONT_KILL_APP)
            } catch (_: Exception) {}
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_ICON_ALIAS, chosenAlias).apply()
    }

    fun saveCustomAvatar(context: Context, source: Bitmap): Bitmap {
        val circular = makeCircularBitmap(source, 320)
        val file = File(context.filesDir, AVATAR_FILE)
        FileOutputStream(file).use { out -> circular.compress(Bitmap.CompressFormat.PNG, 95, out) }
        return circular
    }

    fun loadCustomAvatar(context: Context): Bitmap? {
        val file = File(context.filesDir, AVATAR_FILE)
        if (!file.exists()) return null
        return try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Exception) { null }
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
