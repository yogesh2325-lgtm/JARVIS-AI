package com.yogesh.jarvis.ai

object CommandRouter {

    private val commonSearchFillers = setOf(
        "hey", "ok", "hi", "jarvis", "jarvish", "jarvi", "karvi",
        "जार्विस", "जारविश", "कार्वी",
        "youtube", "you", "tube", "यूट्यूब", "युटुब", "यूटुब", "यू", "ट्यूब",
        "chrome", "क्रोम", "google", "गूगल",
        "pe", "par", "mein", "me", "on", "in", "पे", "पर", "में", "का", "की", "के",
        "search", "सर्च", "खोजो", "play", "प्ले", "chala", "chalao", "चला", "चलाओ",
        "lagao", "लगाओ", "dikhao", "दिखाओ", "open", "ओपन", "kholo", "खोलो",
        "karo", "करो", "kar", "कर", "do", "दो", "kardo", "करदो",
        "please", "plz", "mere", "liye", "मेरे", "लिए"
    )

    private fun mentionsSpotify(q: String): Boolean =
        q.contains("spotify") || q.contains("स्पॉटिफाई") || q.contains("स्पोटिफाई") || q.contains("स्पोटीफाई")

    private fun cleanMediaQuery(spokenText: String): String? {
        val extra = setOf(
            "spotify", "स्पॉटिफाई", "स्पोटिफाई", "स्पोटीफाई",
            "song", "songs", "gaana", "gana", "गाना", "सॉन्ग", "music", "म्यूजिक",
            "video", "वीडियो", "baja", "bajao", "बजाओ", "sunao", "सुनाओ",
            "karke", "करके", "kholkar", "खोलकर", "khol", "खोल", "wala", "वाला", "wali", "वाली",
            "ek", "एक", "please", "plz"
        )
        val words = spokenText.trim().split(Regex("\\s+")).filter { w ->
            val clean = w.lowercase().trim(',', '.', '?', '!')
            clean.isNotBlank() && clean !in commonSearchFillers && clean !in extra
        }
        return words.joinToString(" ").trim().ifBlank { null }
    }

    private fun parseAlarmTime(raw: String): String? {
        val norm = raw.lowercase()
            .replace('०', '0').replace('१', '1').replace('२', '2').replace('३', '3').replace('४', '4')
            .replace('५', '5').replace('६', '6').replace('७', '7').replace('८', '8').replace('९', '9')
            .replace("बारह", "12").replace("ग्यारह", "11").replace("दस", "10").replace("नौ", "9")
            .replace("आठ", "8").replace("सात", "7").replace("छह", "6").replace("पांच", "5").replace("पाँच", "5")
            .replace("चार", "4").replace("तीन", "3").replace("दो", "2").replace("एक", "1")
            .replace(Regex("\\bbarah\\b"), "12").replace(Regex("\\bgyarah\\b"), "11")
            .replace(Regex("\\bdas\\b"), "10").replace(Regex("\\bnau\\b"), "9")
            .replace(Regex("\\baath\\b"), "8").replace(Regex("\\bsaat\\b"), "7")
            .replace(Regex("\\bchhe\\b"), "6").replace(Regex("\\bpaanch\\b"), "5")
            .replace(Regex("\\bchar\\b"), "4").replace(Regex("\\bteen\\b"), "3")

        var hr: Int? = null
        var min = 0
        val colonMatch = Regex("(\\d{1,2})[:.](\\d{2})").find(norm)
        val sadheMatch = Regex("(?:sadhe|saade|साढ़े|साढे)\\s*(\\d{1,2})").find(norm)
        val savaMatch = Regex("(?:sava|सवा)\\s*(\\d{1,2})").find(norm)
        val pauneMatch = Regex("(?:paune|पौने)\\s*(\\d{1,2})").find(norm)
        val bajeMinMatch = Regex("(\\d{1,2})\\s*(?:baje|bajkar|बजे|बजकर)\\s*(\\d{1,2})").find(norm)
        val simpleMatch = Regex("(\\d{1,2})\\s*(?:baje|बजे|am|pm|a\\.m|p\\.m|o'clock)").find(norm)
        val anyNum = Regex("\\b(\\d{1,2})\\b").find(norm)

        when {
            colonMatch != null -> { hr = colonMatch.groupValues[1].toIntOrNull(); min = colonMatch.groupValues[2].toIntOrNull() ?: 0 }
            sadheMatch != null -> { hr = sadheMatch.groupValues[1].toIntOrNull(); min = 30 }
            savaMatch != null -> { hr = savaMatch.groupValues[1].toIntOrNull(); min = 15 }
            pauneMatch != null -> {
                val base = pauneMatch.groupValues[1].toIntOrNull()
                if (base != null) { hr = if (base <= 1) 12 else base - 1; min = 45 }
            }
            bajeMinMatch != null -> { hr = bajeMinMatch.groupValues[1].toIntOrNull(); min = bajeMinMatch.groupValues[2].toIntOrNull() ?: 0 }
            simpleMatch != null -> { hr = simpleMatch.groupValues[1].toIntOrNull(); min = 0 }
            anyNum != null -> { hr = anyNum.groupValues[1].toIntOrNull(); min = 0 }
        }
        var h = hr ?: return null
        if (h !in 0..23 || min !in 0..59) return null

        val isPm = Regex("\\bpm\\b|p\\.m").containsMatchIn(norm) ||
            norm.contains("sham") || norm.contains("shaam") || norm.contains("शाम") ||
            norm.contains("raat") || norm.contains("रात") || norm.contains("dopahar") || norm.contains("दोपहर") ||
            norm.contains("evening") || norm.contains("night")
        val isAm = Regex("\\bam\\b|a\\.m").containsMatchIn(norm) ||
            norm.contains("subah") || norm.contains("सुबह") || norm.contains("savere") || norm.contains("सवेरे") ||
            norm.contains("morning")

        if (isPm && h in 1..11) h += 12
        else if (isAm && h == 12) h = 0
        else if (!isPm && !isAm && h in 1..11) {
            val nowH = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            if (nowH in 12..19 && (h + 12) > nowH) h += 12
        }
        return "$h:$min"
    }

    private fun mentionsYouTube(q: String): Boolean =
        q.contains("youtube") || q.contains("you tube") || q.contains("यूट्यूब") || q.contains("युटुब") || q.contains("यूटुब") || q.contains("यू ट्यूब")

    private fun mentionsChromeOrGoogle(q: String): Boolean =
        q.contains("chrome") || q.contains("क्रोम") || q.contains("google") || q.contains("गूगल")

    private fun cleanSearchQuery(spokenText: String): String? {
        val words = spokenText.trim().split(Regex("\\s+")).filter { w ->
            val clean = w.lowercase().trim(',', '.', '?', '!')
            clean.isNotBlank() && clean !in commonSearchFillers
        }
        return words.joinToString(" ").trim().ifBlank { null }
    }

    private fun extractCallTarget(spokenText: String): String? {
        val q = spokenText.lowercase().trim()
        val hasMsgWord = q.contains("msg") || q.contains("message") || q.contains("मैसेज") || q.contains("whatsapp") || q.contains("व्हाट्सएप")
        if (hasMsgWord) return null

        val hasCallIntent = Regex("""(?i)\b(call|dial)\b""").containsMatchIn(q) ||
            q.contains("phone karo") || q.contains("phone kar") || q.contains("phone lagao") ||
            q.contains("फोन करो") || q.contains("फोन लगाओ") || q.contains("फोन कर") ||
            q.contains("कॉल करो") || q.contains("कॉल लगाओ") || q.contains("कॉल कर")
        if (!hasCallIntent) return null

        val cleaned = spokenText
            .replace(Regex("""(?i)\b(hey|ok|hi|jarvis|jarvish|jarvi|karvi|please|plz|ko|par|pe|karo|kar|do|kardo|lagao|laga|phone|call|dial|milao)\b"""), " ")
            .replace(Regex("""(जार्विस|जारविश|को|पर|पे|फोन|कॉल|करो|कर|दो|करदो|लगाओ|लगा|मिलाओ)"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        return if (cleaned.length in 2..36) cleaned else null
    }

    private fun extractWhatsAppFastPath(spokenText: String): BrainResponse? {
        val q = spokenText.lowercase()
        // Never treat call commands as WhatsApp messages
        if (Regex("""(?i)\b(call|dial)\b""").containsMatchIn(q) || q.contains("कॉल") || q.contains("फोन करो") || q.contains("फोन लगाओ")) {
            return null
        }
        val regex = Regex(
            """(?i)^(?:(?:hey|ok|hi)\s+)?(?:jarvis|jarvish|jarvi|जार्विस|जारविश)?\s*(?:(?:whatsapp|whatapp|व्हाट्सएप|व्हाट्सऐप)\s*(?:par|pe|mein|me|पर|पे|में)?\s*)?(.+?)\s+(?:ko|को)\s+(?:(?:whatsapp|whatapp|व्हाट्सएप|व्हाट्सऐप)\s+)?(?:msg|message|मैसेज)\s+(?:karo|kar\s+do|kardo|bhejo|send\s+karo|करो|कर\s+दो|भेजो)\s+(.+)$"""
        )
        val match = regex.find(spokenText.trim()) ?: return null
        val rawContact = match.groupValues[1]
            .replace(Regex("""(?i)\b(hey|ok|hi|jarvis|jarvish|whatsapp|whatapp|par|pe|mein|me)\b"""), "")
            .replace(Regex("""(जार्विस|जारविश|व्हाट्सएप|व्हाट्सऐप|पर|पे|में)"""), "")
            .trim()
        val msg = match.groupValues[2].trim()
        if (rawContact.length in 2..32 && msg.isNotBlank()) {
            if (q.contains("instagram") || q.contains("insta") || q.contains("इंस्टा") || q.contains("telegram") || q.contains("snapchat")) {
                return BrainResponse("AGENT_TASK", message = "Send message '" + msg + "' to " + rawContact + " as requested: " + q)
            }
            return BrainResponse("WHATSAPP_TEXT", target = rawContact, message = msg)
        }
        return null
    }

    private fun isAutoReelCommand(q: String): Boolean {
        val hasVideoOrScrollWord = q.contains("reel") || q.contains("short") || q.contains("scroll") ||
            q.contains("रील") || q.contains("शॉर्ट") || q.contains("स्क्रॉल") || q.contains("वीडियो") || q.contains("video")
        val hasAutoOrFinishIntent = q.contains("auto") || q.contains("ऑटो") || q.contains("apne aap") ||
            q.contains("अपने आप") || q.contains("khud") || q.contains("खुद") || q.contains("puri ho") ||
            q.contains("pura ho") || q.contains("पूरी हो") || q.contains("पूरा हो") || q.contains("khatam") ||
            q.contains("खत्म") || q.contains("finish") || q.contains("complete") ||
            q.contains("scroll chalu") || q.contains("स्क्रॉल चालू") || q.contains("reel chalu") || q.contains("रील चालू")
        return hasVideoOrScrollWord && hasAutoOrFinishIntent
    }

    private fun isMultiStepAgentTask(q: String): Boolean {
        if (isAutoReelCommand(q)) return false
        val hasMultiConnector = q.contains("karke") || q.contains("करके") || q.contains("ke baad") ||
            q.contains("के बाद") || q.contains(" and ") || q.contains(" aur ") || q.contains(" और ") ||
            q.contains(" then ") || q.contains(" phir ") || q.contains(" फिर ")
        val actionSignals = listOf(
            "follow", "फॉलो", "subscribe", "सब्सक्राइब", "like", "लाइक",
            "comment", "कमेंट", "search", "सर्च", "open", "ओपन", "khol", "खोल",
            "share", "शेयर", "first reel", "फर्स्ट रील", "pehli reel", "पहली रील",
            "instagram", "इंस्टाग्राम", "इंस्टा"
        )
        val matchedActions = actionSignals.count { q.contains(it) }
        val isCurrentScreenOnly = q.contains("is video") || q.contains("ye video") || q.contains("this video") || q.contains("is reel") || q.contains("ye reel")
        val hasMultiTarget = !isCurrentScreenOnly && listOf(
            "latest", "लेटेस्ट", "new video", "नई वीडियो", "first video", "pehli video", "पहली वीडियो",
            "channel", "चैनल", "ki video", "ka video", "ke video", "की वीडियो", "का वीडियो",
            "ki reel", "ka reel", "khol kar", "kholkar", "खोलकर", "खोल कर",
            "search kar", "सर्च कर", "ja kar", "jakar", "जाकर", "play store", "flipkart", "amazon", "profile", "story"
        ).any { q.contains(it) }
        val hasAppAndAction = !isCurrentScreenOnly &&
            (q.contains("youtube") || q.contains("यूट्यूब") || q.contains("instagram") || q.contains("इंस्टा") || q.contains("whatsapp") || q.contains("chrome") || q.contains("google")) &&
            (q.contains("comment") || q.contains("कमेंट") || q.contains("like") || q.contains("लाइक") || q.contains("subscribe") || q.contains("सब्सक्राइब") || q.contains("latest") || q.contains("लेटेस्ट") || q.contains("खोलकर") || q.contains("chalao") || q.contains("चलाओ") || q.contains("play") || q.contains("send") || q.contains("bhejo") || q.contains("भेजो"))
        return (hasMultiConnector && matchedActions >= 2) ||
            (matchedActions >= 2) ||
            (hasMultiTarget && (matchedActions >= 1 || q.contains("chalao") || q.contains("चलाओ") || q.contains("play") || q.contains("bhejo") || q.contains("भेजो") || q.contains("send") || q.contains("hello") || q.contains("हेलो"))) ||
            hasAppAndAction ||
            q.contains("follow") || q.contains("फॉलो") || q.contains("subscribe") || q.contains("सब्सक्राइब") ||
            (q.contains("instagram") && (q.contains("search") || q.contains("सर्च") || q.contains("comment") || q.contains("कमेंट")))
    }

    fun tryFastPath(spokenText: String, activeAppPkg: String = ""): BrainResponse? {
        val q = spokenText.lowercase().trim()
        if (q.isBlank()) return null

        // 0. Strict Phone Call Routing (MUST run before WhatsApp & Agent!)
        val callTarget = extractCallTarget(spokenText)
        if (callTarget != null) {
            return BrainResponse("CALL_PHONE", target = callTarget)
        }

        // 1. Permanent Memory
        val memSaveTriggers = listOf("yaad rakhna", "yaad rakho", "remember that", "remember ", "याद रखना", "याद रखो")
        for (t in memSaveTriggers) {
            val idx = q.indexOf(t)
            if (idx != -1) {
                val note = spokenText.substring(idx + t.length).trim()
                if (note.length >= 2) return BrainResponse("MEMORY_SAVE", message = note)
            }
        }
        if (q.contains("memory clear") || q.contains("memory delete") || q.contains("मेमोरी क्लियर") || q.contains("मेमोरी डिलीट")) {
            return BrainResponse("MEMORY_CLEAR")
        }
        if (q.contains("meri memory") || q.contains("kya yaad") || q.contains("मेरी मेमोरी") || q.contains("क्या याद")) {
            return BrainResponse("MEMORY_LIST")
        }

        // 2. Live Screen Reader
        if (q.contains("screen padho") || q.contains("screen read") || q.contains("screen par kya") ||
            q.contains("स्क्रीन पढ़ो") || q.contains("स्क्रीन पर क्या") || q.contains("ise samjhao") || q.contains("इसे समझाओ")
        ) return BrainResponse("READ_SCREEN", message = spokenText)

        // 3. Notification Voice Reply & Last Message
        if (q.contains("last message") || q.contains("message padho") || q.contains("लास्ट मैसेज") || q.contains("मैसेज पढ़ो")) {
            return BrainResponse("NOTIF_READ_LAST")
        }
        val replyRegex = Regex("""(?i)^(?:(?:hey|ok|hi)\s+)?(?:jarvis|jarvish|जार्विस)?\s*(?:reply|jawab|रिप्लाई|जवाब)\s*(?:karo|kar\s+do|kardo|bhejo|do|करो|भेजो|दो)\s+(.+)$""")
        val replyMatch = replyRegex.find(spokenText.trim())
        if (replyMatch != null && replyMatch.groupValues[1].isNotBlank()) {
            return BrainResponse("NOTIF_REPLY", message = replyMatch.groupValues[1].trim())
        }

        // 4. Smart Auto-Reel / Auto-Scroll
        val hasStopWord = q.contains("stop") || q.contains("band") || q.contains("बंद") || q.contains("रोक") || q.contains("rok") || q.contains("ruk")
        if (isAutoReelCommand(q)) {
            if (hasStopWord) return BrainResponse("AUTO_SCROLL_STOP", reply = "Smart Auto-Reel band kar diya hai.")
            val explicitSecs = Regex("\\d+").find(q)?.value
            val secs = explicitSecs ?: when {
                q.contains("fast") || q.contains("jaldi") || q.contains("तेज") -> "7"
                q.contains("slow") || q.contains("dheere") || q.contains("धीरे") -> "22"
                else -> "15"
            }
            val appHint = when {
                (q.contains("instagram") || q.contains("insta") || q.contains("इंस्टा")) &&
                    (q.contains("khol") || q.contains("open") || q.contains("खोल") || q.contains("ओपन")) -> "instagram"
                mentionsYouTube(q) && (q.contains("khol") || q.contains("open") || q.contains("खोल") || q.contains("ओपन")) -> "youtube"
                else -> ""
            }
            val replyText = if (explicitSecs != null) "Auto-Reel ON! Har $secs second mein scroll karunga."
            else "Smart Auto-Reel ON! Reel ya Short puri hote hi apne aap scroll kar dunga."
            return BrainResponse("AUTO_SCROLL_START", target = secs, message = appHint, reply = replyText)
        }
        if (hasStopWord && (q.contains("scroll") || q.contains("स्क्रॉल") || q.contains("reel") || q.contains("रील") || q.contains("short") || q.contains("शॉर्ट"))) {
            return BrainResponse("AUTO_SCROLL_STOP", reply = "Auto scroll band kar diya hai.")
        }

        // 5. WhatsApp Fast-Path
        val waFast = extractWhatsAppFastPath(spokenText)
        if (waFast != null) return waFast

        // 5.5 Direct Alarm Fast-Path ("8 baje ki alarm bharo/lagao/set karo")
        if (q.contains("alarm") || q.contains("alaram") || q.contains("alram") || q.contains("अलार्म") || q.contains("अलाराम")) {
            val parsed = parseAlarmTime(spokenText)
            if (parsed != null) return BrainResponse("SET_ALARM", target = parsed, message = "JARVIS Alarm")
            return BrainResponse("ALARM")
        }

        // 5.6 Direct Spotify Play Fast-Path (No flaky Vision Agent!)
        if (mentionsSpotify(q)) {
            val song = cleanMediaQuery(spokenText)
            return if (song != null) BrainResponse("PLAY_SPOTIFY", target = song)
            else BrainResponse("OPEN_APP", target = "spotify")
        }

        // 5.7 Direct YouTube Play Fast-Path (Bina Vision Agent me fail hue seedha play!)
        val ytComplexAction = q.contains("comment") || q.contains("कमेंट") || q.contains("like") || q.contains("लाइक") ||
            q.contains("subscribe") || q.contains("सब्सक्राइब") || q.contains("channel") || q.contains("चैनल") ||
            q.contains("latest") || q.contains("लेटेस्ट") || q.contains("share") || q.contains("शेयर")
        if (mentionsYouTube(q) && !ytComplexAction) {
            val song = cleanMediaQuery(spokenText)
            if (song != null) return BrainResponse("PLAY_YOUTUBE", target = song)
        }

        // 6. Vision-Powered Multi-Step Autonomous Agent
        if (isMultiStepAgentTask(q)) {
            return BrainResponse("AGENT_TASK", message = spokenText.trim())
        }

        // 7. YouTube Voice Comment
        if (q.contains("comment karo") || q.contains("comment kar") || q.contains("comment likho") ||
            q.contains("कमेंट करो") || q.contains("कमेंट लिखो") || q.contains("comment post")
        ) {
            val commentText = spokenText
                .replace(Regex("(?i)(hey|ok|hi)?\\s*(jarvis|jarvish|जार्विस|जारविश)?\\s*(youtube|यूट्यूब|युटुब)?\\s*(par|pe|पर|पे)?\\s*(comment|कमेंट)\\s*(karo|kar do|kardo|likho|post karo|करो|लिखो|पोस्ट करो)?"), "")
                .trim()
            if (commentText.isNotBlank()) return BrainResponse("YOUTUBE_COMMENT", message = commentText)
        }

        // 8. Explicit YouTube Search
        if (mentionsYouTube(q)) {
            val ytQuery = cleanSearchQuery(spokenText)
            return if (ytQuery != null) BrainResponse("YOUTUBE_SEARCH", target = ytQuery)
            else BrainResponse("OPEN_APP", target = "youtube")
        }

        // 9. Context-Aware Search (YouTube active -> YouTube; else Chrome)
        val isYouTubeActive = activeAppPkg.lowercase().contains("youtube")
        val hasSearchWord = q.contains("search") || q.contains("सर्च") || q.contains("खोजो")
        val hasPlayWord = q.contains("play ") || q.contains("chalao") || q.contains("चलाओ") || q.contains("lagao") || q.contains("लगाओ")
        val mentionsOtherApp = q.contains("whatsapp") || q.contains("व्हाट्सएप") || q.contains("instagram") || q.contains("इंस्टाग्राम")

        if (isYouTubeActive && !mentionsChromeOrGoogle(q) && !mentionsOtherApp && (hasSearchWord || hasPlayWord)) {
            val query = cleanSearchQuery(spokenText)
            if (query != null) return BrainResponse("YOUTUBE_SEARCH", target = query)
        }
        if (hasSearchWord && !mentionsOtherApp) {
            val chromeQuery = cleanSearchQuery(spokenText)
            if (chromeQuery != null) return BrainResponse("SEARCH_CHROME", target = chromeQuery)
        }

        // 10. Smart Routines & Hardware Controls
        if (q.contains("study mode") || q.contains("पढ़ाई मोड") || q.contains("padhai mode")) {
            return BrainResponse("STUDY_MODE", target = Regex("\\d+").find(q)?.value ?: "25")
        }
        if (q.contains("night mode") || q.contains("नाइट मोड") || q.contains("good night jarvis")) {
            return BrainResponse("NIGHT_MODE")
        }

        if (q.contains("next reel") || q.contains("agla reel") || q.contains("अगला रील") ||
            q.contains("अगला वीडियो") || q.contains("next video") || q.contains("next short") ||
            q.contains("अगला शॉर्ट") || q == "scroll" || q == "स्क्रॉल" || q.contains("scroll karo") || q.contains("स्क्रॉल करो")
        ) return BrainResponse("SCROLL_NEXT")

        if (q.contains("previous reel") || q.contains("prev reel") || q.contains("pichhla reel") ||
            q.contains("pichla reel") || q.contains("पिछला रील") || q.contains("पिछला वीडियो") || q.contains("previous video")
        ) return BrainResponse("SCROLL_PREV")

        if (q.contains("flashlight") || q.contains("torch") || q.contains("टॉर्च") || q.contains("फ्लैशलाइट")) {
            val off = q.contains("off") || q.contains("band") || q.contains("ऑफ") || q.contains("बंद")
            return BrainResponse(if (off) "FLASHLIGHT_OFF" else "FLASHLIGHT_ON")
        }
        if (q.contains("battery") || q.contains("बैटरी")) return BrainResponse("BATTERY")
        if (q == "back" || q == "back jao" || q == "बैक" || q == "बैक जाओ" || q == "वापस जाओ") return BrainResponse("NAV_BACK")
        if (q == "home" || q == "home jao" || q == "होम" || q == "होम स्क्रीन") return BrainResponse("NAV_HOME")
        if (q.contains("lock screen") || q.contains("screen lock") || q.contains("स्क्रीन लॉक") || q.contains("फोन लॉक")) return BrainResponse("LOCK_SCREEN")

        return null
    }
}
