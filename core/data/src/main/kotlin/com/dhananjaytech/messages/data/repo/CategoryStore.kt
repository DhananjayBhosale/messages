package com.dhananjaytech.messages.data.repo

import com.dhananjaytech.messages.data.dataJson
import com.dhananjaytech.messages.data.db.BlockRow
import com.dhananjaytech.messages.data.db.CategoryRow
import com.dhananjaytech.messages.data.db.RuleRow
import com.dhananjaytech.messages.data.db.UserDao
import com.dhananjaytech.messages.data.decodeOrNull
import com.dhananjaytech.messages.data.index.Sorter
import com.dhananjaytech.messages.model.BlockKind
import com.dhananjaytech.messages.model.BlockRule
import com.dhananjaytech.messages.model.Category
import com.dhananjaytech.messages.model.CategoryId
import com.dhananjaytech.messages.model.CategoryOrigin
import com.dhananjaytech.messages.model.SortRule
import com.dhananjaytech.messages.model.argb
import com.dhananjaytech.messages.model.settings.SpamStrictness

/** Tabs, sorting rules and block rules as the index needs them. */
class CategoryStore(private val dao: UserDao) {
    @Volatile private var cached: List<Category>? = null

    fun forget() { cached = null }

    suspend fun all(): List<Category> = cached ?: decode(dao.categories()).also { cached = it }

    suspend fun exists(id: String) = all().any { it.id.value == id }

    /** Built-in tabs that are not stored yet (first start, or added in an app update) come from [BUILT_IN]. */
    fun decode(rows: List<CategoryRow>): List<Category> {
        val stored = rows.mapNotNull { decodeOrNull(Category.serializer(), it.json) }
        val missing = BUILT_IN.filter { b -> stored.none { it.id == b.id } }
        val out = stored.toMutableList()
        // A tab that came with an update goes in front of the built-in tab it stands before in [BUILT_IN].
        for (tab in missing.asReversed()) {
            val after = BUILT_IN.dropWhile { it.id != tab.id }.drop(1)
            val at = out.indexOfFirst { o -> after.any { it.id == o.id } }
            if (at >= 0) out.add(at, tab) else out.add(tab)
        }
        return out
    }

    suspend fun store(list: List<Category>) {
        dao.clearCategories()
        dao.putCategories(list.mapIndexed { i, c -> CategoryRow(c.id.value, i, dataJson.encodeToString(Category.serializer(), c)) })
        forget()
    }

    suspend fun rules(): List<SortRule> = dao.rules().mapNotNull(::rule)
    fun rule(row: RuleRow): SortRule? = decodeOrNull(SortRule.serializer(), row.json)
    /** The newest rule wins; editing a rule keeps its place. */
    suspend fun putRule(rule: SortRule) {
        val rows = dao.rules()
        val position = rows.firstOrNull { it.id == rule.id }?.position ?: ((rows.maxOfOrNull { it.position } ?: 0) + 1)
        dao.put(RuleRow(rule.id, position, dataJson.encodeToString(SortRule.serializer(), rule)))
    }

    fun block(row: BlockRow) = BlockRule(row.id, runCatching { BlockKind.valueOf(row.kind) }.getOrDefault(BlockKind.SENDER_ID), row.value, row.allow)

    suspend fun sorter(strictness: SpamStrictness, rules: List<SortRule>? = null, keyOf: (String) -> String): Sorter {
        val tabs = all()
        return Sorter(
            rules ?: rules(), dao.blocks().map(::block),
            spendTabs = tabs.filter { it.origin == CategoryOrigin.SPENDING && it.spendCategory != null }.associate { it.spendCategory!! to it.id.value },
            categories = tabs.mapTo(HashSet()) { it.id.value } - CategoryId.ALL.value, strictness = strictness, keyOf = keyOf,
        )
    }

    companion object {
        private fun builtIn(id: CategoryId, colour: Long, icon: String) = Category(id, origin = CategoryOrigin.BUILT_IN, colour = argb(colour), iconKey = icon)

        val BUILT_IN = listOf(
            builtIn(CategoryId.ALL, 0xFF5A48E0, "all"), builtIn(CategoryId.PERSONAL, 0xFF4F7EC4, "personal"), builtIn(CategoryId.MONEY, 0xFF147538, "money"),
            builtIn(CategoryId.OTP, 0xFFB7791F, "otp"), builtIn(CategoryId.BILLS, 0xFFC2571A, "bills"), builtIn(CategoryId.TRAVEL, 0xFF0E8F8E, "travel"),
            builtIn(CategoryId.ORDERS, 0xFF8A5A2B, "orders"), builtIn(CategoryId.SERVICES, 0xFF4F46E5, "services"), builtIn(CategoryId.OFFERS, 0xFFB0467F, "offers"), builtIn(CategoryId.SPAM, 0xFF6B7080, "spam"),
        )
    }
}
