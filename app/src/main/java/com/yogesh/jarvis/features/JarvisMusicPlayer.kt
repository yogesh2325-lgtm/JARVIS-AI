package com.yogesh.jarvis.features

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

object JarvisMusicPlayer {
    private const val MODEL = "gemini-2.5-flash"
    private const val SPOTIFY_PKG = "com.spotify.music"
    private const val YOUTUBE_PKG = "com.google.android.youtube"

    private data class ResolvedTrack(
        val title: String,
        val artist: String,
        val query: String,
        val isLyricsLookup: Boolean
    )

    private data class SpotifySongRow(
        val node: AccessibilityNodeInfo,
        val rect: Rect,
        val combinedText: String
    )

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }

    fun tryHandle(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        if (hasAny(q, "pause", "resume", "next song", "agla gaana", "previous song", "pichla gaana", "force stop", "band kar")) {
            return false
        }

        val mentionsSpotify = hasAny(q, "spotify", "spotifi", "spotyfy", "स्पॉटिफाई", "स्पोटिफाई", "स्पॉटिफ़ाई")
        val mentionsYouTube = hasAny(q, "youtube", "you tube", "yt par", "yt pe", "yt mein", "yt me", "यूट्यूब")
        val hasPlayVerb = hasAny(
            q, "play", "chalao", "chala do", "chala", "bajao", "baja do", "sunao", "suna do", "lagao", "laga do",
            "प्ले", "चलाओ", "चला दो", "बजाओ", "बजा दो", "सुनाओ", "लगाओ"
        )
        val hasMusicWord = hasAny(
            q, "song", "gaana", "gana", "music", "track", "lyrics", "line",
            "गाना", "सॉन्ग", "म्यूजिक", "लिरिक्स"
        )

        if (!hasPlayVerb) return false
        if (!mentionsSpotify && !mentionsYouTube && !hasMusicWord) return false

        val cleaned = extractSpokenMusicHint(rawQuery)
        if (cleaned.length < 2) return false

        val isLyricsHint = hasAny(q, "lyrics", "लिरिक्स", "line", "jisme", "bol aate", "wo gaana", "woh gaana", "vo gaana") ||
            cleaned.split(" ").size >= 4

        val targetPlatform = when {
            mentionsSpotify -> "spotify"
            mentionsYouTube -> "youtube"
            hasAny(q, "video", "वीडियो") -> "youtube"
            isAppInstalled(context, SPOTIFY_PKG) -> "spotify"
            else -> "youtube"
        }

        Thread {
            try {
                val track = resolveSongViaGemini(context, cleaned, isLyricsHint)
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
            "(?i)\\b(open|kholo|khol|search|dhundho|find|and|kar|karo|karke|start|par|pe|mein|me|on|in|wala|wali|wale|vo|wo|woh|ek|please|plz|bhai|name|naam)\\b",
            "(?i)\\b(gaana|gana|song|music|video|track)\\b",
            "(हे\\s+जार्विस|जार्विस|स्पॉटिफाई|स्पोटिफाई|स्पॉटिफ़ाई|यूट्यूब|प्ले\\s+करो|प्ले|चलाओ|चला\\s+दो|बजाओ|बजा\\s+दो|सुनाओ|लगाओ|गाना|सॉन्ग|म्यूजिक|वीडियो)"
        )
        for (p in stripPatterns) {
            s = s.replace(Regex(p), " ")
        }
        s = s.replace(Regex("\\s+"), " ").trim()
        s = s.replace(Regex("^(?i)(और|पर|में|मे|aur|par|pe)\\s+"), "").trim()
        return s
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
                val sp = context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
                val v = sp.getString("gemini_api_key", "")?.trim() ?: ""
                if (v.isNotEmpty()) return v
            } catch (_: Throwable) {}
            try {
                val resId = context.resources.getIdentifier("jarvis_vision_key", "string", context.packageName)
                if (resId != 0) {
                    val v = context.getString(resId).trim()
                    if (v.isNotEmpty()) return v
                }
            } catch (_: Throwable) {}
        }
        return JarvisShizukuHelper.exec(
            "cat /sdcard/jarvis_key.txt 2>/dev/null || cat /sdcard/Download/jarvis_key.txt 2>/dev/null"
        )?.trim() ?: ""
    }

    private fun resolveSongViaGemini(context: Context?, hint: String, isLyrics: Boolean): ResolvedTrack {
        val fallback = ResolvedTrack(title = hint, artist = "", query = hint, isLyricsLookup = isLyrics)
        val apiKey = resolveApiKey(context)
        if (apiKey.isEmpty()) return fallback

        val modeRule = if (isLyrics) {
            "The user spoke song lyrics (often in Hindi Devanagari or Hinglish with speech-to-text typos, including viral/indie Indian songs like 'Billori chunariya udi udi jaye re' -> 'Udi Udi' by 'Aneesh, Sarkar'). Identify the EXACT official song title and primary artist in Roman English letters."
        } else {
            "The user spoke the EXACT SONG NAME (possibly with small Hindi/English speech-to-text typos). NEVER substitute a different or similar song! Preserve the exact song they asked for in clean Roman English letters and add its primary artist/movie."
        }

        val prompt = """
            $modeRule
            Return ONLY valid JSON with no extra text:
            {"title":"exact official song title in Roman English","artist":"primary singer or movie","query":"short clean search query"}
            User input: "$hint"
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
                        val query = if (artist.isNotEmpty()) "$title $artist" else title
                        return ResolvedTrack(title, artist, query, isLyrics)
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

    private fun collectNodeText(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var count = 0
        while (queue.isNotEmpty() && count < 24) {
            val (n, depth) = queue.removeFirst()
            count++
            val t = n.text?.toString()?.trim()
            if (!t.isNullOrEmpty()) sb.append(t).append(" | ")
            val d = n.contentDescription?.toString()?.trim()
            if (!d.isNullOrEmpty() && d != t) sb.append(d).append(" | ")
            if (depth < 4) {
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { queue.add(it to (depth + 1)) }
                }
            }
        }
        return sb.toString()
    }

    private fun tryTapBestSpotifySongRow(track: ResolvedTrack): Boolean {
        val root = try { JarvisHandsService.instance?.rootInActiveWindow } catch (_: Throwable) { null } ?: return false
        val dm = Resources.getSystem().displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(720)
        val screenH = dm.heightPixels.coerceAtLeast(1280)
        val minY = (screenH * 0.14f).toInt()
        val maxY = (screenH * 0.77f).toInt()

        val rawCandidates = mutableListOf<SpotifySongRow>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 280) {
            val n = queue.removeFirst()
            visited++
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }

            if (!n.isVisibleToUser || n.isEditable) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < minY || r.bottom > maxY) continue
            if (r.width() < (screenW * 0.52f).toInt()) continue
            if (r.height() !in 65..430) continue
            if (!n.isClickable && n.childCount == 0) continue

            val text = collectNodeText(n).lowercase(Locale.ROOT)
            if (text.length < 4) continue

            val isSongRow = text.contains("song •") || text.contains("song ·") ||
                text.contains("song,") || Regex("\\bsong\\b").containsMatchIn(text)
            val isNonSong = text.contains("playlist") || text.contains("episode") ||
                text.contains("podcast") || text.contains("audiobook") || text.contains("profile")
            if (!isSongRow || isNonSong) continue

            val existingIdx = rawCandidates.indexOfFirst { abs(it.rect.centerY() - r.centerY()) < 55 }
            if (existingIdx >= 0) {
                val prev = rawCandidates[existingIdx]
                if (r.height() < prev.rect.height() || (n.isClickable && !prev.node.isClickable)) {
                    rawCandidates[existingIdx] = SpotifySongRow(n, r, text)
                }
            } else {
                rawCandidates.add(SpotifySongRow(n, r, text))
            }
        }

        if (rawCandidates.isEmpty()) return false

        val sorted = rawCandidates.sortedBy { it.rect.top }
        val titleTokens = track.title.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\u0900-\\u097F\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
        val artistTokens = track.artist.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 }

        var bestRow = sorted.first()
        var bestScore = Int.MIN_VALUE

        for ((idx, row) in sorted.withIndex()) {
            var score = 140 - (idx * 35)
            if (row.combinedText.contains("lyrics:")) score -= 50
            for (tok in titleTokens) {
                if (row.combinedText.contains(tok)) score += 28
            }
            if (track.title.length >= 3 && row.combinedText.contains(track.title.lowercase(Locale.ROOT))) {
                score += 45
            }
            for (at in artistTokens) {
                if (row.combinedText.contains(at)) score += 16
            }
            if (score > bestScore) {
                bestScore = score
                bestRow = row
            }
        }

        if (JarvisShizukuHelper.hasPermission()) {
            val tapX = bestRow.rect.left + (bestRow.rect.width() / 3)
            val tapY = bestRow.rect.centerY()
            JarvisShizukuHelper.tap(tapX, tapY)
            return true
        }
        return bestRow.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun tryTapExactSongViaAccessibility(title: String): Boolean {
        val root = try { JarvisHandsService.instance?.rootInActiveWindow } catch (_: Throwable) { null } ?: return false
        val tokens = title.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 2 }
        if (tokens.isEmpty()) return false

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 220) {
            val n = queue.removeFirst()
            visited++
            val t = n.text?.toString()?.lowercase(Locale.ROOT) ?: ""
            val d = n.contentDescription?.toString()?.lowercase(Locale.ROOT) ?: ""
            val combined = "$t $d"
            if (n.isVisibleToUser && !n.isEditable && tokens.all { combined.contains(it) }) {
                var cur: AccessibilityNodeInfo? = n
                var hops = 0
                while (cur != null && hops < 5) {
                    if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                    cur = cur.parent
                    hops++
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun playOnSpotify(context: Context?, track: ResolvedTrack, onReply: (String) -> Unit) {
        if (context != null && !isAppInstalled(context, SPOTIFY_PKG)) {
            onReply("Phone mein Spotify install nahi hai, YouTube par chala deta hoon.")
            playOnYouTube(context, track, onReply)
            return
        }

        val label = if (track.artist.isNotEmpty()) "${track.title} by ${track.artist}" else track.title
        onReply("Spotify par $label chala raha hoon.")

        val encoded = URLEncoder.encode(track.query, "UTF-8").replace("+", "%20")
        val searchUri = "spotify:search:$encoded"

        var launched = false
        if (JarvisShizukuHelper.hasPermission()) {
            val cmd = "am start -a android.intent.action.VIEW -d ${shQuote(searchUri)} -p $SPOTIFY_PKG"
            launched = JarvisShizukuHelper.exec(cmd) != null
        }

        if (!launched && context != null) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(searchUri)).apply {
                    `package` = SPOTIFY_PKG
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

        try { Thread.sleep(1800) } catch (_: Throwable) {}
        var tapped = false
        for (attempt in 0 until 11) {
            if (tryTapBestSpotifySongRow(track)) {
                tapped = true
                break
            }
            try { Thread.sleep(500) } catch (_: Throwable) {}
        }

        if (!tapped && JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuVision.findAndTapTarget(
                context,
                "the very FIRST Song row near the top of the Spotify results list labeled 'Song' (matching '${track.title}' if visible, NEVER tap Playlists, Episodes, or the bottom mini-player)"
            )
        }
    }

    private fun fetchBestYouTubeVideoId(track: ResolvedTrack): String? {
        var conn: HttpURLConnection? = null
        return try {
            val searchStr = "${track.title} ${track.artist} official song".trim()
            val encoded = URLEncoder.encode(searchStr, "UTF-8")
            val url = URL("https://www.youtube.com/results?search_query=$encoded")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
                )
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }
            if (conn.responseCode !in 200..299) return null
            val html = BufferedReader(InputStreamReader(conn.inputStream)).readText()

            val titleTokens = track.title.lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 2 }
            val artistTokens = track.artist.lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 3 }
            val wantRemix = track.title.lowercase(Locale.ROOT).contains("remix") ||
                track.title.lowercase(Locale.ROOT).contains("slowed")

            val vrRx = Regex("\"videoRenderer\":\\{\"videoId\":\"([a-zA-Z0-9_-]{11})\".{0,1800}?\"title\":\\{\"runs\":\\[\\{\"text\":\"([^\"]{2,160})\"")
            var bestId: String? = null
            var bestScore = Int.MIN_VALUE

            for (m in vrRx.findAll(html).take(14)) {
                val id = m.groupValues[1]
                val vTitle = m.groupValues[2].lowercase(Locale.ROOT)
                var score = 0

                for (tok in titleTokens) {
                    if (vTitle.contains(tok)) score += 25 else score -= 12
                }
                if (vTitle.contains(track.title.lowercase(Locale.ROOT))) score += 35
                for (at in artistTokens) {
                    if (vTitle.contains(at)) score += 10
                }
                if (vTitle.contains("official") || vTitle.contains("full video") || vTitle.contains("full song") || vTitle.contains("audio") || vTitle.contains("lyrical")) {
                    score += 18
                }
                if (vTitle.contains("#shorts") || vTitle.contains("status") || vTitle.contains("ringtone") || vTitle.contains("reaction") || vTitle.contains("karaoke") || vTitle.contains("8d")) {
                    score -= 45
                }
                if (!wantRemix && (vTitle.contains("slowed") || vTitle.contains("reverb") || vTitle.contains("lofi") || vTitle.contains("remix") || vTitle.contains("cover"))) {
                    score -= 22
                }

                if (score > bestScore) {
                    bestScore = score
                    bestId = id
                }
            }

            bestId ?: Regex("\"videoRenderer\":\\{\"videoId\":\"([a-zA-Z0-9_-]{11})\"").find(html)?.groupValues?.getOrNull(1)
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun playOnYouTube(context: Context?, track: ResolvedTrack, onReply: (String) -> Unit) {
        val label = if (track.artist.isNotEmpty()) "${track.title} by ${track.artist}" else track.title
        onReply("YouTube par exact $label chala raha hoon.")

        val videoId = fetchBestYouTubeVideoId(track)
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
        }

        if (!launched) {
            onReply("YouTube open nahi ho paya.")
        } else if (JarvisShizukuHelper.hasPermission()) {
            try { Thread.sleep(3800) } catch (_: Throwable) {}
            if (!isMusicPlaying(context)) {
                val tapped = tryTapExactSongViaAccessibility(track.title)
                if (!tapped) {
                    JarvisShizukuVision.findAndTapTarget(
                        context,
                        "play button or video thumbnail titled ${track.title}"
                    )
                }
            }
        }
    }
}
