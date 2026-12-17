package zoukan.desktop.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import xyz.nulldev.androidcompat.util.NoFollowDelete
import xyz.nulldev.androidcompat.util.rethrowIfFatal
import zoukan.desktop.DataFolderLocation
import zoukan.desktop.Platform
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.app.AppVersion
import zoukan.desktop.app.Version
import zoukan.desktop.download.SafeDelete
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/**
 * Manages staged, active, and rollback hot-update artifacts under [dir]:
 * - `state.json`: active, previous, pending, trial, and failed versions
 * - `jars/<sha256>.jar`: content-addressed verified JAR cache
 * - `versions/<version>/<manifestName>` (+ `.sig`): verified manifests
 * - `staging/`: temporary extraction workspace cleaned after every run
 */
class HotUpdateStore(
    val dir: File,
    private val bundledDir: File? = defaultBundledDir(),
    private val platformId: String = Platform.id,
    private val hostVersion: Int = AppVersion.hostVersion,
    private val releaseSignature: ReleaseSignature = ReleaseSignature.builtIn(),
) {
    private val jvmLock: Any = jvmLockFor(dir)

    private val stateFile: File get() = File(dir, STATE_FILE)
    private val jarsDir: File get() = File(dir, JARS_DIR)
    private val versionsDir: File get() = File(dir, VERSIONS_DIR)
    private val stagingDir: File get() = File(dir, STAGING_DIR)
    private val stagingJarsDir: File get() = File(stagingDir, JARS_DIR)

    /** Reads `state.json` if present and valid, or returns `null` when absent or corrupt. */
    fun readStateOrNull(): HotUpdateState? = withStoreLock(createDir = false) {
        if (!Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        ensureSafeDir(dir, create = false)
        val path = stateFile.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
        readStateRecoveringCorruptLocked()
    }

    /** Returns the currently staged pending version if `state.json` lists a valid one, else null. */
    fun readPendingVersion(): Version? {
        val state = readStateOrNull() ?: return null
        val pending = state.pendingVersion ?: return null
        if (state.pendingManifestName == null) return null
        return Version.parse(pending)
    }

    /**
     * Downloads, verifies, and stages the hot update for [release].
     *
     * Verifies the manifest's GitHub SHA-256 and Ed25519 `.sig` before parsing it, reuses matching
     * SHA-256 JARs already in `jars/` or [bundledDir], downloads only missing archives, verifies
     * their signatures and every extracted JAR, and commits `versions/<version>/` and `state.json`
     * atomically only after everything passes.
     */
    suspend fun stage(
        checker: UpdateChecker,
        release: UpdateChecker.Release,
        currentVersion: Version = AppVersion.version,
        progress: (Long, Long) -> Unit = { _, _ -> },
    ): Version {
        val hotUpdate = release.hotUpdate
            ?: throw IOException("Release ${release.version} has no hot-update assets")
        if (release.version <= currentVersion) {
            throw IOException("Release ${release.version} is not newer than $currentVersion")
        }
        validateAssetNames(hotUpdate)
        if (hotUpdate.manifest.sha256 == null) {
            throw IOException("GitHub lists no checksum for ${hotUpdate.manifest.name}; get it from the release page instead")
        }
        if (hotUpdate.manifest.size > MAX_MANIFEST_BYTES) {
            throw IOException("Hot-update manifest ${hotUpdate.manifest.name} exceeds $MAX_MANIFEST_BYTES bytes")
        }

        val initialState = withContext(Dispatchers.IO) {
            withStoreLock(createDir = true) {
                prepareStoreLayout()
                readStateRecoveringCorruptLocked().also { state ->
                    if (release.version.toString() in state.failedVersions) {
                        throw IOException("Zoukan ${release.version} previously failed to start and was rolled back")
                    }
                }
            }
        }
        val token = checker.readTokenOrNull()

        var cleanStaging = false
        try {
            withContext(Dispatchers.IO) {
                val stagingPath = stagingDir.toPath()
                rejectIfLink(stagingPath)
                if (Files.exists(stagingPath, LinkOption.NOFOLLOW_LINKS)) {
                    SafeDelete.deleteTreeNoFollow(stagingPath)
                }
                if (!stagingDir.mkdirs() && !Files.isDirectory(stagingPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Could not create staging directory ${stagingDir.path}")
                }
                rejectIfLink(stagingPath)
                if (!stagingJarsDir.mkdirs() && !Files.isDirectory(stagingJarsDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Could not create staging jars directory ${stagingJarsDir.path}")
                }
                rejectIfLink(stagingJarsDir.toPath())
                cleanStaging = true
            }

            // 1. Fetch and verify the manifest before trusting any content inside it
            val manifestBytes = checker.downloadBytesWithToken(hotUpdate.manifest, MAX_MANIFEST_BYTES, token)
            val stagingManifest = File(stagingDir, hotUpdate.manifest.name)
            withContext(Dispatchers.IO) {
                rejectIfLink(stagingManifest.toPath())
                stagingManifest.writeBytes(manifestBytes)
            }
            val manifestSig = try {
                checker.downloadSignatureWithToken(hotUpdate.manifest, stagingDir, token)
            } catch (e: IOException) {
                throw IOException("The manifest signature could not be downloaded: ${e.message}", e)
            }
            (releaseSignature.verify(stagingManifest, manifestSig) as? InstallerSignature.Verdict.Rejected)?.let {
                throw IOException(it.reason)
            }

            val manifest = try {
                hotUpdateJson.decodeFromString<HotUpdateManifest>(manifestBytes.decodeToString())
            } catch (e: IllegalArgumentException) {
                throw IOException("Invalid hot-update manifest: ${e.message}", e)
            }
            manifest.validate(
                expectedVersion = release.version,
                expectedPlatform = platformId,
                maxHostVersion = hostVersion,
            )
            if (manifest.version in initialState.failedVersions) {
                throw IOException("Zoukan ${manifest.version} previously failed to start and was rolled back")
            }
            if (manifest.appArchive != hotUpdate.appArchive.name) {
                throw IOException("Manifest appArchive \"${manifest.appArchive}\" does not match \"${hotUpdate.appArchive.name}\"")
            }
            if (manifest.depsArchive != null && hotUpdate.depsArchive != null && manifest.depsArchive != hotUpdate.depsArchive.name) {
                throw IOException("Manifest depsArchive \"${manifest.depsArchive}\" does not match \"${hotUpdate.depsArchive.name}\"")
            }

            // 2. Determine which JARs are missing after checking jars/ and bundledDir/
            val missing = withContext(Dispatchers.IO) { findMissingJars(manifest) }
            val missingApp = missing.filter { it.archive == HotUpdateManifest.ARCHIVE_APP }
            val missingDeps = missing.filter { it.archive == HotUpdateManifest.ARCHIVE_DEPS }
            val depsAsset = if (missingDeps.isNotEmpty()) {
                hotUpdate.depsArchive
                    ?: throw IOException("Release ${release.version} is missing deps archive for ${missingDeps.first().name}")
            } else {
                null
            }

            val totalBytes = (if (missingApp.isNotEmpty()) hotUpdate.appArchive.size else 0L) +
                (if (missingDeps.isNotEmpty()) depsAsset?.size ?: 0L else 0L)
            if (totalBytes == 0L) {
                progress(0L, 0L)
            }

            // 3. Download, verify, and extract only the archives that contain missing JARs into staging/jars
            var completedBytes = 0L
            if (missingApp.isNotEmpty()) {
                downloadAndExtractArchive(
                    checker = checker,
                    token = token,
                    archiveAsset = hotUpdate.appArchive,
                    archiveKind = HotUpdateManifest.ARCHIVE_APP,
                    manifest = manifest,
                    neededJars = missingApp,
                ) { read, archiveTotal ->
                    progress(completedBytes + read, if (totalBytes > 0L) totalBytes else archiveTotal)
                }
                completedBytes += hotUpdate.appArchive.size
            }
            if (missingDeps.isNotEmpty() && depsAsset != null) {
                downloadAndExtractArchive(
                    checker = checker,
                    token = token,
                    archiveAsset = depsAsset,
                    archiveKind = HotUpdateManifest.ARCHIVE_DEPS,
                    manifest = manifest,
                    neededJars = missingDeps,
                ) { read, archiveTotal ->
                    progress(completedBytes + read, if (totalBytes > 0L) totalBytes else archiveTotal)
                }
            }

            // 4. Inside the store lock, move staged JARs into jars/, verify every JAR, and commit manifest + state.json
            withContext(Dispatchers.IO) {
                withStoreLock(createDir = true) {
                    prepareStoreLayout()
                    commitStagedJars(missing)
                    verifyAllJarsPresent(manifest)
                    val latestState = readStateRecoveringCorruptLocked()
                    if (manifest.version in latestState.failedVersions || release.version.toString() in latestState.failedVersions) {
                        throw IOException("Zoukan ${manifest.version} previously failed to start and was rolled back")
                    }
                    commitManifest(manifest.version, hotUpdate.manifest.name, stagingManifest, manifestSig)
                    writeStateLocked(
                        latestState.copy(
                            pendingVersion = manifest.version,
                            pendingManifestName = hotUpdate.manifest.name,
                        ),
                    )
                }
            }
            return release.version
        } finally {
            if (cleanStaging) {
                runCatching { SafeDelete.deleteTreeNoFollow(stagingDir.toPath()) }
            }
        }
    }

    /**
     * Re-reads `state.json` and verifies the pending update for [expectedVersion] (signature,
     * manifest fields, and SHA-256 of every JAR in `jars/` or [bundledDir]). If anything is missing
     * or tampered, clears `pendingVersion` in `state.json` and throws [IOException].
     */
    fun verifyPendingForRestart(expectedVersion: Version) = withStoreLock(createDir = false) {
        ensureSafeDir(dir, create = false)
        ensureSafeDir(jarsDir, create = false)
        ensureSafeDir(versionsDir, create = false)

        val state = readExistingState()
        val pendingVersion = state.pendingVersion
        val pendingManifestName = state.pendingManifestName
        if (pendingVersion == null || Version.parse(pendingVersion) != expectedVersion) {
            throw IOException("No staged hot update is pending for Zoukan $expectedVersion")
        }

        try {
            if (!HotUpdateManifest.isSafeVersion(pendingVersion) ||
                pendingManifestName == null ||
                !HotUpdateManifest.isSafeAssetName(pendingManifestName)
            ) {
                throw IOException("Invalid pending hot-update metadata in state.json")
            }
            if (pendingVersion in state.failedVersions || expectedVersion.toString() in state.failedVersions) {
                throw IOException("Zoukan $expectedVersion previously failed to start")
            }

            val versionDir = File(versionsDir, pendingVersion)
            ensureSafeDir(versionDir, create = false)

            val manifestFile = File(versionDir, pendingManifestName)
            ensureSafeRegularFile(manifestFile)
            if (manifestFile.length() > MAX_MANIFEST_BYTES) {
                throw IOException("Pending manifest $pendingManifestName is too large")
            }
            val sigFile = File(versionDir, "$pendingManifestName.sig").also { sig ->
                if (Files.exists(sig.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    ensureSafeRegularFile(sig)
                }
            }
            (releaseSignature.verify(manifestFile, sigFile.takeIf { it.exists() }) as? InstallerSignature.Verdict.Rejected)?.let {
                throw IOException(it.reason)
            }

            val manifest = try {
                hotUpdateJson.decodeFromString<HotUpdateManifest>(manifestFile.readText(Charsets.UTF_8))
            } catch (e: IllegalArgumentException) {
                throw IOException("Pending manifest $pendingManifestName could not be parsed", e)
            }
            manifest.validate(
                expectedVersion = expectedVersion,
                expectedPlatform = platformId,
                maxHostVersion = hostVersion,
            )
            verifyAllJarsPresent(manifest)
        } catch (e: Throwable) {
            e.rethrowIfFatal()
            runCatching {
                writeStateLocked(state.copy(pendingVersion = null, pendingManifestName = null))
            }
            throw (e as? IOException ?: IOException(e.message ?: "Pending update verification failed", e))
        }
    }

    /**
     * Promotes a matching trial hot update to active and prunes unreferenced `versions/` and
     * `jars/` entries without ever following symlinks. No-ops cleanly when `state.json` is absent.
     */
    fun confirmBootSuccess(
        trialVersionProp: String? = System.getProperty(TRIAL_VERSION_PROPERTY),
        bootedVersion: Version = AppVersion.version,
    ) {
        withStoreLock(createDir = false) {
            if (!Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) return
            ensureSafeDir(dir, create = false)
            if (!Files.exists(stateFile.toPath(), LinkOption.NOFOLLOW_LINKS)) return

            var state = readStateRecoveringCorruptLocked()
            val trial = state.trialVersion
            if (trial != null) {
                val matchesBoot = if (!trialVersionProp.isNullOrBlank()) {
                    trialVersionProp == trial || (Version.parse(trialVersionProp) != null && Version.parse(trialVersionProp) == Version.parse(trial))
                } else {
                    Version.parse(trial) == bootedVersion
                }
                if (matchesBoot) {
                    state = state.copy(
                        activeVersion = state.trialVersion,
                        activeManifestName = state.trialManifestName,
                        trialVersion = null,
                        trialManifestName = null,
                        trialFailures = 0,
                    )
                    writeStateLocked(state)
                }
            }
            pruneUnused(state)
        }
    }

    private suspend fun downloadAndExtractArchive(
        checker: UpdateChecker,
        token: String?,
        archiveAsset: UpdateChecker.Asset,
        archiveKind: String,
        manifest: HotUpdateManifest,
        neededJars: List<JarEntry>,
        progress: (Long, Long) -> Unit,
    ) {
        if (archiveAsset.sha256 == null) {
            throw IOException("GitHub lists no checksum for ${archiveAsset.name}; get it from the release page instead")
        }
        val archiveFile = checker.downloadWithToken(archiveAsset, stagingDir, token, progress)
        val archiveSig = try {
            checker.downloadSignatureWithToken(archiveAsset, stagingDir, token)
        } catch (e: IOException) {
            throw IOException("The archive signature for ${archiveAsset.name} could not be downloaded: ${e.message}", e)
        }
        (releaseSignature.verify(archiveFile, archiveSig) as? InstallerSignature.Verdict.Rejected)?.let {
            throw IOException(it.reason)
        }
        withContext(Dispatchers.IO) {
            extractArchive(archiveFile, archiveAsset.name, archiveKind, manifest, neededJars)
            Files.deleteIfExists(archiveFile.toPath())
            archiveSig?.let { Files.deleteIfExists(it.toPath()) }
        }
    }

    private fun extractArchive(
        archiveFile: File,
        archiveName: String,
        archiveKind: String,
        manifest: HotUpdateManifest,
        neededJars: List<JarEntry>,
    ) {
        val manifestEntries = manifest.jars.filter { it.archive == archiveKind }.associateBy { it.name }
        val neededByName = neededJars.associateBy { it.name }
        val seen = HashSet<String>()
        var totalUncompressed = 0L

        ZipInputStream(archiveFile.inputStream().buffered()).use { zip ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory || "/" in name || "\\" in name || ".." in name) {
                    throw IOException("Unsafe ZIP entry \"$name\" in $archiveName")
                }
                if (!seen.add(name)) {
                    throw IOException("Duplicate ZIP entry \"$name\" in $archiveName")
                }
                if (name !in manifestEntries) {
                    throw IOException("Unexpected ZIP entry \"$name\" in $archiveName")
                }
                val spec = neededByName[name]
                if (spec == null) {
                    zip.closeEntry()
                    continue
                }

                val stagingJar = File(stagingDir, "${spec.sha256}.jar.part")
                rejectIfLink(stagingJar.toPath())
                val digest = MessageDigest.getInstance("SHA-256")
                var entryBytes = 0L
                stagingJar.outputStream().use { out ->
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        entryBytes += n
                        totalUncompressed += n
                        if (entryBytes > MAX_JAR_ENTRY_BYTES) {
                            throw IOException("JAR \"$name\" exceeds maximum allowed size ($MAX_JAR_ENTRY_BYTES bytes)")
                        }
                        if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            throw IOException("Archive $archiveName exceeds maximum uncompressed size ($MAX_TOTAL_UNCOMPRESSED_BYTES bytes)")
                        }
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                    }
                }
                zip.closeEntry()

                if (entryBytes != spec.size) {
                    throw IOException("Extracted \"$name\" size $entryBytes does not match manifest ${spec.size}")
                }
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                if (sha != spec.sha256) {
                    throw IOException("Extracted \"$name\" SHA-256 does not match manifest")
                }

                val stagedJar = File(stagingJarsDir, "${spec.sha256}.jar")
                rejectIfLink(stagedJar.toPath())
                moveAtomicallyOrReplace(stagingJar.toPath(), stagedJar.toPath())
            }
        }

        val missing = neededByName.keys - seen
        if (missing.isNotEmpty()) {
            throw IOException("Archive $archiveName is missing required JARs: ${missing.sorted().joinToString()}")
        }
    }

    private fun commitStagedJars(neededJars: List<JarEntry>) {
        for (spec in neededJars) {
            val stagedJar = File(stagingJarsDir, "${spec.sha256}.jar")
            if (!Files.exists(stagedJar.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            rejectIfLink(stagedJar.toPath())
            val targetJar = File(jarsDir, "${spec.sha256}.jar")
            rejectIfLink(targetJar.toPath())
            if (!isCachedJarValid(targetJar, spec)) {
                moveAtomicallyOrReplace(stagedJar.toPath(), targetJar.toPath())
            } else {
                Files.deleteIfExists(stagedJar.toPath())
            }
        }
    }

    private fun findMissingJars(manifest: HotUpdateManifest): List<JarEntry> =
        manifest.jars.filterNot { isJarAvailable(it) }

    private fun verifyAllJarsPresent(manifest: HotUpdateManifest) {
        for (jar in manifest.jars) {
            val cached = File(jarsDir, "${jar.sha256}.jar")
            if (Files.exists(cached.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                rejectIfLink(cached.toPath())
                if (!Files.isRegularFile(cached.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                    cached.length() != jar.size ||
                    sha256Hex(cached) != jar.sha256
                ) {
                    throw IOException("Cached JAR ${cached.name} for ${jar.name} failed integrity verification")
                }
                continue
            }
            if (!isBundledJarValid(jar)) {
                throw IOException("Required JAR ${jar.name} (${jar.sha256}) is missing or failed integrity verification")
            }
        }
    }

    private fun isJarAvailable(jar: JarEntry): Boolean {
        val cached = File(jarsDir, "${jar.sha256}.jar")
        if (isCachedJarValid(cached, jar)) return true
        return isBundledJarValid(jar)
    }

    private fun isCachedJarValid(cached: File, jar: JarEntry): Boolean {
        val path = cached.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false
        rejectIfLink(path)
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
            cached.length() == jar.size &&
            sha256Hex(cached) == jar.sha256
    }

    private fun isBundledJarValid(jar: JarEntry): Boolean {
        val base = bundledDir ?: return false
        val basePath = base.toPath()
        if (!Files.exists(basePath, LinkOption.NOFOLLOW_LINKS) || NoFollowDelete.isLink(basePath)) return false
        if (!Files.isDirectory(basePath, LinkOption.NOFOLLOW_LINKS)) return false
        val bundled = File(base, jar.name)
        val path = bundled.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS) || NoFollowDelete.isLink(path)) return false
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
            bundled.length() == jar.size &&
            sha256Hex(bundled) == jar.sha256
    }

    private fun commitManifest(version: String, manifestName: String, stagingManifest: File, manifestSig: File?) {
        val versionDir = File(versionsDir, version)
        ensureSafeDir(versionDir, create = true)
        val destManifest = File(versionDir, manifestName)
        rejectIfLink(destManifest.toPath())
        moveAtomicallyOrReplace(stagingManifest.toPath(), destManifest.toPath())
        if (manifestSig != null) {
            val destSig = File(versionDir, "$manifestName.sig")
            rejectIfLink(destSig.toPath())
            moveAtomicallyOrReplace(manifestSig.toPath(), destSig.toPath())
        }
    }

    private fun pruneUnused(state: HotUpdateState) {
        val referencedVersions = listOfNotNull(
            state.activeVersion,
            state.previousVersion,
            state.pendingVersion,
            state.trialVersion,
        ).toSet()
        val manifestSpecs = listOf(
            state.activeVersion to state.activeManifestName,
            state.previousVersion to state.previousManifestName,
            state.pendingVersion to state.pendingManifestName,
            state.trialVersion to state.trialManifestName,
        )

        var allManifestsReadable = true
        val referencedJars = HashSet<String>()
        for ((version, name) in manifestSpecs) {
            if (version == null && name == null) continue
            if (version == null || name == null || !HotUpdateManifest.isSafeVersion(version) || !HotUpdateManifest.isSafeAssetName(name)) {
                allManifestsReadable = false
                continue
            }
            val versionDir = File(versionsDir, version)
            val manifestFile = File(versionDir, name)
            val vPath = versionDir.toPath()
            val mPath = manifestFile.toPath()
            if (NoFollowDelete.isLink(vPath) || NoFollowDelete.isLink(mPath) || !Files.isRegularFile(mPath, LinkOption.NOFOLLOW_LINKS)) {
                allManifestsReadable = false
                continue
            }
            val parsed = runCatching {
                if (manifestFile.length() > MAX_MANIFEST_BYTES) error("Manifest too large")
                hotUpdateJson.decodeFromString<HotUpdateManifest>(manifestFile.readText(Charsets.UTF_8))
            }.getOrNull()
            if (parsed == null) {
                allManifestsReadable = false
            } else {
                parsed.jars.forEach { referencedJars += it.sha256 }
            }
        }

        if (Files.exists(versionsDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            rejectIfLink(versionsDir.toPath())
            if (Files.isDirectory(versionsDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                versionsDir.listFiles().orEmpty().forEach { child ->
                    if (child.name !in referencedVersions) {
                        SafeDelete.deleteTreeNoFollow(child.toPath())
                    }
                }
            }
        }

        if (allManifestsReadable && Files.exists(jarsDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            rejectIfLink(jarsDir.toPath())
            if (Files.isDirectory(jarsDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                jarsDir.listFiles().orEmpty().forEach { child ->
                    val path = child.toPath()
                    if (NoFollowDelete.isLink(path)) {
                        SafeDelete.deleteTreeNoFollow(path)
                    } else if (child.name.endsWith(".jar")) {
                        val sha = child.name.removeSuffix(".jar")
                        if (sha !in referencedJars) {
                            SafeDelete.deleteTreeNoFollow(path)
                        }
                    }
                }
            }
        }
    }

    private fun prepareStoreLayout() {
        ensureSafeDir(dir, create = true)
        if (Files.exists(stateFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            ensureSafeRegularFile(stateFile)
        }
        if (Files.exists(jarsDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            ensureSafeDir(jarsDir, create = false)
        }
        if (Files.exists(versionsDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            ensureSafeDir(versionsDir, create = false)
        }
        ensureSafeDir(jarsDir, create = true)
        ensureSafeDir(versionsDir, create = true)
    }

    private fun readStateRecoveringCorruptLocked(): HotUpdateState {
        val path = stateFile.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return HotUpdateState()
        ensureSafeRegularFile(stateFile)
        if (stateFile.length() > MAX_STATE_BYTES) {
            logcat(LogPriority.WARN) { "Ignoring oversized ${stateFile.path} (${stateFile.length()} bytes); resetting hot-update state" }
            return HotUpdateState()
        }
        return try {
            hotUpdateJson.decodeFromString<HotUpdateState>(stateFile.readText(Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            logcat(LogPriority.WARN, e) { "Ignoring corrupt ${stateFile.path}; resetting hot-update state" }
            HotUpdateState()
        }
    }

    private fun readExistingState(): HotUpdateState {
        ensureSafeRegularFile(stateFile)
        if (stateFile.length() > MAX_STATE_BYTES) {
            throw IOException("${stateFile.path} exceeds $MAX_STATE_BYTES bytes")
        }
        return try {
            hotUpdateJson.decodeFromString<HotUpdateState>(stateFile.readText(Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            throw IOException("Could not parse ${stateFile.path}: ${e.message}", e)
        }
    }

    private inline fun <T> withStoreLock(createDir: Boolean = false, block: () -> T): T = synchronized(jvmLock) {
        val dirPath = dir.toPath()
        if (createDir) {
            ensureSafeDir(dir, create = true)
        } else {
            if (!Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) {
                return block()
            }
            ensureSafeDir(dir, create = false)
        }
        val lockFile = File(dir, LOCK_FILE)
        val lockPath = lockFile.toPath()
        rejectIfLink(lockPath)
        if (Files.isDirectory(lockPath, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Hot-update lock path ${lockFile.path} is a directory")
        }
        RandomAccessFile(lockFile, "rw").channel.use { channel ->
            val lock = try {
                channel.lock()
            } catch (e: OverlappingFileLockException) {
                throw IOException("Hot-update store lock is already held by another handle in this JVM", e)
            }
            lock.use {
                return block()
            }
        }
    }

    private fun writeStateLocked(state: HotUpdateState) {
        ensureSafeDir(dir, create = true)
        val path = stateFile.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            rejectIfLink(path)
        }
        val tmp = Files.createTempFile(dir.toPath(), "state.json.", ".tmp")
        try {
            Files.writeString(tmp, hotUpdateJson.encodeToString(HotUpdateState.serializer(), state), Charsets.UTF_8)
            moveAtomicallyOrReplace(tmp, path)
        } catch (e: Throwable) {
            e.rethrowIfFatal()
            runCatching { Files.deleteIfExists(tmp) }
            throw e
        }
    }

    private fun validateAssetNames(hotUpdate: UpdateChecker.HotUpdateAssets) {
        if (!HotUpdateManifest.isSafeAssetName(hotUpdate.manifest.name)) {
            throw IOException("Invalid manifest asset name: ${hotUpdate.manifest.name}")
        }
        if (!HotUpdateManifest.isSafeAssetName(hotUpdate.appArchive.name)) {
            throw IOException("Invalid app archive asset name: ${hotUpdate.appArchive.name}")
        }
        hotUpdate.depsArchive?.let {
            if (!HotUpdateManifest.isSafeAssetName(it.name)) {
                throw IOException("Invalid deps archive asset name: ${it.name}")
            }
        }
    }

    private fun ensureSafeDir(file: File, create: Boolean) {
        val path = file.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            rejectIfLink(path)
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("${file.path} is not a directory")
            }
        } else if (create) {
            if (!file.mkdirs() && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Could not create directory ${file.path}")
            }
            rejectIfLink(path)
        } else {
            throw IOException("Directory does not exist: ${file.path}")
        }
    }

    private fun ensureSafeRegularFile(file: File) {
        val path = file.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("File does not exist: ${file.path}")
        }
        rejectIfLink(path)
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("${file.path} is not a regular file")
        }
    }

    private fun rejectIfLink(path: Path) {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && NoFollowDelete.isLink(path)) {
            throw IOException("Refusing to follow symbolic link or reparse point: $path")
        }
    }

    private fun moveAtomicallyOrReplace(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val STATE_FILE = "state.json"
        private const val LOCK_FILE = ".lock"
        const val JARS_DIR = "jars"
        const val VERSIONS_DIR = "versions"
        const val STAGING_DIR = "staging"
        const val HOT_UPDATE_DIR_PROPERTY = "zoukan.hotUpdateDir"
        const val LAUNCHER_HOT_UPDATE_DIR_PROPERTY = "zoukan.hotUpdate.dir"
        const val TRIAL_VERSION_PROPERTY = "zoukan.hotUpdate.trialVersion"

        private val jvmLocks = ConcurrentHashMap<String, Any>()

        private fun jvmLockFor(dir: File): Any {
            val key = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            return jvmLocks.computeIfAbsent(key) { Any() }
        }

        const val MAX_MANIFEST_BYTES = 4L * 1024L * 1024L
        private const val MAX_STATE_BYTES = 1L * 1024L * 1024L
        const val MAX_JAR_ENTRY_BYTES = 128L * 1024L * 1024L
        const val MAX_TOTAL_UNCOMPRESSED_BYTES = 512L * 1024L * 1024L

        fun resolveDefaultHotUpdatesDir(): File? {
            val override = System.getProperty(HOT_UPDATE_DIR_PROPERTY)?.takeIf { it.isNotBlank() }
                ?: System.getProperty(LAUNCHER_HOT_UPDATE_DIR_PROPERTY)?.takeIf { it.isNotBlank() }
            if (override != null) return File(override).absoluteFile
            return runCatching { ZoukanDirs.default().hotUpdates }.getOrNull()
        }

        internal fun defaultBundledDir(
            platform: Platform = Platform.current,
            packaged: Boolean = System.getProperty("zoukan.packaged") == "true",
            bundledDirProp: String? = System.getProperty("zoukan.bundledDir") ?: System.getProperty("zoukan.bundledAppDir"),
            appPath: String? = DataFolderLocation.currentAppPath(),
        ): File? {
            bundledDirProp?.takeIf { it.isNotBlank() }?.let { return File(it).absoluteFile }
            if (!packaged || appPath.isNullOrBlank()) return null
            val exe = File(appPath).absoluteFile
            val candidates = when (platform) {
                Platform.WINDOWS -> listOfNotNull(
                    exe.parentFile?.let { File(it, "bundled") },
                    exe.parentFile?.let { File(it, "app") },
                )
                Platform.MACOS -> generateSequence(exe) { it.parentFile }
                    .firstOrNull { it.name.endsWith(".app") }
                    ?.let { listOf(File(it, "Contents/bundled"), File(it, "Contents/app")) }
                    .orEmpty()
                Platform.LINUX ->
                    exe.parentFile
                        ?.let { if (it.name == "bin") it.parentFile else it }
                        ?.let { listOf(File(it, "lib/bundled"), File(it, "lib/app")) }
                        .orEmpty()
            }
            return candidates.firstOrNull {
                Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) && !NoFollowDelete.isLink(it.toPath())
            }
        }

        /**
         * Safely confirms a trial hot-update boot and prunes obsolete versions/JARs when packaged.
         * Never throws or crashes startup.
         */
        fun confirmBootSuccess(
            hotUpdatesDir: File? = resolveDefaultHotUpdatesDir(),
            packaged: Boolean = System.getProperty("zoukan.packaged") == "true",
            bootedVersion: Version = AppVersion.version,
            trialVersionProp: String? = System.getProperty(TRIAL_VERSION_PROPERTY),
            bundledDir: File? = defaultBundledDir(),
            platformId: String = Platform.id,
            hostVersion: Int = AppVersion.hostVersion,
            releaseSignature: ReleaseSignature = ReleaseSignature.builtIn(),
        ) {
            if (!packaged || hotUpdatesDir == null) return
            try {
                val path = hotUpdatesDir.toPath()
                if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
                if (NoFollowDelete.isLink(path)) {
                    logcat(LogPriority.WARN) { "Hot-update directory ${hotUpdatesDir.path} is a link; skipping boot confirmation" }
                    return
                }
                HotUpdateStore(
                    dir = hotUpdatesDir,
                    bundledDir = bundledDir,
                    platformId = platformId,
                    hostVersion = hostVersion,
                    releaseSignature = releaseSignature,
                ).confirmBootSuccess(
                    trialVersionProp = trialVersionProp,
                    bootedVersion = bootedVersion,
                )
            } catch (e: Throwable) {
                e.rethrowIfFatal()
                logcat(LogPriority.WARN, e) { "Could not confirm hot-update boot success" }
            }
        }
    }
}
