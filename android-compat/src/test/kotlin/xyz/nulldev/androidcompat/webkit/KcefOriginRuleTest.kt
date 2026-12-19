package xyz.nulldev.androidcompat.webkit

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class KcefOriginRuleTest {
    @Test
    fun `exact origins compare the scheme host and effective port`() {
        val rule = KcefOriginRule.parse("HTTPS://Example.Org")
        rule.matches("https://EXAMPLE.org:443/page?query#section") shouldBe true
        rule.matches("https://example.org") shouldBe true
        rule.matches("https://example.org:8443") shouldBe false
        rule.matches("http://example.org:443") shouldBe false
        rule.matches("https://a.example.org") shouldBe false
        rule.matches("https://example.org@other.org/") shouldBe false
        rule.matches("https://other.org/?next=https://example.org") shouldBe false
        KcefOriginRule.parse("http://example.org:80").matches("http://example.org/") shouldBe true
    }

    @Test
    fun `wildcards require one or more whole subdomain labels`() {
        val rule = KcefOriginRule.parse("https://*.Example.org:9443")
        rule.matches("https://one.example.org:9443/") shouldBe true
        rule.matches("https://one.two.example.org:9443/") shouldBe true
        rule.matches("https://example.org:9443/") shouldBe false
        rule.matches("https://.example.org:9443/") shouldBe false
        rule.matches("https://notexample.org:9443/") shouldBe false
        rule.matches("https://one.example.org.other.org:9443/") shouldBe false
        rule.matches("https://one.example.org/") shouldBe false
    }

    @Test
    fun `literal addresses and international hostnames are canonicalized`() {
        KcefOriginRule.parse("https://[0:0::1]").matches("https://[::1]/") shouldBe true
        KcefOriginRule.parse("http://127.0.0.1").matches("http://localhost") shouldBe false
        KcefOriginRule.parse("http://127.0.0.1").matches("http://127.0.0.1:80/") shouldBe true
        KcefOriginRule.parse("https://bücher.example").matches("https://xn--bcher-kva.example/") shouldBe true
    }

    @Test
    fun `custom schemes and the global wildcard do not require a specific host`() {
        val custom = KcefOriginRule.parse("my-app://")
        custom.matches("MY-APP://host:8000/page") shouldBe true
        custom.matches("my-app-extra://host") shouldBe false
        val any = KcefOriginRule.parse("*")
        any.matches("my-app://host") shouldBe true
        any.matches("http://example.org:8000") shouldBe true
        any.matches("https://") shouldBe false
        any.matches("invalid") shouldBe false
    }

    @Test
    fun `invalid rules are rejected at registration`() {
        listOf(
            "", "example.org", "://", "https://", "https://*", "https://*example.org",
            "https://a.*.org", "https://*.127.0.0.1", "https://*.[::1]", "https://..org",
            "https://example.org/", "https://example.org/a", "https://example.org?query",
            "https://example.org#fragment", "https://user@example.org", "https://example.org:",
            "https://example.org:65536", "https://example.org:*", "custom://host", "1scheme://",
        ).forEach { rule ->
            assertThrows<IllegalArgumentException> { KcefOriginRule.parse(rule) }
        }
    }
}
