package zoukan.desktop.backup

import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.backup.BackupCodec
import eu.kanade.tachiyomi.data.backup.create.BackupContentCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupContentRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import logcat.LogPriority
import mihon.domain.extension.interactor.GetExtensionStores
import okio.Buffer
import okio.ForwardingSink
import okio.HashingSink
import okio.Sink
import okio.sink
import okio.source
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.db.DesktopSqliteDriver
import zoukan.extension.DesktopSourceManager
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.zip.GZIPInputStream

/**
 * Creates and restores `.tachibk` backups on desktop with the code the Android app uses (the shared
 * `backup` module). Two differences, both so a restore and backup on desktop loses nothing:
 *
 * - Source settings and manga metadata are backed up even when the source's extension is not
 *   installed (Android backs them up only for installed sources).
 * - A restore remembers the source names the backup lists, so a later backup lists them too.
 */
class DesktopBackups(
    /** The AndroidCompat folder, whose `settings/` holds one file per SharedPreferences name. */
    private val androidDir: File,
    private val stubSourceRepository: StubSourceRepository = Injekt.get(),
    /** Waits until the source manager knows the names of sources without an extension. */
    private val awaitSourceNames: suspend () -> Unit = {
        (Injekt.get<SourceManager>() as? DesktopSourceManager)?.awaitStubs()
    },
    /** Holds the open screens' refreshes back during a restore; see [DesktopSqliteDriver.deferNotifications]. */
    private val deferNotifications: () -> AutoCloseable? = {
        (runCatching { Injekt.get<SqlDriver>() }.getOrNull() as? DesktopSqliteDriver)?.deferNotifications()
    },
    /** Opens the temporary file [create] writes; tests make it fail as a full disk does. */
    private val openSink: (File) -> Sink = { it.sink() },
    /** Moves the written backup to its name, as [moveIntoPlace]; tests make it fail. */
    private val move: (temp: File, file: File, replaceExisting: Boolean) -> Unit = { temp, file, replace -> moveIntoPlace(temp, file, replace) },
) {

    /**
     * Builds backups, and the library a sync uploads. The app's settings are read without this
     * computer's [NEVER_RESTORED] state, so a backup or an upload made here never carries it to
     * another device (Android restores `sync_etag` as a setting).
     */
    fun contentCreator(): BackupContentCreator = BackupContentCreator(
        mangaBackupCreator = MangaBackupCreator(requireMetadataSource = false),
        preferenceBackupCreator = PreferenceBackupCreator(
            preferenceStore = withoutDeviceState(Injekt.get()),
            extraSourcePreferenceKeys = ::storedSourcePreferenceKeys,
        ),
    )

    /** Builds a backup and writes it to [file], gzipped, as the Android app does. */
    suspend fun create(file: File, options: BackupOptions = BackupOptions(), replaceExisting: Boolean = true): Backup {
        // Right after start-up (the command line) the stubs may not be read yet, and the backup
        // would list its sources with blank names
        awaitSourceNames()
        val backup = contentCreator().create(options)
        file.absoluteFile.parentFile?.mkdirs()
        val temp = File(file.absoluteFile.parentFile, "${file.name}.tmp")
        try {
            createOwnerOnly(temp)
            val hashing = HashingSink.sha256(openSink(temp))
            val counting = CountingSink(hashing)
            counting.use { BackupCodec.write(backup, it) }
            // Verify the written file's bytes, size, and bounded gzip stream without decoding a second Backup graph on heap
            verifyWrittenBackup(temp, hashing.hash.toByteArray(), counting.bytesWritten)
            move(temp, file, replaceExisting)
        } finally {
            // A failed write or check leaves nothing behind (automatic backups would pile them up)
            temp.delete()
        }
        return backup
    }

    /** Reads a backup file, gzipped or not. */
    fun read(file: File): Backup = file.source().use { BackupCodec.decode(it) }

    /**
     * Restores [backup].
     *
     * @return the errors met, with when they happened.
     */
    suspend fun restore(
        backup: Backup,
        options: RestoreOptions = RestoreOptions(),
        isSync: Boolean = false,
        allowSensitive: Boolean = false,
        onProgress: suspend (BackupContentRestorer.Step, Int, Int) -> Unit = { _, _, _ -> },
    ): List<Pair<Date, String>> {
        backup.backupSources
            .filter { it.name.isNotBlank() && it.name != it.sourceId.toString() }
            .forEach { source ->
                if (stubSourceRepository.getStubSource(source.sourceId) == null) {
                    stubSourceRepository.upsertStubSource(source.sourceId, "", source.name)
                }
            }
        return deferNotifications().use {
            BackupContentRestorer(isSync = isSync, onProgress = onProgress).restore(withSafePreferences(backup, allowSensitive), options)
        }
    }

    /**
     * The extension stores in [backup] that a restore would add or change, by the index address
     * the restore writes. A restore replaces a known store's signing key, extension list address
     * and website and Discord links, so a change to any of them needs the same confirmation as a
     * new store.
     */
    suspend fun newExtensionStores(
        backup: Backup,
        getStores: GetExtensionStores = Injekt.get(),
    ): List<BackupExtensionStore> {
        val known = getStores.get().associateBy { it.indexUrl }
        return backup.backupExtensionStores.filter {
            val current = known[ExtensionStoreRestorer.indexUrlOf(it)]
            current == null ||
                current.signingKey != it.signingKey ||
                current.extensionListUrl != it.extensionListUrl ||
                current.contact.website != it.contactWebsite ||
                current.contact.discord != it.contactDiscord
        }
    }

    /**
     * [backup] without the extension stores [newExtensionStores] reports, and those stores, for a
     * restore nobody is asked to confirm (data sync, the command line): it may keep stores the
     * user already trusts with the same details, but never adds one or changes a signing key,
     * extension list address or website and Discord links.
     */
    suspend fun withoutNewExtensionStores(
        backup: Backup,
        getStores: GetExtensionStores = Injekt.get(),
    ): Pair<Backup, List<BackupExtensionStore>> {
        val new = newExtensionStores(backup, getStores)
        if (new.isEmpty()) return backup to emptyList()
        return backup.copy(backupExtensionStores = backup.backupExtensionStores.filterNot { it in new }) to new
    }

    /** The `source_<id>` SharedPreferences that have a file, installed or not. */
    fun storedSourcePreferenceKeys(): List<String> =
        File(androidDir, "settings")
            .listFiles { file -> SOURCE_PREFS_FILE.matches(file.name) }
            .orEmpty()
            .map { it.name.removeSuffix(".xml") }

    private class CountingSink(delegate: Sink) : ForwardingSink(delegate) {
        var bytesWritten: Long = 0L
            private set

        override fun write(source: Buffer, byteCount: Long) {
            super.write(source, byteCount)
            bytesWritten += byteCount
        }
    }

    companion object {
        private const val VERIFY_CHUNK_BYTES = 64 * 1024

        internal fun verifyWrittenBackup(
            temp: File,
            expectedSha256: ByteArray,
            expectedBytes: Long,
            maxDecodedBytes: Long = BackupCodec.MAX_DECODED_BYTES,
        ) {
            val digest = MessageDigest.getInstance("SHA-256")
            var compressedBytes = 0L
            val chunk = ByteArray(VERIFY_CHUNK_BYTES)
            temp.inputStream().use { raw ->
                val counted = object : FilterInputStream(raw) {
                    override fun read(): Int {
                        val b = super.read()
                        if (b >= 0) {
                            digest.update(b.toByte())
                            compressedBytes++
                        }
                        return b
                    }

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val n = super.read(b, off, len)
                        if (n > 0) {
                            digest.update(b, off, n)
                            compressedBytes += n
                        }
                        return n
                    }

                    override fun skip(n: Long): Long {
                        if (n <= 0L) return 0L
                        val scratch = ByteArray(minOf(n, 8192L).toInt())
                        var remaining = n
                        var skipped = 0L
                        while (remaining > 0L) {
                            val read = read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                            if (read < 0) break
                            skipped += read
                            remaining -= read
                        }
                        return skipped
                    }
                }
                var decompressedBytes = 0L
                GZIPInputStream(counted, VERIFY_CHUNK_BYTES).use { gzip ->
                    while (true) {
                        val n = gzip.read(chunk)
                        if (n < 0) break
                        decompressedBytes += n
                        if (decompressedBytes > maxDecodedBytes) {
                            throw IOException("Written backup verification failed for ${temp.name}: decompressed size exceeds $maxDecodedBytes bytes")
                        }
                    }
                    // Drain any trailing bytes GZIPInputStream stopped before consuming so hash and byte count cover the whole file
                    while (true) {
                        val n = counted.read(chunk)
                        if (n < 0) break
                    }
                }
            }
            if (compressedBytes != expectedBytes || !MessageDigest.isEqual(digest.digest(), expectedSha256)) {
                throw IOException("Written backup verification failed for ${temp.name} (expected $expectedBytes bytes, read $compressedBytes bytes)")
            }
        }
        /**
         * Creates [temp] empty and readable by its owner only (0600) where the file system has
         * POSIX permissions, so the backup moved into place from it is too: it holds the library,
         * the history and settings. A [temp] left by an earlier failed write is replaced. Best-effort:
         * when this fails, the backup is written with the usual permissions. Only files Zoukan
         * writes now get it; existing backups (the Android app's among them) are never changed.
         */
        internal fun createOwnerOnly(temp: File) {
            try {
                val path = temp.toPath()
                if ("posix" !in path.fileSystem.supportedFileAttributeViews()) return
                Files.deleteIfExists(path)
                Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } catch (e: Exception) {
                logcat(LogPriority.WARN) { "Could not make ${temp.name} private to the user: $e" }
            }
        }

        /** With [replaceExisting] false an existing [file] is kept and `FileAlreadyExistsException` is thrown. */
        internal fun moveIntoPlace(temp: File, file: File, replaceExisting: Boolean) {
            if (replaceExisting) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } else {
                Files.move(temp.toPath(), file.toPath())
            }
        }

        /**
         * [backup] without the preferences a backup file must not set. The app never writes
         * app-state keys into a backup (trusted extensions, the storage folder and other state of
         * this computer), so one that carries them was made by hand; restoring them could trust an
         * extension nobody approved or move the storage folder to another machine. Nor are the
         * [NEVER_RESTORED] keys, which Android keeps as settings. A restore also
         * does not switch the app lock off. Source settings go only to `source_<id>` files, the
         * only ones a backup makes, so a backup cannot write into the app's own settings file
         * (and switch the lock off there) by naming it as a source. Sensitive keys
         * ([isSensitive]) are written only with [allowSensitive], which the user gives by
         * confirming them.
         */
        fun withSafePreferences(
            backup: Backup,
            allowSensitive: Boolean = false,
            lockIsOn: () -> Boolean = { runCatching { Injekt.get<SecurityPreferences>().useAuthenticator().get() }.getOrDefault(false) },
        ): Backup {
            fun allowed(preference: BackupPreference): Boolean = when {
                Preference.isAppState(preference.key) -> false
                preference.key in NEVER_RESTORED -> false
                isSensitive(preference.key) -> allowSensitive
                preference.key == LOCK_KEY -> (preference.value as? BooleanPreferenceValue)?.value == true || !lockIsOn()
                else -> true
            }
            return backup.copy(
                backupPreferences = backup.backupPreferences.filter(::allowed),
                backupSourcePreferences = backup.backupSourcePreferences
                    .filter { SOURCE_PREFS_KEY.matches(it.sourceKey) }
                    .map { source ->
                        source.copy(prefs = source.prefs.filter { !Preference.isAppState(it.key) && (allowSensitive || !isSensitive(it.key)) })
                    },
            )
        }

        /** The distinct sensitive keys in [backup] that a restore would write only when confirmed. */
        fun sensitiveKeys(backup: Backup): List<String> =
            (backup.backupPreferences.map { it.key } + backup.backupSourcePreferences.filter { SOURCE_PREFS_KEY.matches(it.sourceKey) }.flatMap { source -> source.prefs.map { it.key } })
                .filter { !Preference.isAppState(it) && isSensitive(it) }
                .distinct()

        private const val LOCK_KEY = "use_biometric_lock"

        /** [store] whose [PreferenceStore.getAll], which backups are built from, leaves out the [NEVER_RESTORED] keys. */
        internal fun withoutDeviceState(store: PreferenceStore): PreferenceStore = object : PreferenceStore by store {
            override fun getAll(): Map<String, *> = store.getAll().filterKeys { it !in NEVER_RESTORED }
        }

        /**
         * Settings that are this computer's state although Android keeps them as plain settings, so
         * Android's backups and synced settings carry them. The sync ETag is the server version this
         * computer has restored; another device's would make the next sync upload this computer's
         * library over the server's (SyncManager.doSync). Never restored here, and never written
         * into a backup or an upload made here ([contentCreator]).
         */
        private val NEVER_RESTORED = setOf("sync_etag")

        /**
         * Settings a restore writes only when the user confirms them: they decide when the app
         * locks, which DNS it uses, where sync sends the library and whether it sends logins too,
         * whether the built-in browser blocks ads and trackers and which block lists it downloads,
         * and whether the app checks for updates. Never written by a restore
         * nobody confirms (data sync, the command line).
         */
        internal val SENSITIVE_KEYS = setOf(
            "biometric_days", "biometric_time_ranges", "lock_app_after", "secure_screen_v2",
            "doh_provider",
            "zoukan_browser_content_blocker", "zoukan_browser_block_lists",
            "sync_service", "connection_sync_client_host", "connection_sync_client_api_key", "sync_privateSettings",
            "connection_webdav_url", "connection_webdav_username", "connection_webdav_password", "connection_webdav_folder",
            "zoukan_update_check", "zoukan_update_prereleases",
        )

        internal fun isSensitive(key: String) = key in SENSITIVE_KEYS || Preference.isPrivate(key)

        private val SOURCE_PREFS_FILE = Regex("""source_-?\d+\.xml""")
        private val SOURCE_PREFS_KEY = Regex("""source_-?\d+""")

        /** The file name the Android app uses, with Zoukan's name. */
        fun defaultFileName(): String =
            "zoukan_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm"))}.tachibk"
    }
}

/** For reading backup files without starting the runtime. */
object NoStubSources : StubSourceRepository {
    override fun subscribeAll() = kotlinx.coroutines.flow.flowOf(emptyList<tachiyomi.domain.source.model.StubSource>())
    override suspend fun getStubSource(id: Long) = null
    override suspend fun upsertStubSource(id: Long, lang: String, name: String) = Unit
}
