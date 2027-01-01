package com.dhananjaytech.messages.data.provider

/** Addresses that are no number and no mail address, though they look like one. Google Messages writes the ones of RCS into Android's store. */
internal object RcsAddress {
    private val scheme = Regex("^(?:sips?|tel):", RegexOption.IGNORE_CASE)
    private val number = Regex("""\+?[0-9][0-9 ().-]{2,}""")
    /** What Google adds to the name of a company: "somebank_ab12cd34_agent". */
    private val ending = Regex("(?:_[a-z0-9]{8})?_agent$", RegexOption.IGNORE_CASE)
    private val gaps = Regex("[_.\\s-]+")

    /** [address] without signs that nobody sees, and "+919000000091" for "sip:+919000000091@example.com;user=phone". */
    fun plain(address: String): String {
        val clean = if (address.all { it in ' '..'~' }) address else buildString {
            for (c in address) when (c.category) {
                CharCategory.FORMAT, CharCategory.CONTROL -> Unit
                CharCategory.DASH_PUNCTUATION -> append('-')
                CharCategory.SPACE_SEPARATOR -> append(' ')
                else -> append(c)
            }
        }.trim().ifEmpty { address }
        if (scheme.find(clean) == null) return clean
        val rest = clean.replaceFirst(scheme, "").substringBefore(';')
        return rest.substringBefore('@').takeIf { number.matches(it) && !isOfCompany(rest) } ?: rest
    }

    private fun isOfCompany(plain: String): Boolean {
        val host = plain.substringAfterLast('@').trim().lowercase()
        return host == "rbm.goog" || host.endsWith(".rbm.goog") || host.startsWith("botplatform.") || ".botplatform." in host
    }

    /**
     * The name in the address of a company that writes by RCS: "Some Bank" for "some_bank_ab12cd34_agent@rbm.goog". One without
     * letters keeps its address: "139" is somebody else. Null = no such address.
     */
    fun company(address: String): String? {
        if ('@' !in address) return null
        val plain = plain(address)
        if (!isOfCompany(plain)) return null
        val own = plain.substringBeforeLast('@').trim()
        if (own.none(Char::isLetter)) return plain.trim().lowercase()
        val name = own.replace(ending, "").takeIf { it.any(Char::isLetter) } ?: own
        return name.split(gaps).filter { it.isNotEmpty() }.joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
    }

    /** An RCS group itself, not one of its people. */
    fun isGroup(address: String) = address.trim().endsWith("@rcs.google.com", ignoreCase = true)

    /** From or To of one message. */
    fun people(addresses: List<String>): List<String> = addresses.filterNot(::isGroup).ifEmpty { addresses }

    /** The people of a chat. With only one of them known the group stays in the list, or it would look like the chat with this person. */
    fun members(addresses: List<String>): List<String> = addresses.filterNot(::isGroup).takeIf { it.size > 1 } ?: addresses
}
