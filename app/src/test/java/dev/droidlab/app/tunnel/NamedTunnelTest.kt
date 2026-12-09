package dev.droidlab.app.tunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class NamedTunnelTest {

    private fun token(json: String) = Base64.getEncoder().encodeToString(json.toByteArray())

    private val valid = token("""{"a":"0123456789abcdef","t":"11111111-2222-3333-4444-555555555555","s":"c2VjcmV0"}""")

    @Test
    fun `hostname is normalised`() {
        assertEquals("lab.example.com", NamedTunnel.parseHostname(" https://Lab.Example.com/ "))
        assertEquals("a-b.xn--p1ai", NamedTunnel.parseHostname("a-b.xn--p1ai."))
    }

    @Test
    fun `bad hostnames are rejected`() {
        listOf("", "localhost", "lab.example.com/mcp", "lab.example.com:8000", "-a.example.com", "a..com", "1.2.3.4", "a b.com")
            .forEach { assertNull(it, NamedTunnel.parseHostname(it)) }
    }

    @Test
    fun `token is accepted bare or inside the install command`() {
        assertEquals(valid, NamedTunnel.parseToken(valid))
        assertEquals(valid, NamedTunnel.parseToken("sudo cloudflared service install $valid\n"))
    }

    @Test
    fun `bad tokens are rejected`() {
        listOf(
            "",
            "not-base64!",
            token("[]"),
            token("""{"a":"x","t":"not-a-uuid","s":"y"}"""),
            token("""{"a":"x","t":"11111111-2222-3333-4444-555555555555"}"""),
            token("""{"a":1,"t":"11111111-2222-3333-4444-555555555555","s":"y"}"""),
            "A".repeat(5000),
        ).forEach { assertNull(it.take(40), NamedTunnel.parseToken(it)) }
    }

    @Test
    fun `toString hides the token`() {
        assertFalse(valid in NamedTunnel("lab.example.com", valid).toString())
    }
}
