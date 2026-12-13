package zoukan.desktop.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.DataSaver
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.disabled
import tachiyomi.i18n.none
import tachiyomi.i18n.sy.SYMR
import tachiyomi.i18n.sy.bandwidth_data_saver_server
import tachiyomi.i18n.sy.bandwidth_hero
import tachiyomi.i18n.sy.data_saver
import tachiyomi.i18n.sy.data_saver_color_bw
import tachiyomi.i18n.sy.data_saver_downloader
import tachiyomi.i18n.sy.data_saver_ignore_gif
import tachiyomi.i18n.sy.data_saver_ignore_jpeg
import tachiyomi.i18n.sy.data_saver_image_format
import tachiyomi.i18n.sy.data_saver_image_format_summary_off
import tachiyomi.i18n.sy.data_saver_image_format_summary_on
import tachiyomi.i18n.sy.data_saver_image_quality
import tachiyomi.i18n.sy.data_saver_image_quality_summary
import tachiyomi.i18n.sy.data_saver_server_summary
import tachiyomi.i18n.sy.data_saver_summary
import tachiyomi.i18n.sy.wsrv
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.compat.localized
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.collectAsState
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.exclude_from_the_data_saver
import zoukan.i18n.desktop.excluded
import zoukan.i18n.desktop.excluded_sources

/**
 * Settings > Data saver, as the data saver group of the Android app's Advanced settings: pages
 * load through Bandwidth Hero or wsrv.nl, recompressed. Android excludes a source from its long
 * press menu in Browse; here the excluded sources are picked in this section.
 */
fun LazyListScope.dataSaverSettings() {
    settingsGroup(localized(SYMR.strings.data_saver))
    item(key = "data-saver-settings") { DataSaverSettings() }
}

@Composable
private fun DataSaverSettings() {
    val preferences = remember { Injekt.get<SourcePreferences>() }
    val dataSaver by preferences.dataSaver().collectAsState()
    val server by preferences.dataSaverServer().collectAsState()
    val excluded by preferences.dataSaverExcludedSources().collectAsState()
    var serverDialog by remember { mutableStateOf(false) }
    var sourcesDialog by remember { mutableStateOf(false) }
    val on = dataSaver != DataSaver.NONE

    Column {
        ChoiceSetting(
            localized(SYMR.strings.data_saver),
            dataSaver,
            listOf(
                DataSaver.NONE to localized(MR.strings.disabled),
                DataSaver.BANDWIDTH_HERO to localized(SYMR.strings.bandwidth_hero),
                DataSaver.WSRV_NL to localized(SYMR.strings.wsrv),
            ),
            subtitle = localized(SYMR.strings.data_saver_summary),
        ) { preferences.dataSaver().set(it) }
        SettingRow(
            localized(SYMR.strings.bandwidth_data_saver_server),
            server.ifBlank { localized(SYMR.strings.data_saver_server_summary) },
            enabled = dataSaver == DataSaver.BANDWIDTH_HERO,
            onClick = { serverDialog = true },
        )
        SwitchSetting(
            localized(SYMR.strings.data_saver_downloader),
            checked = preferences.dataSaverDownloader().collect(),
            enabled = on,
        ) { preferences.dataSaverDownloader().set(it) }
        SwitchSetting(
            localized(SYMR.strings.data_saver_ignore_jpeg),
            checked = preferences.dataSaverIgnoreJpeg().collect(),
            enabled = on,
        ) { preferences.dataSaverIgnoreJpeg().set(it) }
        SwitchSetting(
            localized(SYMR.strings.data_saver_ignore_gif),
            checked = preferences.dataSaverIgnoreGif().collect(),
            enabled = on,
        ) { preferences.dataSaverIgnoreGif().set(it) }
        val quality by preferences.dataSaverImageQuality().collectAsState()
        ChoiceSetting(
            localized(SYMR.strings.data_saver_image_quality),
            quality,
            listOf(10, 20, 40, 50, 70, 80, 90, 95).map { it to "$it%" },
            subtitle = localized(SYMR.strings.data_saver_image_quality_summary),
            enabled = on,
        ) { preferences.dataSaverImageQuality().set(it) }
        val jpeg = preferences.dataSaverImageFormatJpeg().collect()
        SwitchSetting(
            localized(SYMR.strings.data_saver_image_format),
            localized(if (jpeg) SYMR.strings.data_saver_image_format_summary_on else SYMR.strings.data_saver_image_format_summary_off),
            checked = jpeg,
            enabled = on,
        ) { preferences.dataSaverImageFormatJpeg().set(it) }
        SwitchSetting(
            localized(SYMR.strings.data_saver_color_bw),
            checked = preferences.dataSaverColorBW().collect(),
            enabled = dataSaver == DataSaver.BANDWIDTH_HERO,
        ) { preferences.dataSaverColorBW().set(it) }
        SettingRow(
            localized(DMR.strings.excluded_sources),
            if (excluded.isEmpty()) localized(MR.strings.none) else localized(DMR.strings.excluded, excluded.size),
            enabled = on,
            onClick = { sourcesDialog = true },
        )
    }

    if (serverDialog) {
        var text by remember { mutableStateOf(server) }
        // Bandwidth Hero servers are often on the local network: plain http is warned about, not refused
        val verdict = ServerAddress.check(text)
        val valid = verdict != ServerAddress.Verdict.Invalid
        val focus = remember { FocusRequester() }

        fun submitServer() {
            if (valid) {
                preferences.dataSaverServer().set(text.trim())
                serverDialog = false
            }
        }

        AlertDialog(
            onDismissRequest = { serverDialog = false },
            title = { Text(localized(SYMR.strings.bandwidth_data_saver_server)) },
            text = {
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                Column {
                    OutlinedTextField(
                        text,
                        { text = it },
                        singleLine = true,
                        isError = !valid,
                        label = { Text("https://…") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitServer() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focus)
                            .onEnterAction(valid, ::submitServer),
                    )
                    AddressNote(verdict, refusePlainHttp = false)
                }
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = ::submitServer) { Text(localized(MR.strings.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { serverDialog = false }) { Text(localized(MR.strings.action_cancel)) } },
        )
    }

    if (sourcesDialog) {
        val sources = remember {
            Injekt.get<SourceManager>().getOnlineSources().sortedBy { it.toString().lowercase() }
        }
        AlertDialog(
            onDismissRequest = { sourcesDialog = false },
            title = { Text(localized(DMR.strings.exclude_from_the_data_saver)) },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    items(sources, key = { it.id }) { source ->
                        val id = source.id.toString()
                        SwitchSetting(source.toString(), checked = id in excluded) { exclude ->
                            preferences.dataSaverExcludedSources().set(if (exclude) excluded + id else excluded - id)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { sourcesDialog = false }) { Text(localized(MR.strings.action_ok)) } },
        )
    }
}

@Composable
private fun tachiyomi.core.common.preference.Preference<Boolean>.collect(): Boolean {
    val value by collectAsState()
    return value
}
