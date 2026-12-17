package zoukan.desktop.update

import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.update_check_notification_update_available
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.util.rethrowIfFatal
import zoukan.desktop.Platform
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.app.AppVersion
import zoukan.desktop.app.Version
import zoukan.desktop.compat.localized
import zoukan.desktop.download.SafeDelete
import zoukan.desktop.secrets.SecretStore
import zoukan.desktop.tray.Notifications
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.install_zoukan_version_from_about
import zoukan.i18n.desktop.update_ready_notification
import java.io.File
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The update check's state for the UI (Settings > About), the daily automatic check, and
 * installing a downloaded update.
 */
object Updates {
    // The plain client: GitHub gets no source cookies, no cache entries and not the sources' user
    // agent (OkHttp's own instead), and the Cloudflare solver never opens a window for it
    private val gitHubChecker by lazy {
        UpdateChecker(Injekt.get<NetworkHelper>().plainClient, Injekt.get<SecretStore>())
    }

    /**
     * Tests only: a checker for a local fixture release feed in place of GitHub's. Internal, set
     * by code, never by a setting; the downloads still need GitHub's API host and the release
     * signature (UpdateChecker.assetRequest, ReleaseSignature).
     */
    @Volatile
    internal var checkerForTests: UpdateChecker? = null

    val checker: UpdateChecker get() = checkerForTests ?: gitHubChecker

    private val states by lazy {
        UpdateStates(
            check = { checker.check(includePrereleases().get()) },
            download = { asset, progress ->
                downloadVerified(checker, asset, Injekt.get<ZoukanDirs>().updates, releaseSignature, signature, progress)
            },
            canHotUpdate = { release -> canHotUpdate(release) },
            stageHotUpdate = { release, progress ->
                hotUpdateStore().stage(checker, release, progress = progress)
            },
        )
    }

    /**
     * Downloads [asset] into [dir] and checks it before it is kept: GitHub's SHA-256 (required),
     * the release signature with [releaseSignature] and the publisher's code signature with
     * [installerSignature]. A file that fails is deleted with its signature. Only the newest
     * download is kept in [dir]: the app's older downloads there ([isOwnDownload]) are deleted
     * first, without following links; anything else in the folder is left alone.
     *
     * An older verified installer is deleted before the new one is verified. Nothing can reach it
     * any more: a download starts only from a check that found a newer release, which replaced the
     * Downloaded state that held the older file.
     */
    internal suspend fun downloadVerified(
        checker: UpdateChecker,
        asset: UpdateChecker.Asset,
        dir: File,
        releaseSignature: ReleaseSignature,
        installerSignature: InstallerSignature,
        progress: (Long, Long) -> Unit = { _, _ -> },
    ): File {
        // Only the newest download is kept. Other programs can write to this folder (see install()):
        // a link there is removed as itself, never what it points to, and their files stay
        dir.listFiles()
            ?.filter { it.name != asset.name && it.name != asset.name + ".sig" && isOwnDownload(it.name) }
            ?.forEach { SafeDelete.deleteTreeNoFollow(it.toPath()) }
        // Without GitHub's checksum the download cannot be told from a damaged or swapped one
        if (asset.sha256 == null) {
            throw IOException("GitHub lists no checksum for ${asset.name}; get it from the release page instead")
        }
        return checker.download(asset, dir, progress).also { file ->
            val sig = try {
                checker.downloadSignature(asset, dir)
            } catch (e: IOException) {
                file.delete()
                File(dir, asset.name + ".sig").delete()
                throw IOException("The release signature could not be downloaded: ${e.message}", e)
            }
            (releaseSignature.verify(file, sig) as? InstallerSignature.Verdict.Rejected)?.let {
                file.delete()
                sig?.delete()
                throw IOException(it.reason)
            }
            val verdict = installerSignature.verify(file)
            if (verdict is InstallerSignature.Verdict.Rejected) {
                file.delete()
                throw IOException(verdict.reason)
            }
            logcat { "Update ${file.name}: $verdict" }
        }
    }

    /**
     * A name the app gives to what it keeps in the updates folder: an installer (the release's
     * `.msi` or `.dmg`), its release signature (`.sig`), a half download (`.part`), or the private
     * copy [install] ran (`run` and digits, from Files.createTempDirectory).
     */
    internal fun isOwnDownload(name: String): Boolean = OWN_INSTALLER.matches(name) || OWN_RUN_COPY.matches(name)

    private val OWN_INSTALLER = Regex(""".+\.(msi|dmg)(\.sig|\.part)?""", RegexOption.IGNORE_CASE)

    private val OWN_RUN_COPY = Regex("""run[0-9]+""")

    private val signature by lazy { InstallerSignature() }

    private val builtInReleaseSignature by lazy { ReleaseSignature.builtIn() }

    /**
     * Tests only: the release key's stand-in, so a journey can download and install an update it
     * signed with a test key. Internal, set by code, never by a setting; the shipped app always
     * checks with the key built into it (zoukan-release-key.pem).
     */
    @Volatile
    internal var releaseSignatureForTests: ReleaseSignature? = null

    private val releaseSignature: ReleaseSignature get() = releaseSignatureForTests ?: builtInReleaseSignature

    /**
     * Tests only: overrides [isHotUpdateSupported], the hot-update store directory, and the
     * bundled JAR directory.
     */
    @Volatile
    internal var hotUpdateSupportedForTests: Boolean? = null

    @Volatile
    internal var hotUpdatesDirForTests: File? = null

    @Volatile
    internal var bundledDirForTests: File? = null

    fun isHotUpdateSupported(
        platform: Platform = Platform.current,
        packaged: Boolean = System.getProperty("zoukan.packaged") == "true",
    ): Boolean = hotUpdateSupportedForTests ?: (packaged && platform != Platform.LINUX)

    internal fun hotUpdatesDir(): File =
        hotUpdatesDirForTests
            ?: System.getProperty(HotUpdateStore.HOT_UPDATE_DIR_PROPERTY)?.takeIf { it.isNotBlank() }?.let(::File)
            ?: runCatching { Injekt.get<ZoukanDirs>().hotUpdates }.getOrNull()
            ?: System.getProperty(HotUpdateStore.LAUNCHER_HOT_UPDATE_DIR_PROPERTY)?.takeIf { it.isNotBlank() }?.let(::File)
            ?: ZoukanDirs.default().hotUpdates

    internal fun hotUpdateStore(): HotUpdateStore = HotUpdateStore(
        dir = hotUpdatesDir(),
        bundledDir = bundledDirForTests ?: HotUpdateStore.defaultBundledDir(),
        releaseSignature = releaseSignature,
    )

    fun canHotUpdate(release: UpdateChecker.Release): Boolean {
        if (!isHotUpdateSupported()) return false
        if (release.hotUpdate == null) return false
        val state = runCatching { hotUpdateStore().readStateOrNull() }.getOrNull()
        if (state != null && release.version.toString() in state.failedVersions && release.asset != null) {
            return false
        }
        return true
    }

    val state: StateFlow<UpdateStates.State> get() = states.state

    private val _installing = MutableStateFlow(false)

    /** Whether an update installer is currently being verified or launched. */
    val installing: StateFlow<Boolean> = _installing.asStateFlow()

    private val store get() = Injekt.get<PreferenceStore>()

    /** Check for updates once a day while the app runs. */
    fun autoCheck() = store.getBoolean("zoukan_update_check", true)

    /** Automatically download and stage hot updates when an automatic check finds one. */
    fun autoDownload() = store.getBoolean("zoukan_update_auto_download", true)

    fun includePrereleases() = store.getBoolean("zoukan_update_prereleases", false)

    fun lastCheck() = store.getLong(Preference.appStateKey("zoukan_update_last_check"), 0L)

    /** The newest version a notification was shown for, so each one is announced once */
    private fun notifiedVersion() = store.getString(Preference.appStateKey("zoukan_update_notified"), "")

    private var job: Job? = null

    internal fun isCheckDue(now: Long = System.currentTimeMillis()): Boolean =
        autoCheck().get() && now - lastCheck().get() >= CHECK_EVERY.inWholeMilliseconds

    fun start(scope: CoroutineScope) = start(scope, Platform.current, System::currentTimeMillis)

    internal fun start(
        scope: CoroutineScope,
        platform: Platform = Platform.current,
        now: () -> Long = System::currentTimeMillis,
    ) {
        if (job?.isActive == true || platform == Platform.LINUX) return
        if (isHotUpdateSupported(platform)) {
            runCatching {
                val pending = hotUpdateStore().readPendingVersion()
                if (pending != null && pending > AppVersion.version && state.value == UpdateStates.State.Idle) {
                    val syntheticRelease = UpdateChecker.Release(
                        version = pending,
                        tag = AppVersion.TAG_PREFIX + pending,
                        name = "Zoukan $pending",
                        notes = "",
                        pageUrl = "",
                        asset = null,
                    )
                    states.markReadyToRestart(syntheticRelease, pending)
                }
            }.onFailure { logcat(LogPriority.WARN, it) { "Could not inspect hot-update state at startup" } }
        }
        job = scope.launch {
            delay(30.seconds)
            if (isCheckDue(now())) {
                check(manual = false)
            }
            while (isActive) {
                delay(30.minutes)
                if (isCheckDue(now())) {
                    check(manual = false)
                }
            }
        }
    }

    internal fun stopForTests() {
        job?.cancel()
        job = null
    }

    suspend fun check(manual: Boolean = true) {
        val result = states.check(manual) ?: return
        if (result !is UpdateChecker.Result.Failed) {
            lastCheck().set(System.currentTimeMillis())
        }
        when (result) {
            is UpdateChecker.Result.Available -> {
                val version = result.release.version.toString()
                if (!manual && autoDownload().get() && canHotUpdate(result.release)) {
                    states.download(result.release)
                }
                if (!manual && notifiedVersion().get() != version) {
                    notifiedVersion().set(version)
                    if (states.state.value is UpdateStates.State.ReadyToRestart) {
                        Notifications.post(
                            "Update ready",
                            localized(DMR.strings.update_ready_notification, version),
                        )
                    } else {
                        Notifications.post(
                            localized(MR.strings.update_check_notification_update_available),
                            localized(DMR.strings.install_zoukan_version_from_about, version),
                        )
                    }
                }
            }
            is UpdateChecker.Result.Failed -> logcat(LogPriority.WARN) { "Update check failed: ${result.message}" }
            UpdateChecker.Result.UpToDate -> logcat { "Zoukan ${AppVersion.name} is up to date" }
        }
    }

    suspend fun download(release: UpdateChecker.Release) {
        states.download(release)
    }

    /**
     * Verifies the staged hot update for [version], runs [prepareExit], relaunches Zoukan with
     * `--wait-pid`, and exits via [quit]. Rejects concurrent installs or restarts.
     */
    fun restartForHotUpdate(version: Version, prepareExit: () -> Unit, quit: () -> Unit) =
        restartForHotUpdate(
            version = version,
            prepareExit = prepareExit,
            quit = quit,
            launch = { ProcessBuilder(it).start() },
            commandProvider = { AppRestarter.relaunchCommand() },
        )

    internal fun restartForHotUpdate(
        version: Version,
        prepareExit: () -> Unit = {},
        quit: () -> Unit,
        launch: (List<String>) -> Unit = { ProcessBuilder(it).start() },
        commandProvider: () -> List<String> = { AppRestarter.relaunchCommand() },
    ) {
        if (!_installing.compareAndSet(false, true)) return
        try {
            AppRestarter.restartForHotUpdate(
                version = version,
                hotUpdateStore = hotUpdateStore(),
                prepareExit = prepareExit,
                launch = launch,
                quit = quit,
                onRejected = { reason -> states.restartRejected(version, reason) },
                commandProvider = commandProvider,
            )
        } finally {
            _installing.value = false
        }
    }

    /**
     * Opens the installer. On Windows the MSI replaces the installed app, so Zoukan prepares for exit
     * ([prepareExit]) before starting it and exits ([quit]) after; on macOS the disk image opens
     * for Zoukan to be dragged to Applications. Throws when the installer is not signed by this
     * app's publisher (see [InstallerSignature]).
     */
    fun install(file: File, prepareExit: () -> Unit, quit: () -> Unit) =
        install(file, Platform.current, { ProcessBuilder(it).start() }, prepareExit, quit)

    fun install(file: File, quit: () -> Unit) = install(file, {}, quit)

    internal fun install(
        file: File,
        platform: Platform = Platform.current,
        launch: (List<String>) -> Unit = { ProcessBuilder(it).start() },
        prepareExit: () -> Unit = {},
        quit: () -> Unit,
    ) {
        if (!_installing.compareAndSet(false, true)) return
        try {
            // Again, right before it runs: the file sat in a folder other programs can write to.
            // Check and run one private copy, so the file cannot be swapped between the check and the run.
            // The copy stays for the installer to read after Zoukan quits; the next download's cleanup removes it.
            val sigFile = File(file.parentFile, file.name + ".sig")
            val folder = Files.createTempDirectory(file.absoluteFile.parentFile.toPath(), "run", *privateDirAttributes())
            val copy = File(folder.toFile(), file.name)

            // Not kept: the same file would be rejected at every click, with no way to get another
            fun reject(reason: String): Nothing {
                discardRejected(folder, file, sigFile)
                states.installRejected(file, reason)
                throw IOException(reason)
            }
            try {
                Files.copy(file.toPath(), copy.toPath())
            } catch (e: IOException) {
                reject("The downloaded update could not be read (${e.message}). It was not opened.")
            }
            (releaseSignature.verify(copy, sigFile) as? InstallerSignature.Verdict.Rejected)?.let { reject(it.reason) }
            (signature.verify(copy) as? InstallerSignature.Verdict.Rejected)?.let { reject(it.reason) }
            if (platform == Platform.WINDOWS) {
                val command = installerCommand(platform, copy)
                try {
                    prepareExit()
                    command?.let(launch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    e.rethrowIfFatal()
                    try {
                        runCatching { logcat(LogPriority.ERROR, e) { "Could not start update installer after shutdown; exiting" } }
                    } finally {
                        quit()
                    }
                    throw e
                }
                quit()
            } else {
                installerCommand(platform, copy)?.let(launch)
            }
        } finally {
            _installing.value = false
        }
    }

    /**
     * Deletes a rejected installer, its signature and the folder of its private copy. The folder is
     * not private on Windows, and another program may have put a link or a junction in it since:
     * that is removed as itself, never what it points to.
     */
    internal fun discardRejected(folder: Path, file: File, sigFile: File) {
        SafeDelete.deleteTreeNoFollow(folder)
        file.delete()
        sigFile.delete()
    }

    private fun privateDirAttributes(): Array<FileAttribute<*>> =
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } else {
            emptyArray()
        }

    internal fun installerCommand(
        platform: Platform,
        file: File,
        systemRoot: String? = System.getenv("SystemRoot"),
    ): List<String>? =
        when (platform) {
            Platform.WINDOWS -> listOf(File(systemRoot ?: "C:\\Windows", "System32\\msiexec.exe").path, "/i", file.absolutePath)
            Platform.MACOS -> listOf("/usr/bin/open", file.absolutePath)
            Platform.LINUX -> null
        }

    private val CHECK_EVERY = 24.hours
}
