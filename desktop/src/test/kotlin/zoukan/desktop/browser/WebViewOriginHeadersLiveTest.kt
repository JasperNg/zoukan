package zoukan.desktop.browser

import android.os.Looper
import android.webkit.WebView
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import me.friwi.jcefmaven.CefAppBuilder
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserHeadless
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefRenderHandler
import org.cef.handler.CefRequestHandlerAdapter
import org.chromium.support_lib_boundary.WebViewProviderFactoryBoundaryInterface
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import xyz.nulldev.androidcompat.webkit.KcefWebViewProvider
import java.awt.Rectangle
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Run alone with ZOUKAN_LIVE=true, ZOUKAN_CEF_DIR pointing to installed Chromium and a disposable java.io.tmpdir. */
class WebViewOriginHeadersLiveTest {
    private interface Provider {
        fun getProfile(): InvocationHandler
    }

    private interface Profile {
        fun addOriginMatchedHeader(name: String, value: String, origins: Set<String>)
        fun clearOriginMatchedHeader(name: String, value: String)
    }

    private inline fun <reified T> proxy(handler: InvocationHandler): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java), handler) as T

    private fun profile(view: WebView): Profile {
        val glue = WebView.getWebViewClassLoader().loadClass("org.chromium.support_lib_glue.SupportLibReflectionUtil")
        val factory = proxy<WebViewProviderFactoryBoundaryInterface>(
            glue.getMethod("createWebViewProviderFactory").invoke(null) as InvocationHandler,
        )
        check(factory.supportedFeatures.toSet().containsAll(listOf("MULTI_PROFILE", "CUSTOM_REQUEST_HEADERS")))
        return proxy<Profile>(proxy<Provider>(factory.createWebView(view)).getProfile())
    }

    @Test
    fun `headers follow the destination origin across subresources and redirects`() {
        assumeTrue(System.getenv("ZOUKAN_LIVE") == "true")
        val installDir = System.getenv("ZOUKAN_CEF_DIR")?.let(::File)
        assumeTrue(installDir?.isDirectory == true)
        val cache = Files.createTempDirectory("zoukan-cef-headers").toFile()
        val app = CefAppBuilder().apply {
            setInstallDir(installDir)
            addJcefArgs("--disable-background-networking")
            cefSettings.windowless_rendering_enabled = true
            cefSettings.root_cache_path = cache.absolutePath
            cefSettings.cache_path = "" // Keep browsing data in memory.
        }.build()

        val ready = CompletableFuture<Looper>()
        val thread = Thread {
            Looper.prepare()
            ready.complete(Looper.myLooper()!!)
            Looper.loop()
        }.apply {
            isDaemon = true
            start()
        }
        val looper = ready.get(5, TimeUnit.SECONDS)
        val local = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val other = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${local.address.port}"
        val foreign = "http://127.0.0.1:${other.address.port}"
        val client = app.createClient()
        val closed = CompletableFuture<Unit>()
        client.addLifeSpanHandler(
            object : CefLifeSpanHandlerAdapter() {
                override fun onBeforeClose(browser: CefBrowser) {
                    closed.complete(Unit)
                }
            },
        )
        var browser: CefBrowserHeadless? = null
        try {
            val expected = mapOf(
                "$base/page" to listOf("registered"),
                "$base/script" to listOf("registered"),
                "$base/redirect" to listOf("registered"),
                "$foreign/direct" to emptyList(),
                "$foreign/target" to emptyList(),
            )
            val seen = ConcurrentHashMap.newKeySet<String>()
            val done = CompletableFuture<Unit>()
            for ((server, origin) in listOf(local to base, other to foreign)) {
                server.createContext("/") { exchange ->
                    val path = exchange.requestURI.path
                    val url = origin + path
                    expected[url]?.let { values ->
                        val headers = exchange.requestHeaders
                        val requestedWith = if (origin == base) listOf("") else emptyList()
                        if (headers["X-Zoukan-Test"].orEmpty() != values ||
                            headers["X-Requested-With"].orEmpty() != requestedWith
                        ) {
                            done.completeExceptionally(
                                AssertionError("Unexpected headers at $url (X-Requested-With present: ${"X-Requested-With" in headers})"),
                            )
                        }
                        seen.add(url)
                        if (seen.containsAll(expected.keys)) done.complete(Unit)
                    }
                    exchange.responseHeaders.set("Cache-Control", "no-store")
                    when (path) {
                        "/page" -> {
                            val page = """
                                <script src="/script"></script>
                                <script src="$foreign/direct"></script>
                                <script src="/redirect"></script>
                            """.trimIndent().toByteArray()
                            exchange.responseHeaders.set("Content-Type", "text/html")
                            exchange.sendResponseHeaders(200, page.size.toLong())
                            exchange.responseBody.use { it.write(page) }
                        }
                        "/redirect" -> {
                            exchange.responseHeaders.set("Location", "$foreign/target")
                            exchange.sendResponseHeaders(302, -1)
                        }
                        else -> exchange.sendResponseHeaders(204, -1)
                    }
                    exchange.close()
                }
                server.start()
            }
            val view = mockk<WebView>(relaxed = true) { every { webViewLooper } returns looper }
            val provider = KcefWebViewProvider(view)
            every { view.webViewProvider } returns provider
            val profile = profile(view)
            profile.addOriginMatchedHeader("X-Zoukan-Test", "registered", setOf(base))
            profile.addOriginMatchedHeader("X-Requested-With", "", setOf(base))
            val field = KcefWebViewProvider::class.java.getDeclaredField("requestHandler").apply { isAccessible = true }
            client.addRequestHandler(field.get(provider) as CefRequestHandlerAdapter)
            val render = mockk<CefRenderHandler>(relaxed = true) { every { getViewRect(any()) } returns Rectangle(0, 0, 800, 600) }
            browser = CefBrowserHeadless(client, "$base/page", render)
            browser.createImmediately()
            try {
                done.get(60, TimeUnit.SECONDS)
            } catch (timeout: java.util.concurrent.TimeoutException) {
                throw AssertionError("Missing requests ${expected.keys - seen}", timeout)
            }
            profile.clearOriginMatchedHeader("X-Zoukan-Test", "registered")
            profile.clearOriginMatchedHeader("X-Requested-With", "")
        } finally {
            try {
                // Chromium can still post resource callbacks while its asynchronous close runs.
                if (browser != null) {
                    browser.close(true)
                    closed.get(10, TimeUnit.SECONDS)
                }
            } finally {
                client.dispose()
                app.dispose()
                looper.quit()
                thread.join(5_000)
                local.stop(0)
                other.stop(0)
            }
        }
    }
}
