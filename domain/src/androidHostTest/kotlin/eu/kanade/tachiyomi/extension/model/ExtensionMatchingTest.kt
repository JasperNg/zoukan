package eu.kanade.tachiyomi.extension.model

import io.kotest.matchers.shouldBe
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class ExtensionMatchingTest {

    private val pkg = "eu.kanade.tachiyomi.extension.all.mangadex"

    @Test
    fun `Identity key combines package name and signing key`() {
        installed(versionCode = 1, signature = KEY_A).identityKey shouldBe "${pkg}_$KEY_A"
    }

    @Test
    fun `Same package signed by another store's key is not an update`() {
        val installed = installed(versionCode = 211, signature = KEY_A)
        val available = listOf(available(versionCode = 106001, signature = KEY_B, store = storeB))

        installed.findAvailable(available) shouldBe null
    }

    @Test
    fun `Same package and signing key is matched among other stores`() {
        val installed = installed(versionCode = 211, signature = KEY_A)
        val fromStoreA = available(versionCode = 212, signature = KEY_A, store = storeA)
        val available = listOf(
            available(versionCode = 106001, signature = KEY_B, store = storeB),
            fromStoreA,
        )

        installed.findAvailable(available) shouldBe fromStoreA
    }

    @Test
    fun `Another package with the same signing key is not matched`() {
        val installed = installed(versionCode = 1, signature = KEY_A)
        val available = listOf(available(versionCode = 2, signature = KEY_A, store = storeA, pkgName = "other"))

        installed.findAvailable(available) shouldBe null
    }

    @Test
    fun `Newest of several stores sharing a signing key is picked`() {
        val installed = installed(versionCode = 1, signature = KEY_A)
        val newest = available(versionCode = 3, signature = KEY_A, store = storeC)
        val available = listOf(
            available(versionCode = 2, signature = KEY_A, store = storeA),
            newest,
        )

        installed.findAvailable(available) shouldBe newest
    }

    @Test
    fun `Outdated when the version code or extension lib is newer`() {
        val installed = installed(versionCode = 5, signature = KEY_A, libVersion = 1.4)

        installed.isOutdatedComparedTo(available(versionCode = 5, signature = KEY_A, store = storeA)) shouldBe
            false
        installed.isOutdatedComparedTo(available(versionCode = 4, signature = KEY_A, store = storeA)) shouldBe
            false
        installed.isOutdatedComparedTo(available(versionCode = 6, signature = KEY_A, store = storeA)) shouldBe
            true
        installed.isOutdatedComparedTo(
            available(versionCode = 5, signature = KEY_A, store = storeA, libVersion = 1.6),
        ) shouldBe true
    }

    private fun installed(
        versionCode: Long,
        signature: String,
        libVersion: Double = 1.4,
    ) = Extension.Installed(
        name = "MangaDex",
        pkgName = pkg,
        versionName = "$libVersion.$versionCode",
        versionCode = versionCode,
        libVersion = libVersion,
        lang = "all",
        isNsfw = false,
        signatureHash = signature,
        pkgFactory = null,
        sources = emptyList(),
        icon = null,
        isShared = true,
    )

    private fun available(
        versionCode: Long,
        signature: String,
        store: ExtensionStore,
        libVersion: Double = 1.4,
        pkgName: String = pkg,
    ) = Extension.Available(
        name = "MangaDex",
        pkgName = pkgName,
        versionName = "$libVersion.$versionCode",
        versionCode = versionCode,
        libVersion = libVersion,
        lang = "all",
        isNsfw = false,
        signatureHash = signature,
        storeName = store.name,
        sources = emptyList(),
        apkUrl = "${store.indexUrl}/$pkgName.apk",
        iconUrl = "",
        store = store,
    )

    private fun store(name: String, signingKey: String) = ExtensionStore(
        indexUrl = "https://$name.example/repo.json",
        name = name,
        badgeLabel = name,
        signingKey = signingKey,
        contact = ExtensionStore.Contact(website = "", discord = null),
        isLegacy = true,
        extensionListUrl = null,
    )

    private val storeA = store("store-a", KEY_A)
    private val storeC = store("store-c", KEY_A)
    private val storeB = store("store-b", KEY_B)

    companion object {
        private const val KEY_A = "cbec121a"
        private const val KEY_B = "9add655a"
    }
}
