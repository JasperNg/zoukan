package eu.kanade.tachiyomi.network.interceptor

import io.kotest.matchers.shouldBe
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Test

class CloudflareInterceptorBehaviorTest {

    @Test
    fun `challengeUrl keeps GET URL and rewrites non-GET requests to site root`() {
        val get = Request.Builder().url("https://source.example/api/manga?page=2#top").get().build()
        val post = Request.Builder()
            .url("https://source.example/api/graphql?op=list#hash")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()

        CloudflareInterceptor.challengeUrl(get) shouldBe "https://source.example/api/manga?page=2#top"
        CloudflareInterceptor.challengeUrl(post) shouldBe "https://source.example/"
    }

    @Test
    fun `safeHeaders drops Origin, User-Agent, and merges mixed-case header names`() {
        val headers = Headers.Builder()
            .add("Origin", "https://source.example")
            .add("User-Agent", "CustomUA/1.0")
            .add("Referer", "https://source.example/first")
            .add("referer", "https://source.example/second")
            .add("X-Test", "ok")
            .build()

        CloudflareInterceptor.safeHeaders(headers) shouldBe mapOf(
            "referer" to "https://source.example/first",
            "x-test" to "ok",
        )
    }
}
