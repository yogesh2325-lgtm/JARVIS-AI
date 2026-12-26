package com.yogesh.jarvis.actions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.net.URLEncoder

data class ContactMatch(
    val name: String,
    val phone: String
)

data class PendingWhatsAppAction(
    val contactName: String,
    val phoneNumber: String,
    val message: String
)

class WhatsAppController(private val context: Context) {

    companion object {
        private val honorifics = setOf(
            "ji", "jee", "g", "जी", "bhai", "bhaiya", "भाई", "भैया",
            "sir", "सर", "didi", "दीदी", "sahab", "साहब"
        )

        private val aliasGroups = listOf(
            listOf("papa", "papaji", "dad", "daddy", "father", "pita", "pitaji", "pappa", "paa", "पापा", "पिताजी", "डैड"),
            listOf("mummy", "mummyji", "mom", "maa", "ma", "mother", "mamma", "mumma", "मम्मी", "माँ", "मां"),
            listOf("bhai", "bhaiya", "bro", "brother", "भाई", "भैया"),
            listOf("didi", "di", "sis", "sister", "दीदी", "बहन"),
            listOf("dada", "dadaji", "grandpa", "दादा", "दादाजी"),
            listOf("dadi", "dadiji", "grandma", "दादी", "दादीजी")
        )

        fun normalizeText(raw: String): String {
            return raw.lowercase()
                .replace(Regex("[^\\p{L}\\p{Nd}\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        fun buildSearchVariants(rawName: String): List<String> {
            val norm = normalizeText(rawName)
            if (norm.isBlank()) return emptyList()

            val result = LinkedHashSet<String>()
            result.add(norm)
            result.add(norm.replace(" ", ""))

            val tokens = norm.split(" ").filter { it.isNotBlank() }
            val stripped = tokens.filter { it !in honorifics }.joinToString(" ").trim()
            if (stripped.isNotBlank()) {
                result.add(stripped)
                result.add(stripped.replace(" ", ""))
            }

            val checkSet = result.toList()
            for (group in aliasGroups) {
                if (checkSet.any { candidate -> group.any { it == candidate || candidate.startsWith(it) } }) {
                    result.addAll(group)
                }
            }

            return result.filter { it.length >= 2 }.toList()
        }
    }

    fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun findContacts(rawQuery: String): List<ContactMatch> {
        if (!hasContactsPermission()) return emptyList()
        val variants = buildSearchVariants(rawQuery)
        if (variants.isEmpty()) return emptyList()

        val normQuery = normalizeText(rawQuery)
        val primaryShort = variants.firstOrNull { it != normQuery && !it.contains(" ") } ?: normQuery

        val scored = mutableListOf<Pair<Int, ContactMatch>>()
        val seenPhones = HashSet<String>()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )

        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(nameIdx)?.trim() ?: continue
                    val rawNumber = cursor.getString(numIdx)?.trim() ?: continue
                    val cleanPhone = formatPhoneNumber(rawNumber)
                    if (cleanPhone.length < 10 || !seenPhones.add(cleanPhone)) continue

                    val normContact = normalizeText(displayName)
                    val compactContact = normContact.replace(" ", "")
                    val contactTokens = normContact.split(" ").filter { it.isNotBlank() }

                    val score = when {
                        normContact == normQuery || compactContact == normQuery.replace(" ", "") -> 100
                        normContact == primaryShort || compactContact == primaryShort -> 95
                        contactTokens.any { it == primaryShort } -> 90
                        variants.any { v -> normContact == v || compactContact == v } -> 85
                        variants.any { v -> contactTokens.any { it == v } } -> 75
                        variants.any { v -> v.length >= 3 && (normContact.contains(v) || compactContact.contains(v)) } -> 60
                        else -> 0
                    }

                    if (score > 0) {
                        scored.add(score to ContactMatch(displayName, cleanPhone))
                    }
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }

        val sorted = scored.sortedByDescending { it.first }
        if (sorted.isEmpty()) return emptyList()

        val topScore = sorted.first().first
        return sorted.filter { it.first >= topScore - 10 }.map { it.second }.take(5)
    }

    private fun formatPhoneNumber(raw: String): String {
        val digits = raw.replace(Regex("[^0-9]"), "")
        return when {
            digits.length == 10 -> "91$digits"
            digits.startsWith("0") && digits.length == 11 -> "91${digits.substring(1)}"
            else -> digits
        }
    }

    fun openWhatsAppChat(action: PendingWhatsAppAction): String {
        return try {
            val encodedMsg = URLEncoder.encode(action.message, "UTF-8")
            val url = "https://api.whatsapp.com/send?phone=${action.phoneNumber}&text=$encodedMsg"
            val waIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(waIntent)
            } catch (_: Exception) {
                val waBiz = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    setPackage("com.whatsapp.w4b")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(waBiz)
                } catch (_: Exception) {
                    val generic = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(generic)
                }
            }
            "${action.contactName} ka WhatsApp chat khol diya hai, Send dabao."
        } catch (e: Exception) {
            "WhatsApp open nahi ho paya: ${e.localizedMessage}"
        }
    }

    fun shareMediaToWhatsApp(uri: Uri, mimeType: String): String {
        return try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                context.startActivity(intent)
            } catch (_: Exception) {
                intent.setPackage(null)
                context.startActivity(Intent.createChooser(intent, "WhatsApp par bhejo").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
            "File WhatsApp par attach kar di hai, contact choose karke Send dabao."
        } catch (e: Exception) {
            "Media share nahi ho payi."
        }
    }
}
