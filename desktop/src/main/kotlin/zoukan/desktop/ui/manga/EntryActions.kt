package zoukan.desktop.ui.manga

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.calculateChapterGap
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_add_anyway
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_download
import tachiyomi.i18n.action_migrate
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_save
import tachiyomi.i18n.copied_to_clipboard_plain
import tachiyomi.i18n.copy
import tachiyomi.i18n.cover_updated
import tachiyomi.i18n.disabled
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.kmk.download_cache_renew_interval_24hour
import tachiyomi.i18n.kmk.`open`
import tachiyomi.i18n.label_default
import tachiyomi.i18n.manga_interval_custom_amount
import tachiyomi.i18n.manga_interval_expected_update
import tachiyomi.i18n.notification_cover_update_failed
import tachiyomi.i18n.possible_duplicates_title
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.util.rethrowIfVmFailure
import zoukan.desktop.app.AppScope
import zoukan.desktop.app.FileRequest
import zoukan.desktop.app.SystemEffects
import zoukan.desktop.app.Toasts
import zoukan.desktop.compat.localized
import zoukan.desktop.compat.localizedPlural
import zoukan.desktop.domain.toSManga
import zoukan.desktop.manga.EditManga
import zoukan.desktop.ui.LocalWindow
import zoukan.desktop.ui.common.Corners
import zoukan.desktop.ui.common.Cover
import zoukan.desktop.ui.common.CoverImage
import zoukan.desktop.ui.common.Images
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.common.coverOutline
import zoukan.desktop.ui.common.onRightClick
import zoukan.desktop.ui.common.verticalScrollWithBar
import zoukan.desktop.ui.reader.PageImages
import zoukan.desktop.ui.track.Choice
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.add_the_entry_to_the_library
import zoukan.i18n.desktop.change
import zoukan.i18n.desktop.chapters
import zoukan.i18n.desktop.choose_a_cover
import zoukan.i18n.desktop.could_not_copy_the_cover
import zoukan.i18n.desktop.could_not_delete_the_cover
import zoukan.i18n.desktop.could_not_save_the_cover
import zoukan.i18n.desktop.could_not_set_the_update_frequency
import zoukan.i18n.desktop.cover_saved_to
import zoukan.i18n.desktop.custom_cover_deleted
import zoukan.i18n.desktop.days
import zoukan.i18n.desktop.download_next_chapters
import zoukan.i18n.desktop.every
import zoukan.i18n.desktop.library_updates_skip_this_entry
import zoukan.i18n.desktop.link_copied_to_clipboard
import zoukan.i18n.desktop.missing_1_chapter
import zoukan.i18n.desktop.missing_chapters
import zoukan.i18n.desktop.next_check_in_around_every_as
import zoukan.i18n.desktop.number_of_unread_chapters
import zoukan.i18n.desktop.the_entry_has_no_cover
import zoukan.i18n.desktop.this_entry_is_either_completed_or
import zoukan.i18n.desktop.this_source_has_no_web_page
import zoukan.i18n.desktop.turn_on_settings_library_smart_update
import zoukan.i18n.desktop.update_frequency
import zoukan.i18n.desktop.you_have_entries_in_your_library
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.floor

/** The entry actions of Android's manga screen that the desktop reaches from the More menu. */
object EntryActions {

    /** The entry's web address, as Android's Share shares it. */
    fun mangaUrl(manga: Manga, source: Source?): String? {
        val http = source as? HttpSource ?: return null
        return runCatching { http.getMangaUrl(manga.toSManga()) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** Copies the entry's link: the desktop stand-in for Android's Share. */
    fun copyLink(manga: Manga, source: Source?) {
        val url = mangaUrl(manga, source) ?: return Toasts.show(localized(DMR.strings.this_source_has_no_web_page))
        copyToClipboard(url)
        Toasts.show(localized(DMR.strings.link_copied_to_clipboard))
    }

    /** Sets a custom update interval in days, as Android does: stored negative, 0 for automatic. */
    suspend fun setFetchInterval(manga: Manga, days: Int) {
        Injekt.get<UpdateManga>().awaitUpdateFetchInterval(manga.copy(fetchInterval = -days))
    }

    /** Saves the cover into the Pictures folder under the entry's title, as Android's Save. */
    suspend fun saveCover(manga: Manga): File = withContext(Dispatchers.IO) {
        PageImages.save(coverBytes(manga), PageImages.picturesDir(), manga.title)
    }

    suspend fun copyCover(manga: Manga) = withContext(Dispatchers.IO) { PageImages.copy(coverBytes(manga)) }

    private suspend fun coverBytes(manga: Manga): ByteArray {
        val cover = Cover.of(manga) ?: error(localized(DMR.strings.the_entry_has_no_cover))
        return Images.coverBytes(cover)
    }
}

/**
 * Android's update interval dialog: when the next update is expected and, with Settings > Library
 * > Smart update > "Predict next release time" on, a custom interval or none at all.
 */
@Composable
fun FetchIntervalDialog(manga: Manga, onDismiss: () -> Unit) {
    val editable = remember {
        LibraryPreferences.MANGA_OUTSIDE_RELEASE_PERIOD in Injekt.get<LibraryPreferences>().autoUpdateMangaRestrictions().get()
    }
    val interval = manga.fetchInterval
    var selected by remember { mutableIntStateOf(if (interval < 0) -interval else 0) }
    val nextUpdateDays = remember(manga.expectedNextUpdate) {
        manga.expectedNextUpdate?.let { Instant.now().until(it, ChronoUnit.DAYS).toInt().coerceAtLeast(0) }
    }
    val choices = listOf(FetchInterval.MANUAL_DISABLE to localized(MR.strings.disabled), 0 to localized(MR.strings.label_default)) +
        (1..FetchInterval.MAX_INTERVAL).map { it to days(it) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(DMR.strings.update_frequency)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (nextUpdateDays != null && interval >= 0) {
                        localized(MR.strings.manga_interval_expected_update, days(nextUpdateDays), days(interval))
                    } else if (interval == -FetchInterval.MANUAL_DISABLE) {
                        localized(DMR.strings.library_updates_skip_this_entry)
                    } else if (nextUpdateDays != null) {
                        localized(DMR.strings.next_check_in_around_every_as, days(nextUpdateDays), days(-interval))
                    } else {
                        localized(DMR.strings.this_entry_is_either_completed_or)
                    },
                )
                if (editable) {
                    Text(localized(MR.strings.manga_interval_custom_amount))
                    Choice(localized(DMR.strings.every), choices.first { it.first == selected }.second, choices) { selected = it }
                } else {
                    Text(
                        localized(DMR.strings.turn_on_settings_library_smart_update),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (editable) {
                    // In the app's scope: the dialog closes at once, which would cancel the write in its own
                    AppScope.launch {
                        try {
                            EntryActions.setFetchInterval(manga, selected)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toasts.error(localized(DMR.strings.could_not_set_the_update_frequency), e)
                        }
                    }
                }
                onDismiss()
            }) { Text(localized(MR.strings.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

private fun days(count: Int) = if (count == 1) localized(KMR.strings.download_cache_renew_interval_24hour) else localized(DMR.strings.days, count)

/** Android's cover dialog: the cover large, with copy (for Share), save, change and delete. */
@Composable
fun CoverDialog(manga: Manga, onDismiss: () -> Unit) {
    val edit = remember { Injekt.get<EditManga>() }
    val window = LocalWindow.current?.window
    // In the app's scope, so closing the dialog does not cancel a cover write halfway
    fun run(failure: String, block: suspend () -> Unit) {
        AppScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Throwable: an OutOfMemoryError on a huge cover still shows the failure, then goes on to
                // the crash report. A LinkageError is an outdated extension's (the cover is fetched with
                // the source's client and headers): shown as the failure, not reported as a crash
                Toasts.error(failure, e)
                e.rethrowIfVmFailure()
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(manga.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CoverImage(
                    Cover.of(manga),
                    // Shrinks to the height the buttons leave in a short window, so they keep their own
                    Modifier.weight(1f, fill = false).widthIn(max = 320.dp).aspectRatio(2f / 3f).clip(Corners.Large),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CoverAction(localized(MR.strings.copy), Icons.Outlined.ContentCopy) {
                        run(localized(DMR.strings.could_not_copy_the_cover)) {
                            EntryActions.copyCover(manga)
                            Toasts.show(localized(MR.strings.copied_to_clipboard_plain))
                        }
                    }
                    CoverAction(localized(MR.strings.action_save), Icons.Outlined.Save) {
                        run(localized(DMR.strings.could_not_save_the_cover)) {
                            val file = EntryActions.saveCover(manga)
                            Toasts.show(localized(DMR.strings.cover_saved_to, file.parent))
                        }
                    }
                    if (edit.canEditCover(manga)) {
                        CoverAction(localized(DMR.strings.change), Icons.Outlined.Edit) {
                            val picked = SystemEffects.current.pickFile(
                                FileRequest(window, localized(DMR.strings.choose_a_cover), save = false) { name ->
                                    name.substringAfterLast('.').lowercase() in COVER_EXTENSIONS
                                },
                            ) ?: return@CoverAction
                            run(localized(MR.strings.notification_cover_update_failed)) {
                                edit.setCover(manga, picked)
                                Toasts.show(localized(MR.strings.cover_updated))
                            }
                        }
                    }
                    if (edit.hasCustomCover(manga)) {
                        CoverAction(localized(MR.strings.action_delete), Icons.Outlined.Delete) {
                            run(localized(DMR.strings.could_not_delete_the_cover)) {
                                edit.deleteCustomCover(manga)
                                Toasts.show(localized(DMR.strings.custom_cover_deleted))
                            }
                        }
                    }
                }
                if (!edit.canEditCover(manga)) {
                    Text(
                        localized(DMR.strings.add_the_entry_to_the_library),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_close)) } },
    )
}

private val COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")

@Composable
private fun CoverAction(title: String, icon: ImageVector, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, shape = Corners.Large) {
        Icon(icon, null)
        Spacer(Modifier.width(6.dp))
        Text(title)
    }
}

/**
 * Android's possible duplicates dialog: library entries with the same title, each to open or to
 * migrate to [target], or add [target] anyway.
 */
@Composable
fun DuplicateDialog(
    target: Manga,
    duplicates: List<MangaWithChapterCount>,
    onAddAnyway: () -> Unit,
    onOpen: (Manga) -> Unit,
    onMigrate: (Manga) -> Unit,
    onDismiss: () -> Unit,
) {
    val sourceManager = remember { Injekt.get<SourceManager>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(MR.strings.possible_duplicates_title)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScrollWithBar(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(target.title, style = MaterialTheme.typography.titleMedium)
                Text(localized(DMR.strings.you_have_entries_in_your_library))
                duplicates.forEach { (manga, chapterCount) ->
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = Corners.Medium) {
                        Row(
                            // ZOUKAN -->
                            // Android's long press on a duplicate opens the entry (its tap migrates to it)
                            Modifier.fillMaxWidth().clickable { onOpen(manga) }.onRightClick { onOpen(manga) }.padding(8.dp),
                            // ZOUKAN <--
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CoverImage(Cover.of(manga), Modifier.width(56.dp).aspectRatio(2f / 3f).clip(Corners.Medium).coverOutline(Corners.Medium))
                            Column(Modifier.weight(1f)) {
                                Text(manga.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(
                                        sourceManager.getOrStub(manga.source).toString(),
                                        localizedPlural(DMR.plurals.chapters, chapterCount.toInt(), chapterCount.toInt()),
                                        statusLabel(manga.status),
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onOpen(manga) }) { Text(localized(KMR.strings.open)) }
                            TextButton(onClick = { onMigrate(manga) }) { Text(localized(MR.strings.action_migrate)) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onAddAnyway) { Text(localized(MR.strings.action_add_anyway)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

/** Downloads a chosen number of the next unread chapters. */
@Composable
fun CustomDownloadDialog(onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val count = text.toIntOrNull()?.takeIf { it > 0 }
    fun submit() {
        val value = count ?: return
        onConfirm(value)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(DMR.strings.download_next_chapters)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit).take(4) },
                label = { Text(localized(DMR.strings.number_of_unread_chapters)) },
                singleLine = true,
                modifier = Modifier.onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter) && count != null) {
                        submit()
                        true
                    } else {
                        false
                    }
                },
            )
        },
        confirmButton = {
            TextButton(enabled = count != null, onClick = ::submit) { Text(localized(MR.strings.action_download)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

/**
 * Android's missing chapter indicators for the chapters as listed: [before] maps a chapter to the
 * count of chapters missing between it and the row above it, and [end] counts those missing after
 * the last row (the ones below chapter 1, when the newest are listed first).
 */
data class MissingChapters(val before: Map<Long, Int>, val end: Int) {
    companion object {
        val NONE = MissingChapters(emptyMap(), 0)

        /** [descending] says whether [listed] goes from the highest chapter to the lowest. */
        fun of(listed: List<Chapter>, descending: Boolean): MissingChapters {
            if (listed.isEmpty()) return NONE
            val before = HashMap<Long, Int>()
            for (i in 1 until listed.size) {
                val (lower, higher) = if (descending) listed[i] to listed[i - 1] else listed[i - 1] to listed[i]
                calculateChapterGap(higher, lower).takeIf { it > 0 }?.let { before[listed[i].id] = it }
            }
            // The chapters before the lowest one: Android counts them from its number
            val lowest = if (descending) listed.last() else listed.first()
            val belowFirst = (floor(lowest.chapterNumber).toInt() - 1).coerceAtLeast(0)
            return if (descending) {
                MissingChapters(before, belowFirst)
            } else {
                if (belowFirst > 0) before[lowest.id] = belowFirst
                MissingChapters(before, 0)
            }
        }
    }
}

/** A "Missing N chapters" divider, as Android's chapter list shows. */
@Composable
fun MissingChaptersRow(count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).alpha(0.78f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f))
        Text(if (count == 1) localized(DMR.strings.missing_1_chapter) else localized(DMR.strings.missing_chapters, count), style = MaterialTheme.typography.labelMedium)
        HorizontalDivider(Modifier.weight(1f))
    }
}

/** Whether to show [MissingChaptersRow]s: Settings > Library > "Hide missing chapter indicators". */
@Composable
fun showMissingChapters(): Boolean {
    val preference = remember { Injekt.get<LibraryPreferences>().hideMissingChapters() }
    val hide by preference.collectAsState()
    return !hide
}
