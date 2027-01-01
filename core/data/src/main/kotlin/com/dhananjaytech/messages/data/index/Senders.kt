package com.dhananjaytech.messages.data.index

import android.telephony.PhoneNumberUtils
import android.util.LruCache
import com.dhananjaytech.messages.data.provider.RcsAddress
import com.dhananjaytech.messages.intel.SenderInfo
import com.dhananjaytech.messages.intel.SmsInput
import com.dhananjaytech.messages.intel.SmsIntel

/** Turns raw senders into chat keys, always by the engine's own rules, so that a contact and a message can never disagree. */
class Senders(private val intel: SmsIntel, val region: () -> String) {
    private val cache = LruCache<String, SenderInfo>(4_000)

    @Volatile private var country = ""

    fun info(address: String): SenderInfo {
        val here = region()
        if (here != country) { cache.evictAll(); country = here }
        return cache.get(address) ?: read(address, here).also { cache.put(address, it) }
    }

    private fun read(address: String, here: String): SenderInfo {
        val info = intel.analyze(SmsInput(written(address), "", 0, region = here)).sender
        // The engine knows the numbers of some countries, Android those of all.
        if (!info.isPhoneNumber || here == "IN" || '+' in address) return info
        return PhoneNumberUtils.formatNumberToE164(written(address), here)?.let { info.copy(groupKey = "$PHONE$it") } ?: info
    }

    /** [address] as the engine can read it: a company that writes by RCS by its name. */
    fun written(address: String): String = RcsAddress.company(address) ?: RcsAddress.plain(address)

    /** One person, one company, or one set of people. [recipients] are the other people of Android's thread. */
    fun chat(address: String, recipients: List<String> = emptyList()): String =
        group(recipients.map(::single)) ?: single(address.ifBlank { recipients.firstOrNull().orEmpty() })

    /** The name that the group [old] has now. An older version had everything with an "@" as a mail address; a company or an unknown sender stays as it is. An id that names no two people stays too. */
    fun renamed(old: String): String {
        val members = membersOf(old)
        if (members.size < 2) return old
        val people = members.map { if (it.startsWith(MAIL) || it.startsWith(PHONE) || it.startsWith(SHORT)) single(it.substringAfter(':')) else it }
        return group(people) ?: people.first()
    }

    /** Null: one person or company only. */
    private fun group(people: List<String>): String? {
        // Android knows only the group and one of its people at most. It is still no chat with the one who wrote.
        val (groups, known) = people.distinct().partition(::isNameless)
        if (groups.isNotEmpty() && known.size < 2) return groups.min()
        return if (known.size > 1) GROUP + known.sorted().joinToString(",") else null
    }

    private fun single(address: String): String {
        val written = written(address)
        return if (RcsAddress.isGroup(written)) NAMELESS + written.trim().lowercase() else if ('@' in written && RcsAddress.company(address) == null) mail(written) else info(address).groupKey
    }

    fun forget() = cache.evictAll()

    companion object {
        private const val GROUP = "g:"
        private const val NAMELESS = "g:rcs:"
        private const val MAIL = "mail:"
        const val PHONE = "tel:"
        private const val SHORT = "num:"

        /** The chat of [address] as a mail address. Rules that were made for a company while it was filed so keep their meaning. */
        fun mail(address: String) = MAIL + address.trim().lowercase()

        fun isGroup(chat: String) = chat.startsWith(GROUP)
        /** People, groups and short numbers have one conversation. Only a company is split by category. */
        fun isOneChat(chat: String) = chat.startsWith(PHONE) || chat.startsWith(GROUP) || chat.startsWith(MAIL) || chat.startsWith(SHORT)
        fun isPerson(chat: String) = chat.startsWith(PHONE) || chat.startsWith(MAIL)
        /** People and groups. The app learns nothing from their messages. */
        fun isPrivate(chat: String) = isPerson(chat) || isGroup(chat)
        /** An RCS group whose people Android's store does not name. Nobody can be answered there. */
        fun isNameless(chat: String) = chat.startsWith(NAMELESS)
        /** The address of such a group. */
        fun namelessAddress(chat: String) = chat.removePrefix(NAMELESS)
        fun canReply(chat: String) = isOneChat(chat) && !isNameless(chat)

        fun conversation(chat: String, category: String) = if (isOneChat(chat)) chat else "$chat/$category"
        fun chatOf(conversation: String) = if (isOneChat(conversation)) conversation else conversation.substringBeforeLast(SPEND, conversation.substringBeforeLast('/'))
        /** The numbers under which the people of [conversation] were filed: "+919000000091", or "57575" when nothing says the country. */
        fun filedAs(conversation: String): List<String> =
            chatOf(conversation).removePrefix(GROUP).split(',').filter { it.startsWith(PHONE) || it.startsWith(SHORT) }.map { it.substringAfter(':') }
        private fun membersOf(group: String) = group.removePrefix(GROUP).split(',').filter { it.substringAfter(':').isNotBlank() }
        /** The id of a group names a company or an unknown sender. It has no address of it. */
        fun hasNamed(group: String) = isGroup(group) && !isNameless(group) && membersOf(group).any { !it.startsWith(MAIL) && !it.startsWith(PHONE) && !it.startsWith(SHORT) }
        /** The mail addresses in the id of [conversation], as they were filed. */
        fun mailsOf(conversation: String): List<String> = chatOf(conversation).removePrefix(GROUP).split(',').filter { it.startsWith(MAIL) }.map { it.removePrefix(MAIL) }
        /** The tab of a chat with a company. */
        fun tabOf(conversation: String) = conversation.substring(chatOf(conversation).length).removePrefix("/")
        /** The name of a spending tab can have a "/" of its own: "hdr:HDFCBK/spend-emi/loan". */
        private const val SPEND = "/spend-"
    }
}
