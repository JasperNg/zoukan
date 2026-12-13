package zoukan.desktop.harness

import eu.kanade.tachiyomi.network.NetworkHelper
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import mihon.data.extension.service.ExtensionStoreService
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.Platform
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.ZoukanRuntime
import zoukan.desktop.app.AppShutdown
import zoukan.desktop.app.SelfTest
import zoukan.desktop.secrets.SecretStore
import zoukan.extension.DesktopExtensionInstaller
import zoukan.extension.DesktopExtensionLoader
import java.io.File
import java.nio.file.Files

internal object ExtensionLiveE2EVerdict {
    private val APP_SIDE_FAILURE_MARKERS = listOf(
        "LinkageError",
        "NoSuchMethodError",
        "NoClassDefFoundError",
        "AbstractMethodError",
        "IncompatibleClassChangeError",
        "NoRegisteredInstanceException",
        "UnsupportedClassVersionError",
    )

    private const val CLOUDFLARE_MANUAL = "Failed to bypass Cloudflare"

    private fun CompatibilityHarness.Row.allReportedText(): String =
        listOf(popular, latest, search, details, chapters, pages, image, error)
            .filter(String::isNotEmpty)
            .joinToString(" ")

    private fun CompatibilityHarness.Row.passedEndToEnd(): Boolean =
        passed && (image.isEmpty() || image.startsWith("ok"))

    fun evaluate(
        rows: List<CompatibilityHarness.Row>,
        narrowed: Boolean,
        minPassOverride: Int? = null,
    ): List<String> {
        if (rows.isEmpty()) return listOf("No extensions were checked")

        val failures = mutableListOf<String>()

        for (row in rows) {
            if (!row.install.startsWith("ok")) {
                failures += "${row.pkg}: install failed (${row.error.ifEmpty { row.install.ifEmpty { "unknown" } }})"
                continue
            }
            val combinedText = row.allReportedText()
            val appMarker = APP_SIDE_FAILURE_MARKERS.firstOrNull { it in combinedText }
            if (appMarker != null) {
                val detail = row.error.ifEmpty { combinedText }
                failures += "${row.pkg}: app-side error ($appMarker): $detail"
            }
            if (row.image.startsWith("undecodable")) {
                failures += "${row.pkg}: undecodable image (${row.image})"
            }
        }

        val nonCloudflare = rows.filterNot { CLOUDFLARE_MANUAL in it.allReportedText() }
        if (nonCloudflare.isEmpty()) {
            failures += "All ${rows.size} extensions required manual Cloudflare bypass; none completed live scraping"
            return failures.distinct()
        }

        val passed = nonCloudflare.count { it.passedEndToEnd() }
        val requiredPasses = minPassOverride ?: if (narrowed) {
            nonCloudflare.size
        } else {
            ((nonCloudflare.size + 1) / 2).coerceAtLeast(1)
        }

        if (passed < requiredPasses) {
            val failingRows = nonCloudflare
                .filterNot { it.passedEndToEnd() }
                .joinToString("; ") { row ->
                    val detail = row.error.ifEmpty { row.image.ifEmpty { "did not pass" } }
                    "${row.pkg}: $detail"
                }
            val suffix = if (failingRows.isNotEmpty()) ": $failingRows" else ""
            failures += "Only $passed of ${nonCloudflare.size} non-Cloudflare extensions passed end to end (required $requiredPasses)$suffix"
        }

        return failures.distinct()
    }
}

/**
 * Windows-only live network end-to-end test that installs [CompatibilityHarness.DEFAULT_PACKAGES]
 * (or `-Pzoukan.e2e.package=...`) from a sample store and runs popular, latest, search, details,
 * chapters, page list, and first-page image decoding against the real sites.
 *
 * Skips itself outside Windows and unless run via `:desktop:extensionLiveTest` (which sets
 * `-Dzoukan.e2e.live=true`). Deletes all downloaded extension jars, HTTP caches, browser caches,
 * and temporary profile files in `finally`.
 */
class ExtensionLiveE2ETest {

    @Test
    fun `default extensions work end to end against live sites`() {
        assumeTrue(Platform.current == Platform.WINDOWS, "Live extension E2E tests run on Windows only")
        assumeTrue(System.getProperty("zoukan.e2e.live") == "true", "Live network end-to-end test; run with :desktop:extensionLiveTest")

        val storeId = System.getProperty("zoukan.e2e.store") ?: SampleStores.KEIYOUSHI.id
        val store = SampleStores.ALL.firstOrNull { it.id == storeId }
            ?: error("Unknown store \"$storeId\"; the stores are ${SampleStores.ALL.map { it.id }}")
        val packages = System.getProperty("zoukan.e2e.package")
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()
        val minPass = System.getProperty("zoukan.e2e.minPass")?.let { raw ->
            requireNotNull(raw.toIntOrNull()?.takeIf { it >= 1 }) {
                "zoukan.e2e.minPass must be a positive integer, not \"$raw\""
            }
        }

        val dirs = ZoukanDirs(Files.createTempDirectory("zoukan-e2e-live").toFile())
        try {
            System.setProperty(SecretStore.FILE_STORE_PROPERTY, "true")
            ZoukanRuntime.start(dirs, interactiveBrowser = false)
            Injekt.get<NetworkHelper>()

            val harness = CompatibilityHarness(
                dirs = dirs,
                storeService = Injekt.get<ExtensionStoreService>(),
                installer = Injekt.get<DesktopExtensionInstaller>(),
                loader = Injekt.get<DesktopExtensionLoader>(),
                options = CompatibilityHarness.Options(
                    storeUrl = store.url,
                    storeId = store.id,
                    packages = packages,
                    minExtensions = store.minExtensions,
                ),
            )

            val (report, rows) = harness.run()
            val reportFile = File("build/reports/e2e/extensions-live-${store.id}.md")
            report.save(reportFile)

            val traceSource = File(dirs.reports, "extensions-traces-${store.id}-${Platform.id}.txt")
            if (traceSource.isFile && traceSource.length() > 0) {
                val traceDest = File("build/reports/e2e/extensions-live-traces-${store.id}.txt")
                traceDest.parentFile.mkdirs()
                traceSource.copyTo(traceDest, overwrite = true)
            }

            val failures = ExtensionLiveE2EVerdict.evaluate(
                rows = rows,
                narrowed = packages.isNotEmpty(),
                minPassOverride = minPass,
            )
            val passedCount = rows.count { it.passed && (it.image.isEmpty() || it.image.startsWith("ok")) }
            withClue("Live E2E passed $passedCount/${rows.size} extensions (report: ${reportFile.path}): ${failures.joinToString(" | ")}") {
                failures.shouldBeEmpty()
            }
        } finally {
            runCatching { ZoukanRuntime.shutdown() }
            runCatching { AppShutdown.flushProcessStateAndReleaseLocks() }
            runCatching { SelfTest.deleteProfile(dirs.root) }
        }
    }
}
