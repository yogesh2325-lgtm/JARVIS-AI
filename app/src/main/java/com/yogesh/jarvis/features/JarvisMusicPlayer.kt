package com.yogesh.jarvis.features

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

object JarvisMusicPlayer {
    private const val MODEL = "gemini-2.5-flash"
    private const val SPOTIFY_PKG = "com.spotify.music"
    private const val YOUTUBE_PKG = "com.google.android.youtube"

    private data class ResolvedTrack(
        val title: String,
        val artist: String,
        val query: String
    )

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }

    fun tryHandle(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        if (hasAny(q, "pause", "resume", "next song", "agla gaana", "previous song", "pichla gaana", "force stop", "band kar")) {
            return false
        }

        val mentionsSpotify = hasAny(q, "spotify", "spotifi", "spotyfy")
        val mentionsYouTube = hasAny(q, "youtube", "you tube", "yt par", "yt pe", "yt mein", "yt me")
        val hasPlayVerb = hasAny(q, "play", "chalao", "chala do", "chala", "bajao", "baja do", "sunao", "suna do", "lagao", "laga do")
        val hasMusicWord = hasAny(q, "song", "gaana", "gana", "music", "track", "lyrics", "line")

        if (!hasPlayVerb) return false
        if (!mentionsSpotify && !mentionsYouTube && !hasMusicWord) return false

        val cleaned = extractSpokenMusicHint(rawQuery)
        if (cleaned.length < 2) return false

        val targetPlatform = when {
            mentionsSpotify -> "spotify"
            mentionsYouTube -> "youtube"
            hasAny(q, "video") -> "youtube"
            isAppInstalled(context, SPOTIFY_PKG) -> "spotify"
            else -> "youtube"
        }

        Thread {
            try {
                val track = resolveSongViaGemini(context, cleaned)
                if (targetPlatform == "spotify") {
                    playOnSpotify(context, track, onReply)
                } else {
                    playOnYouTube(context, track, onReply)
                }
            } catch (_: Throwable) {
                onReply("Gaana chalane mein thodi dikkat aayi, ek baar dubara bolo.")
            }
        }.start()
        return true
    }

    private fun extractSpokenMusicHint(raw: String): String {
        var s = raw
        val stripPatterns = listOf(
            "(?i)\\b(hey\\s+jarvis|jarvis)\\b",
            "(?i)\\b(spotify|spotifi|spotyfy|youtube|you\\s+tube|yt)\\b",
            "(?i)\\b(play\\s+karo|play\\s+kar\\s+do|play\\s+kar|play|chalao|chala\\s+do|chala\\s+de|chala|bajao|baja\\s+do|sunao|suna\\s+do|lagao|laga\\s+do)\\b",
            "(?i)\\b(open|kholo|khol|search|dhundho|find|and|aur|kar|karo|karke|start|par|pe|mein|me|on|in|wala|wali|wale|vo|wo|woh|ek|please|plz|bhai)\\b",
            "(?i)\\b(gaana|gana|song|music|video)\\b"
        )
        for (p in stripPatterns) {
            s = s.replace(Regex(p), " ")
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun isAppInstalled(context: Context?, pkg: String): Boolean {
        if (context == null) return false
        return try {
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        } catch (_: Throwable) {
            false
        }
    }

    private fun resolveApiKey(context: Context?): String {
        if (context != null) {
            try {
                val resId = context.resources.getIdentifier("jarvis_vision_key", "string", context.packageName)
                if (resId != 0) {
                    val v = context.getString(resId).trim()
                    if (v.isNotEmpty()) return v
                }
            } catch (_: Throwable) {}
            try {
                val sp = context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
                val v = sp.getString("gemini_api_key", "")?.trim() ?: ""
                if (v.isNotEmpty()) return v
            } catch (_: Throwable) {}
        }
        return JarvisShizukuHelper.exec(
            "cat /sdcard/jarvis_key.txt 2>/dev/null || cat /sdcard/Download/jarvis_key.txt 2>/dev/null"
        )?.trim() ?: ""
    }

    private fun resolveSongViaGemini(context: Context?, hint: String): ResolvedTrack {
        val fallback = ResolvedTrack(title = hint, artist = "", query = hint)
        val apiKey = resolveApiKey(context)
        if (apiKey.isEmpty()) return fallback

        val prompt = """
            The user wants to play a song by speaking its name, mispronounced title (Hindi/Hinglish/English STT typo like "udu udi" -> "Udi Udi Jaye"), or a few lyrics lines.
            Identify the exact official song title and primary artist/movie.
            Return ONLY valid JSON with no extra text:
            {"title":"exact song title","artist":"primary singer or movie","query":"best search query"}
            User spoken input: "$hint"
        """.trimIndent()

        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                    })
                })
            })
        }.toString()

        val endpoints = if (apiKey.startsWith("AQ.")) {
            listOf(
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$MODEL:generateContent?key=$apiKey",
                "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$apiKey"
            )
        } else {
            listOf(
                "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$apiKey",
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$MODEL:generateContent?key=$apiKey"
            )
        }

        for (endpoint in endpoints) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 12000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let { BufferedReader(InputStreamReader(it)).readText() } ?: ""
                if (code in 200..299 && body.isNotEmpty()) {
                    val raw = JSONObject(body)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        ?.trim() ?: ""
                    val jsonStr = Regex("\\{[\\s\\S]*?\\}").find(raw)?.value
                    if (jsonStr != null) {
                        val obj = JSONObject(jsonStr)
                        val title = obj.optString("title", "").trim().ifBlank { hint }
                        val artist = obj.optString("artist", "").trim()
                        val query = obj.optString("query", "").trim().ifBlank {
                            if (artist.isNotEmpty()) "$title $artist" else title
                        }
                        return ResolvedTrack(title, artist, query)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }
        return fallback
    }

    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun isMusicPlaying(context: Context?): Boolean {
        if (context == null) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.isMusicActive
        } catch (_: Throwable) {
            false
        }
    }

    private fun playOnSpotify(context: Context?, track: ResolvedTrack, onReply: (String) -> Unit) {
        if (context != null && !isAppInstalled(context, SPOTIFY_PKG)) {
            onReply("Phone mein Spotify install nahi hai, YouTube par chala deta hoon.")
            playOnYouTube(context, track, onReply)
            return
        }

        val label = if (track.artist.isNotEmpty()) "${track.title} by ${track.artist}" else track.title
        onReply("Spotify par $label chala raha hoon.")

        var launched = false
        if (JarvisShizukuHelper.hasPermission()) {
            val cmd = buildString {
                append("am start -a android.media.action.MEDIA_PLAY_FROM_SEARCH ")
                append("-p ").append(SPOTIFY_PKG).append(" ")
                append("--es query ").append(shQuote(track.query)).append(" ")
                append("--es android.intent.extra.title ").append(shQuote(track.title)).append(" ")
                if (track.artist.isNotEmpty()) {
                    append("--es android.intent.extra.artist ").append(shQuote(track.artist)).append(" ")
                }
                append("--es android.intent.extra.focus ").append(shQuote("vnd.android.cursor.item/audio"))
            }
            launched = JarvisShizukuHelper.exec(cmd) != null
        }

        if (!launched && context != null) {
            try {
                val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    `package` = SPOTIFY_PKG
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
                    putExtra(SearchManager.QUERY, track.query)
                    putExtra(MediaStore.EXTRA_MEDIA_TITLE, track.title)
                    if (track.artist.isNotEmpty()) {
                        putExtra(MediaStore.EXTRA_MEDIA_ARTIST, track.artist)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                launched = true
            } catch (_: Throwable) {}
        }

        if (!launched) {
            onReply("Spotify open nahi ho paya.")
            return
        }

        if (JarvisShizukuHelper.hasPermission()) {
            try { Thread.sleep(4200) } catch (_: Throwable) {}
            if (!isMusicPlaying(context)) {
                JarvisShizukuVision.findAndTapTarget(
                    context,
                    "green Play button or the first song result matching ${track.title}"
                )
            }
        }
    }

    private fun fetchFirstYouTubeVideoId(query: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = URL("https://www.youtube.com/results?search_query=$encoded")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                )
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            if (conn.responseCode !in 200..299) return null
            val html = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            Regex("\"videoId\":\"([a-zA-Z0-9_-]{11})\"").find(html)?.groupValues?.getOrNull(1)
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun playOnYouTube(context: Context?, track: ResolvedTrack, onReply: (String) -> Unit) {
        val label = if (track.artist.isNotEmpty()) "${track.title} by ${track.artist}" else track.title
        onReply("YouTube par $label chala raha hoon.")

        val videoId = fetchFirstYouTubeVideoId("${track.query} song")
        val targetUri = if (videoId != null) "https://www.youtube.com/watch?v=$videoId" else null

        var launched = false
        if (targetUri != null) {
            if (JarvisShizukuHelper.hasPermission()) {
                val cmd = "am start -a android.intent.action.VIEW -d ${shQuote(targetUri)} -p $YOUTUBE_PKG"
                launched = JarvisShizukuHelper.exec(cmd) != null
            }
            if (!launched && context != null) {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUri)).apply {
                        `package` = YOUTUBE_PKG
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    launched = true
                } catch (_: Throwable) {
                    try {
                        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUri)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(webIntent)
                        launched = true
                    } catch (_: Throwable) {}
                }
            }
        } else {
            if (JarvisShizukuHelper.hasPermission()) {
                val cmd = "am start -a android.media.action.MEDIA_PLAY_FROM_SEARCH -p $YOUTUBE_PKG --es query ${shQuote(track.query)}"
                launched = JarvisShizukuHelper.exec(cmd) != null
            }
            if (!launched && context != null) {
                try {
                    val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                        `package` = YOUTUBE_PKG
                        putExtra(SearchManager.QUERY, track.query)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    launched = true
                } catch (_: Throwable) {}
            }
            if (launched && JarvisShizukuHelper.hasPermission()) {
                try { Thread.sleep(4200) } catch (_: Throwable) {}
                if (!isMusicPlaying(context)) {
                    JarvisShizukuVision.findAndTapTarget(
                        context,
                        "first video thumbnail matching ${track.title}"
                    )
                }
            }
        }

        if (!launched) {
            onReply("YouTube open nahi ho paya.")
        } else if (JarvisShizukuHelper.hasPermission()) {
            try { Thread.sleep(3800) } catch (_: Throwable) {}
            if (!isMusicPlaying(context)) {
                JarvisShizukuVision.findAndTapTarget(
                    context,
                    "first video thumbnail or play button for ${track.title}"
                )
            }
        }
    }
}
