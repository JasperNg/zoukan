package xyz.nulldev.androidcompat.webkit

import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.cef.network.CefRequest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class KcefOriginHeadersTest {
    private val headers = KcefOriginHeaders()
    private val origin = "https://example.org"

    @Test
    fun `an empty header replaces the browser value only on matching requests`() {
        headers.add("X-Requested-With", "", setOf(origin))
        val request = mockk<CefRequest>(relaxed = true) {
            every { url } returns "$origin/catalog"
            every { identifier } returns 12L
        }
        headers.applyTo(request)
        verify(exactly = 1) { request.setHeaderByName("X-Requested-With", "", true) }
        headers.forUrl("https://other.org/") shouldBe emptyMap()
        headers.forUrl("https://example.org:444/") shouldBe emptyMap()
        KcefOriginHeaders().forUrl(origin) shouldBe emptyMap()
        headers.reset()
        headers.forUrl(origin) shouldBe emptyMap()
    }

    @Test
    fun `values are combined once per name and clearing one leaves the others intact`() {
        headers.add("X-Test", "one", setOf(origin))
        headers.add("x-test", "one", setOf(origin, "https://other.org"))
        headers.add("X-Test", "two", setOf("*"))
        headers.forUrl(origin) shouldBe mapOf("X-Test" to "one, two")
        headers.forUrl("file:///example.org") shouldBe emptyMap()
        headers.clear("X-TEST", "one")
        headers.forUrl(origin) shouldBe mapOf("X-Test" to "two")
        headers.forUrl("https://other.org") shouldBe mapOf("X-Test" to "two")
    }

    @Test
    fun `invalid registrations never change the active rules`() {
        for (name in listOf("", "X:Test", "X Test", "Host", "Content-Length", "Transfer-Encoding")) {
            assertThrows<IllegalArgumentException> { headers.add(name, "value", setOf(origin)) }
        }
        assertThrows<IllegalArgumentException> { headers.add("Test", "a\r\nX: b", setOf(origin)) }
        assertThrows<IllegalArgumentException> { headers.add("Test", "value", setOf(origin, "bad origin")) }
        headers.forUrl(origin) shouldBe emptyMap()
    }

    @Test
    fun `redirects drop custom values even after a rule is cleared`() {
        headers.add("X-Test", "source", setOf(origin))
        val request = mockk<CefRequest>(relaxed = true) {
            every { identifier } returns 42L
            every { url } returns origin
        }
        headers.applyTo(request)
        headers.clear("X-Test", "source")
        val redirect = mockk<CefRequest>(relaxed = true) {
            every { identifier } returns 42L
            every { url } returns "https://other.org"
            every { getHeaderMap(any()) } answers {
                firstArg<MutableMap<String, String>>().putAll(mapOf("x-test" to "source", "Accept" to "text/html"))
            }
        }
        headers.applyTo(redirect)
        verify { redirect.setHeaderMap(mapOf("Accept" to "text/html")) }
    }
}
