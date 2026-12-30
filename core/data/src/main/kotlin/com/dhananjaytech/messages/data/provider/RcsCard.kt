package com.dhananjaytech.messages.data.provider

import org.json.JSONArray
import org.json.JSONObject

/** A card of business RCS. Google Messages left it in Android's store as a part of a picture message. */
object RcsCard {
    const val MIME = "application/vnd.gsma.botmessage.v1.0+json"

    /** Title, text and links of each card. Null = not a card that we know. */
    fun text(json: String): String? = runCatching {
        val message = JSONObject(json).getJSONObject("message")
        val cards = message.optJSONObject("generalPurposeCard")?.optJSONObject("content")?.let(::listOf)
            ?: message.optJSONObject("generalPurposeCardCarousel")?.optJSONArray("content")?.objects().orEmpty()
        cards.flatMap { card ->
            val links = card.optJSONArray("suggestions")?.objects().orEmpty()
                .mapNotNull { it.optJSONObject("action")?.optJSONObject("urlAction")?.optJSONObject("openUrl")?.optString("url") }
            listOf(card.optString("title"), card.optString("description")) + links
        }.filter { it.isNotBlank() }.distinct().joinToString("\n").ifBlank { null }
    }.getOrNull()

    private fun JSONArray.objects() = (0 until length()).mapNotNull(::optJSONObject)
}
