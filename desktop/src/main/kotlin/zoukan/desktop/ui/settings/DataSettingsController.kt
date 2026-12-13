package zoukan.desktop.ui.settings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.DataFolderLocation
import zoukan.desktop.DataFolderSource
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.app.runCatchingCancellable
import zoukan.desktop.local.Archives
import zoukan.desktop.manga.CustomCovers
import zoukan.desktop.storage.ZoukanStorage
import zoukan.desktop.ui.common.Images
import java.io.File

internal data class DataFolderState(
    val currentRoot: File,
    val source: DataFolderSource,
    val defaultRoot: File,
    val portableDir: File?,
    val nextRoot: File,
    val nextSource: DataFolderSource,
    val hasPendingChange: Boolean,
    val pickerStart: File,
) {
    val canChange: Boolean
        get() = source != DataFolderSource.OVERRIDE && source != DataFolderSource.PORTABLE

    val canReset: Boolean
        get() = canChange && nextSource != DataFolderSource.DEFAULT

    val canUsePortable: Boolean
        get() = canChange && portableDir != null && nextSource != DataFolderSource.PORTABLE
}

internal sealed interface DataFolderCheckResult {
    data object Unchanged : DataFolderCheckResult
    data object RevertPending : DataFolderCheckResult
    data class Confirm(
        val target: File?,
        val newRoot: File,
        val hasDatabase: Boolean,
        val isPortable: Boolean,
    ) : DataFolderCheckResult
    data object NotWritable : DataFolderCheckResult
    data object InsideCurrent : DataFolderCheckResult
}

/**
 * Non-UI state/business controller for Data and storage settings: storage and data folder
 * verification and switching, cover/chapter cache clearing, backup/restore trigger guard, and CSV
 * library export.
 */
internal class DataSettingsController(
    private val dirs: ZoukanDirs,
    private val clearCoverCacheAction: () -> Unit = {
        CustomCovers.clearCache(dirs.covers)
        runCatching { Images.clearDiskCache() }
    },
    private val chapterCacheSizeAction: () -> Long = { Archives.cacheSize() },
    private val clearChapterCacheAction: () -> Int = { Archives.clearCache() },
    private val getFavoritesAction: suspend () -> List<Manga> = { Injekt.get<GetFavorites>().await() },
    private val checkStorageAction: (File) -> StorageLocation.Verdict = StorageLocation::check,
    private val applyStorageAction: (ZoukanStorage, String, () -> Unit) -> Unit = StorageLocation::apply,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nextDataFolderTargetAction: (ZoukanDirs) -> DataFolderLocation.NextTarget = DataFolderLocation::nextStartTarget,
    private val checkDataFolderAction: (File, File) -> DataFolderLocation.Verdict = DataFolderLocation::check,
    private val applyDataFolderAction: (File?, File, File?, File) -> Unit = DataFolderLocation::apply,
) {
    suspend fun clearCoverCache(): Result<Unit> =
        runCatchingCancellable { withContext(ioDispatcher) { clearCoverCacheAction() } }

    suspend fun readChapterCacheSize(): Long =
        withContext(ioDispatcher) { chapterCacheSizeAction() }

    suspend fun clearChapterCache(): Result<Int> =
        runCatchingCancellable { withContext(ioDispatcher) { clearChapterCacheAction() } }

    suspend fun checkStorageFolder(picked: File): StorageLocation.Verdict =
        withContext(ioDispatcher) { checkStorageAction(picked) }

    suspend fun hasDefaultStorageDownloads(): Boolean =
        withContext(ioDispatcher) {
            File(dirs.root, ZoukanStorage.DOWNLOADS).listFiles()?.isNotEmpty() == true
        }

    fun applyStorageFolder(storage: ZoukanStorage, path: String, onCacheInvalidated: () -> Unit) {
        applyStorageAction(storage, path, onCacheInvalidated)
    }

    suspend fun readDataFolderState(): DataFolderState =
        withContext(ioDispatcher) { buildDataFolderState() }

    suspend fun prepareDataFolderChange(
        target: File?,
        newRoot: File,
        snapshot: DataFolderState,
    ): DataFolderCheckResult = withContext(ioDispatcher) {
        if (DataFolderLocation.samePath(newRoot, snapshot.nextRoot)) {
            return@withContext DataFolderCheckResult.Unchanged
        }
        if (DataFolderLocation.samePath(newRoot, dirs.root)) {
            return@withContext DataFolderCheckResult.RevertPending
        }
        when (val verdict = checkDataFolderAction(newRoot, dirs.root)) {
            DataFolderLocation.Verdict.NotWritable -> DataFolderCheckResult.NotWritable
            DataFolderLocation.Verdict.InsideCurrent -> DataFolderCheckResult.InsideCurrent
            is DataFolderLocation.Verdict.Ok -> {
                val isPortable = snapshot.portableDir != null &&
                    DataFolderLocation.samePath(newRoot, snapshot.portableDir)
                DataFolderCheckResult.Confirm(
                    target = target,
                    newRoot = newRoot,
                    hasDatabase = verdict.hasDatabase,
                    isPortable = isPortable,
                )
            }
        }
    }

    suspend fun applyDataFolder(target: File?): Result<DataFolderState> =
        runCatchingCancellable {
            withContext(ioDispatcher) {
                applyDataFolderAction(target, dirs.defaultRoot, dirs.portableRoot, dirs.root)
                buildDataFolderState()
            }
        }

    private fun buildDataFolderState(): DataFolderState {
        val next = nextDataFolderTargetAction(dirs)
        return DataFolderState(
            currentRoot = dirs.root,
            source = dirs.source,
            defaultRoot = dirs.defaultRoot,
            portableDir = dirs.portableRoot,
            nextRoot = next.root,
            nextSource = next.source,
            hasPendingChange = !DataFolderLocation.samePath(next.root, dirs.root),
            pickerStart = if (next.root.isDirectory) next.root else dirs.root,
        )
    }

    suspend fun exportLibraryCsv(target: File, options: LibraryCsv.Options): Result<Unit> =
        runCatchingCancellable {
            withContext(ioDispatcher) {
                target.writeText(LibraryCsv.generate(getFavoritesAction(), options))
            }
        }

    fun canStartBackupOrRestore(status: String?): Boolean = status == null
}
