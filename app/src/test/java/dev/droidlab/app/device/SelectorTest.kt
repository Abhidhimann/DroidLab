package dev.droidlab.app.device

import dev.droidlab.app.core.LabException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectorTest {

    @Test
    fun `text full-matches as a regex, not a substring`() {
        val selector = Selector(text = "Save")
        assertTrue(selector.matches("Save", null, null, null))
        assertFalse(selector.matches("Save draft", null, null, null))
    }

    @Test
    fun `alternation and case-insensitive flags work`() {
        val selector = Selector(text = "(?i)home|bill")
        assertTrue(selector.matches("BILL", null, null, null))
        assertFalse(selector.matches("Billing", null, null, null))
    }

    @Test
    fun `matches content description and hint too`() {
        val selector = Selector(text = "Search")
        assertTrue(selector.matches(null, "Search", null, null))
        assertTrue(selector.matches("", null, "Search", null))
    }

    @Test
    fun `invalid regex still matches as plain text`() {
        val selector = Selector(text = "Save (draft")
        assertTrue(selector.matches("Save (draft", null, null, null))
    }

    @Test
    fun `regex special characters in exact text still match`() {
        assertTrue(Selector(text = "Total (₹)").matches("Total (₹)", null, null, null))
    }

    @Test
    fun `multi-line text matches with DOT_MATCHES_ALL`() {
        assertTrue(Selector(text = "Today.*").matches("Today's\nSales", null, null, null))
    }

    @Test
    fun `id and text must both match when both are given`() {
        val selector = Selector(text = "Save", id = ".*:id/save")
        assertTrue(selector.matches("Save", null, null, "com.example.shop:id/save"))
        assertFalse(selector.matches("Save", null, null, "com.example.shop:id/cancel"))
    }

    @Test(expected = LabException::class)
    fun `regex matching stops when its time budget runs out`() {
        matchesWithin(Regex("a+b"), "a".repeat(100) + "b", budgetNs = -1)
    }

    @Test
    fun `regex matching within budget works`() {
        assertTrue(matchesWithin(Regex("a+b"), "aaab", budgetNs = 1_000_000_000))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `needs text or id`() {
        Selector()
    }
}
