package mihon.domain.extension.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

@Execution(ExecutionMode.CONCURRENT)
class ExtensionStoreTest {

    @Test
    fun `Label prefers the badge label over the name`() {
        store(STORE_A_URL, KEY_A, name = "StoreA", badgeLabel = "SA").label shouldBe "SA"
        store(STORE_A_URL, KEY_A, name = "StoreA", badgeLabel = " ").label shouldBe "StoreA"
    }

    @Test
    fun `Refresh keeping the signing key is accepted`() {
        val saved = store(STORE_A_URL, KEY_A)
        val fetched = store(STORE_A_URL, KEY_A, name = "Renamed")

        saved.canBeRefreshedTo(fetched, listOf(saved)) shouldBe true
    }

    @Test
    fun `Refresh moving to a new URL with the same signing key is accepted`() {
        val saved = store(STORE_B_LEGACY_URL, KEY_B)
        val fetched = store(STORE_B_V2_URL, KEY_B)

        saved.canBeRefreshedTo(fetched, listOf(saved)) shouldBe true
    }

    @Test
    fun `Refresh to a store signed by another key is refused`() {
        // e.g. a repo.json whose index_v2 now points to another store's index
        val saved = store(STORE_A_URL, KEY_A)
        val fetched = store(STORE_B_V2_URL, KEY_B)

        saved.canBeRefreshedTo(fetched, listOf(saved)) shouldBe false
    }

    @Test
    fun `Store migrated without a signing key takes the fetched one`() {
        val saved = store(STORE_A_URL, NO_SIGNING_KEY)
        val fetched = store(STORE_A_URL, KEY_A)

        saved.canBeRefreshedTo(fetched, listOf(saved)) shouldBe true
    }

    @Test
    fun `Refresh moving onto another saved store with another signing key is refused`() {
        val saved = store(STORE_A_URL, NO_SIGNING_KEY)
        val other = store(STORE_B_V2_URL, KEY_B)
        val fetched = store(STORE_B_V2_URL, KEY_A)

        saved.canBeRefreshedTo(fetched, listOf(saved, other)) shouldBe false
    }

    @Test
    fun `Refresh moving onto another saved store with the same signing key is accepted`() {
        val saved = store(STORE_B_LEGACY_URL, KEY_B)
        val other = store(STORE_B_V2_URL, KEY_B)
        val fetched = store(STORE_B_V2_URL, KEY_B)

        saved.canBeRefreshedTo(fetched, listOf(saved, other)) shouldBe true
        saved.canBeRefreshedTo(fetched, listOf(saved, store(STORE_B_V2_URL, NO_SIGNING_KEY))) shouldBe true
    }

    @Test
    fun `Renamed store URLs are remapped`() {
        val disabled = setOf(STORE_B_LEGACY_URL, STORE_A_URL)

        disabled.remapIndexUrls(mapOf(STORE_B_LEGACY_URL to STORE_B_V2_URL)) shouldBe
            setOf(STORE_B_V2_URL, STORE_A_URL)
    }

    @Test
    fun `Chained renames are followed and cycles stop`() {
        setOf("a").remapIndexUrls(mapOf("a" to "b", "b" to "c")) shouldBe setOf("c")
        setOf("a").remapIndexUrls(mapOf("a" to "b", "b" to "a")) shouldBe setOf("b")
    }

    @Test
    fun `Nothing renamed keeps the URLs`() {
        val disabled = setOf(STORE_A_URL)

        disabled.remapIndexUrls(emptyMap()) shouldBe disabled
    }

    @Test
    fun `GitHub owner is parsed from GitHub-hosted index URLs`() {
        store(STORE_A_URL, KEY_A).githubOwner shouldBe "owner-a"
        store(STORE_B_LEGACY_URL, KEY_B).githubOwner shouldBe "owner-b"
        store(STORE_B_V2_URL, KEY_B).githubOwner shouldBe "owner-b"
        store("https://github.com/some-org/repo/blob/main/index.min.json", "k").githubOwner shouldBe "some-org"
        store("https://Komikku-App.github.io/extensions/index.min.json", "k").githubOwner shouldBe "Komikku-App"
        store("https://komikku-app.github.io", "k").githubOwner shouldBe "komikku-app"
    }

    @Test
    fun `GitHub owner is null for other hosts and malformed URLs`() {
        store("https://example.com/owner-a/manga-repo/repo", "k").githubOwner shouldBe null
        store("https://raw.githubusercontent.com.evil.com/owner-a/repo/x", "k").githubOwner shouldBe null
        store("https://evil.com/https://raw.githubusercontent.com/owner-a/repo/x", "k").githubOwner shouldBe null
        store("http://raw.githubusercontent.com/owner-a/manga-repo/repo", "k").githubOwner shouldBe null
        store("https://raw.githubusercontent.com/owner-a", "k").githubOwner shouldBe null
        store("https://raw.githubusercontent.com/bad.name/repo/x", "k").githubOwner shouldBe null
        store("https://github.com/owner-b/extensions", "k").githubOwner shouldBe null
        store("https://a.b.github.io/x", "k").githubOwner shouldBe null
        store("NO_URL", NO_SIGNING_KEY).githubOwner shouldBe null
    }

    @Test
    fun `GitHub avatar URL points to the owner's avatar`() {
        store(STORE_A_URL, KEY_A).githubAvatarUrl shouldBe "https://github.com/owner-a.png?size=144"
        store("https://example.com/index.min.json", "k").githubAvatarUrl shouldBe null
    }

    private fun store(
        indexUrl: String,
        signingKey: String,
        name: String = "Store",
        badgeLabel: String = name,
    ) = ExtensionStore(
        indexUrl = indexUrl,
        name = name,
        badgeLabel = badgeLabel,
        signingKey = signingKey,
        contact = ExtensionStore.Contact(website = "", discord = null),
        isLegacy = false,
        extensionListUrl = null,
    )

    companion object {
        private const val STORE_A_URL = "https://raw.githubusercontent.com/owner-a/manga-repo/repo/repo.json"
        private const val STORE_B_LEGACY_URL = "https://raw.githubusercontent.com/owner-b/sources/repo/repo.json"
        private const val STORE_B_V2_URL = "https://github.com/owner-b/sources/raw/repo/index.pb"
        private const val KEY_A = "cbec121a"
        private const val KEY_B = "9add655a"
    }
}
