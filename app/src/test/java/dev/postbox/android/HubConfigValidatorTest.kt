package dev.postbox.android

import dev.postbox.android.data.HubConfigValidator
import dev.postbox.android.data.HubField
import dev.postbox.android.data.HubValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubConfigValidatorTest {
    private fun valid(url: String, token: String = "test-token"): HubValidation.Valid {
        val result = HubConfigValidator.validate(url, token)
        assertTrue("expected $url to be valid but got $result", result is HubValidation.Valid)
        return result as HubValidation.Valid
    }

    private fun invalid(url: String, token: String = "test-token"): HubValidation.Invalid {
        val result = HubConfigValidator.validate(url, token)
        assertTrue("expected $url / $token to be rejected", result is HubValidation.Invalid)
        return result as HubValidation.Invalid
    }

    @Test
    fun httpsUrlsAreNormalizedLikeEndpointBaseUrl() {
        assertEquals("https://hub.example.invalid", valid("https://hub.example.invalid/").normalizedUrl)
        assertEquals("https://hub.example.invalid", valid("  https://hub.example.invalid///  ").normalizedUrl)
        assertEquals("https://hub.example.invalid", valid("https://hub.example.invalid:443").normalizedUrl)
        assertEquals("https://hub.example.invalid:8443", valid("https://hub.example.invalid:8443").normalizedUrl)
        assertEquals("https://hub.example.invalid:8443", valid("https://hub.example.invalid:08443").normalizedUrl)
    }

    @Test
    fun plainHttpIsRejectedExceptExplicitLoopback() {
        val remote = invalid("http://hub.example.invalid")
        assertEquals(HubField.Url, remote.field)
        assertEquals(HubConfigValidator.INSECURE_URL_MESSAGE, remote.message)
        assertEquals(HubConfigValidator.INSECURE_URL_MESSAGE, invalid("http://localhost:9000").message)
        assertEquals("http://127.0.0.1:9000", valid("http://127.0.0.1:9000").normalizedUrl)
        assertEquals("http://127.0.0.1", valid("http://127.0.0.1:80").normalizedUrl)
        val strict = HubConfigValidator.validate("http://127.0.0.1:9000", "test-token", allowLoopback = false)
        assertTrue(strict is HubValidation.Invalid)
    }

    @Test
    fun malformedUrlsAreRejected() {
        val bad = listOf(
            "",
            "hub.example.invalid",
            "ftp://hub.example.invalid",
            "https://",
            "https://hub.example.invalid/path",
            "https://hub.example.invalid?q=1",
            "https://hub.example.invalid#frag",
            "https://user@hub.example.invalid",
            "https://hub.example.invalid\\x",
            "https://hub example.invalid",
            "https://hub.example.invalid:0",
            "https://hub.example.invalid:65536",
            "https://hub.example.invalid:",
            "https://hub.example.invalid:abc",
            "https://:443",
        )
        for (url in bad) {
            val result = invalid(url)
            assertEquals("field for $url", HubField.Url, result.field)
        }
    }

    @Test
    fun bearerTokenMustBePrintableAsciiWithoutSpaces() {
        assertTrue(HubConfigValidator.isValidToken("good-token_123"))
        assertTrue(HubConfigValidator.isValidToken("!~"))
        assertFalse(HubConfigValidator.isValidToken(""))
        assertFalse(HubConfigValidator.isValidToken("bad token"))
        assertFalse(HubConfigValidator.isValidToken("bad\r\ntoken"))
        assertFalse(HubConfigValidator.isValidToken("töken"))
        assertFalse(HubConfigValidator.isValidToken("tab\ttoken"))
        assertFalse(HubConfigValidator.isValidToken("del\u007ftoken"))
        assertEquals(HubField.Token, invalid("https://hub.example.invalid", "bad token").field)
        assertEquals(HubConfigValidator.EMPTY_TOKEN_MESSAGE, invalid("https://hub.example.invalid", "   ").message)
    }

    @Test
    fun surroundingWhitespaceIsTrimmedFromUrlAndToken() {
        val result = valid("\n https://hub.example.invalid \t", "  test-token\n")
        assertEquals("https://hub.example.invalid", result.normalizedUrl)
        assertEquals("test-token", result.token)
    }

    @Test
    fun urlErrorsWinOverTokenErrors() {
        assertEquals(HubField.Url, invalid("http://hub.example.invalid", "bad token").field)
    }
}
