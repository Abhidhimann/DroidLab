package dev.droidlab.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadTicketsTest {
    private var now = 1_000_000L
    private val tickets = UploadTickets(ttlMillis = 1_000, maxOpen = 3, clock = { now })

    @Test
    fun `a ticket works once`() {
        val t = tickets.issue()
        assertTrue(tickets.redeem(t))
        assertFalse(tickets.redeem(t))
    }

    @Test
    fun `tickets have the shape the server lets through, and differ`() {
        val a = tickets.issue()
        val b = tickets.issue()
        assertTrue(UploadTickets.SHAPE.matches(a))
        assertNotEquals(a, b)
    }

    @Test
    fun `a ticket expires`() {
        val t = tickets.issue()
        now += 1_000
        assertFalse(tickets.redeem(t))
    }

    @Test
    fun `unknown and near-miss tickets are refused`() {
        val t = tickets.issue()
        assertFalse(tickets.redeem(""))
        assertFalse(tickets.redeem(t.dropLast(1)))
        assertFalse(tickets.redeem(t + "x"))
        assertTrue(tickets.redeem(t))
    }

    @Test
    fun `the oldest open ticket gives way past the cap`() {
        val first = tickets.issue()
        val rest = List(3) { tickets.issue() }
        assertFalse(tickets.redeem(first))
        assertEquals(listOf(true, true, true), rest.map { tickets.redeem(it) })
    }

    @Test
    fun `clear drops every ticket`() {
        val t = tickets.issue()
        tickets.clear()
        assertFalse(tickets.redeem(t))
    }
}
