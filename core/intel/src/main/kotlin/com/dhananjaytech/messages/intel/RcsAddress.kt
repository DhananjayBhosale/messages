package com.dhananjaytech.messages.intel

/**
 * The addresses of business RCS in Android's store: messages come from "growing-tree-bank_3fd31zjb_agent@rbm.goog", and the
 * chat with the same business has another name at "bot.rcs.google.com".
 */
object RcsAddress {
    private const val SENDER = "@rbm.goog"
    private const val CHAT = "@bot.rcs.google.com"
    private const val AGENT = "_agent"
    /** Words after the name of a company that say what the messages are about. */
    private val EXTRA = setOf("india", "offers", "promo", "alerts", "updates")

    /** Who wrote a message. */
    fun isSender(address: String) = address.trim().endsWith(SENDER, ignoreCase = true)
    /** Who the chat is with. The name before the "@" is not the one of the sender. */
    fun isChat(address: String) = address.trim().endsWith(CHAT, ignoreCase = true)
    fun isBusiness(address: String) = isSender(address) || isChat(address)

    /** "growing", "tree", "bank": the name that the business chose, without the id that Google adds. */
    internal fun words(address: String): List<String> {
        val name = address.trim().lowercase().substringBeforeLast('@')
        val own = name.removeSuffix(AGENT)
        val id = own.substringAfterLast('_', "")
        val isId = own != name && (id.length == 8 || id.length in 4..12 && id.any(Char::isDigit))
        return (if (isId) own.substringBeforeLast('_') else own).map { if (it in 'a'..'z' || it in '0'..'9') it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }
    }

    /** [words] as one name for the list of companies. */
    internal fun plain(words: List<String>) = words.dropLastWhile { it in EXTRA }.joinToString("")
}
