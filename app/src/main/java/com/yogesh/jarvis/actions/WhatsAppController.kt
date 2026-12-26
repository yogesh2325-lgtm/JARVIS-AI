package com.yogesh.jarvis.actions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import java.net.URLEncoder

data class ContactMatch(val name: String, val phone: String)

data class PendingWhatsAppAction(
    val contactName: String,
    val phoneNumber: String,
    val message: String
)

class WhatsAppController(private val context: Context) {

    fun findContacts(queryName: String): List<ContactMatch> {
        val hindiToEng = mapOf(
            "पापा" to "papa", "मम्मी" to "mummy", "माँ" to "maa",
            "भैया" to "bhaiya", "भाई" to "bhai", "दीदी" to "didi"
        )
        var cleanQuery = queryName.lowercase().trim()
        hindiToEng.forEach { (hi, en) ->
            if (cleanQuery.contains(hi)) cleanQuery = en
        }
        if (cleanQuery.isBlank()) return emptyList()

        val results = mutableListOf<ContactMatch>()
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            null
        )

        cursor?.use {
            val nameIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (it.moveToNext()) {
                val name = it.getString(nameIdx) ?: continue
                val num = it.getString(numIdx) ?: continue
                if (name.lowercase().contains(cleanQuery)) {
                    val normalizedPhone = normalizeIndianPhone(num)
                    if (results.none { r -> r.phone == normalizedPhone }) {
                        results.add(ContactMatch(name, normalizedPhone))
                    }
                }
            }
        }
        return results
    }

    private fun normalizeIndianPhone(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            digits.length == 10 -> "91$digits"
            digits.startsWith("0") && digits.length == 11 -> "91${digits.drop(1)}"
            else -> digits
        }
    }

    fun openWhatsAppChat(action: PendingWhatsAppAction): String {
        return try {
            val encodedMsg = URLEncoder.encode(action.message, "UTF-8")
            val url = "[https://api.whatsapp.com/send?phone=$](https://api.whatsapp.com/send?phone=$){action.phoneNumber}&text=$encodedMsg"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "${action.contactName} ki WhatsApp chat khol di hai. Send dabao."
        } catch (e: Exception) {
            "WhatsApp open nahi ho paya."
        }
    }

    fun shareMediaToWhatsApp(uri: Uri, mimeType: String): String {
        return try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Media WhatsApp par attach kar diya hai. Contact chuno aur send karo."
        } catch (e: Exception) {
            "WhatsApp par media share nahi ho paya."
        }
    }
}
