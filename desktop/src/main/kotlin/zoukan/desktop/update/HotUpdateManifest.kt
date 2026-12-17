package zoukan.desktop.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import zoukan.desktop.app.Version
import java.io.IOException

/**
 * Thrown when a hot-update manifest requires a newer native host ([HotUpdateManifest.minHostVersion])
 * than the running installation provides, allowing fallback to a full installer download.
 */
class HostUpgradeRequiredException(message: String) : IOException(message)

/**
 * Signed manifest describing a hot-update release's JAR set for a single platform.
 * Shared schema with the standalone Java bootstrapper launcher (`LauncherMain`).
 */
@Serializable
data class HotUpdateManifest(
    val formatVersion: Int = SUPPORTED_FORMAT_VERSION,
    val version: String,
    val platform: String,
    val minHostVersion: Int = 1,
    val mainClass: String = EXPECTED_MAIN_CLASS,
    val appArchive: String,
    val depsArchive: String? = null,
    val jars: List<JarEntry>,
) {
    /**
     * Validates structural, compatibility, and path-safety invariants against the expected release
     * metadata. Throws [HostUpgradeRequiredException] if [minHostVersion] exceeds [maxHostVersion],
     * or [IOException] for any invalid or unexpected field.
     */
    fun validate(expectedVersion: Version, expectedPlatform: String, maxHostVersion: Int) {
        if (formatVersion != SUPPORTED_FORMAT_VERSION) {
            throw IOException("Unsupported hot-update manifest formatVersion: $formatVersion")
        }
        if (platform != expectedPlatform) {
            throw IOException("Manifest platform \"$platform\" does not match \"$expectedPlatform\"")
        }
        if (minHostVersion < 1) {
            throw IOException("Invalid minHostVersion: $minHostVersion")
        }
        if (minHostVersion > maxHostVersion) {
            throw HostUpgradeRequiredException(
                "Zoukan $expectedVersion requires host version $minHostVersion (this installation is $maxHostVersion)",
            )
        }
        if (!isSafeVersion(version) || Version.parse(version) != expectedVersion) {
            throw IOException("Manifest version \"$version\" does not match expected $expectedVersion")
        }
        if (mainClass != EXPECTED_MAIN_CLASS) {
            throw IOException("Unexpected manifest mainClass: $mainClass")
        }
        if (!isSafeAssetName(appArchive)) {
            throw IOException("Invalid manifest appArchive name: $appArchive")
        }
        if (depsArchive != null && !isSafeAssetName(depsArchive)) {
            throw IOException("Invalid manifest depsArchive name: $depsArchive")
        }
        if (jars.isEmpty()) {
            throw IOException("Manifest contains no jars")
        }
        val seenNames = HashSet<String>(jars.size * 2)
        for (jar in jars) {
            if (!isSafeJarName(jar.name)) {
                throw IOException("Invalid jar name in manifest: ${jar.name}")
            }
            if (!seenNames.add(jar.name)) {
                throw IOException("Duplicate jar name in manifest: ${jar.name}")
            }
            if (!SHA256_HEX.matches(jar.sha256)) {
                throw IOException("Invalid SHA-256 for jar ${jar.name}")
            }
            if (jar.size <= 0L) {
                throw IOException("Invalid size ${jar.size} for jar ${jar.name}")
            }
            if (jar.archive !in VALID_ARCHIVES) {
                throw IOException("Invalid archive \"${jar.archive}\" for jar ${jar.name}")
            }
        }
    }

    companion object {
        const val SUPPORTED_FORMAT_VERSION = 1
        const val EXPECTED_MAIN_CLASS = "zoukan.desktop.MainKt"
        const val ARCHIVE_APP = "app"
        const val ARCHIVE_DEPS = "deps"

        private val VALID_ARCHIVES = setOf(ARCHIVE_APP, ARCHIVE_DEPS)
        private val SAFE_JAR_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9._+-]{0,150}\.jar""")
        private val SAFE_ASSET_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9._+ ()-]{0,150}""")
        private val SAFE_VERSION = Regex("""\d+(?:\.\d+){0,3}""")
        private val SHA256_HEX = Regex("""[0-9a-f]{64}""")

        internal fun isSafeJarName(name: String): Boolean =
            SAFE_JAR_NAME.matches(name) && ".." !in name && "/" !in name && "\\" !in name

        internal fun isSafeAssetName(name: String): Boolean =
            SAFE_ASSET_NAME.matches(name) && ".." !in name && "/" !in name && "\\" !in name

        internal fun isSafeVersion(version: String): Boolean =
            SAFE_VERSION.matches(version) && Version.parse(version) != null

        internal fun isValidSha256(sha256: String): Boolean = SHA256_HEX.matches(sha256)
    }
}

/**
 * One JAR listed in [HotUpdateManifest.jars]. [archive] is `"app"` or `"deps"`.
 */
@Serializable
data class JarEntry(
    val name: String,
    val sha256: String,
    val size: Long,
    val archive: String,
)

/**
 * Persistent state in `<hotUpdates>/state.json`, coordinated between the running app (staging
 * [pendingVersion], confirming [trialVersion]) and the launcher (promoting pending to trial and
 * rolling back on repeated startup crashes).
 */
@Serializable
data class HotUpdateState(
    val activeVersion: String? = null,
    val activeManifestName: String? = null,
    val previousVersion: String? = null,
    val previousManifestName: String? = null,
    val pendingVersion: String? = null,
    val pendingManifestName: String? = null,
    val trialVersion: String? = null,
    val trialManifestName: String? = null,
    val trialFailures: Int = 0,
    val failedVersions: List<String> = emptyList(),
)

internal val hotUpdateJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}
