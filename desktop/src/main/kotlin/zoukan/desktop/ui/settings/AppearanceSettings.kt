package zoukan.desktop.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.materialkolor.PaletteStyle
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.domain.ui.model.ThemeMode
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.browse
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.kmk.action_confirm_color
import tachiyomi.i18n.kmk.custom_theme_palette_bubblegum
import tachiyomi.i18n.kmk.custom_theme_palette_casual
import tachiyomi.i18n.kmk.custom_theme_palette_cathode
import tachiyomi.i18n.kmk.custom_theme_palette_lcd
import tachiyomi.i18n.kmk.custom_theme_palette_night_at_the_beach
import tachiyomi.i18n.kmk.custom_theme_palette_outrun
import tachiyomi.i18n.kmk.custom_theme_palette_patagonia
import tachiyomi.i18n.kmk.custom_theme_palette_pico
import tachiyomi.i18n.kmk.custom_theme_palette_pop
import tachiyomi.i18n.kmk.custom_theme_palette_raspberry
import tachiyomi.i18n.kmk.custom_theme_palette_spectral
import tachiyomi.i18n.kmk.custom_theme_palette_springfield
import tachiyomi.i18n.kmk.custom_theme_palette_sunset
import tachiyomi.i18n.kmk.pref_custom_theme_style
import tachiyomi.i18n.kmk.pref_panorama_cover
import tachiyomi.i18n.kmk.pref_panorama_cover_flow
import tachiyomi.i18n.kmk.pref_panorama_cover_flow_summary
import tachiyomi.i18n.kmk.pref_panorama_cover_summary
import tachiyomi.i18n.kmk.pref_theme_cover_based
import tachiyomi.i18n.kmk.pref_theme_cover_based_style
import tachiyomi.i18n.kmk.pref_theme_cover_based_style_content
import tachiyomi.i18n.kmk.pref_theme_cover_based_style_expressive
import tachiyomi.i18n.kmk.pref_theme_cover_based_style_fidelity
import tachiyomi.i18n.kmk.pref_theme_cover_based_style_neutral
import tachiyomi.i18n.kmk.pref_theme_cover_based_style_rainbow
import tachiyomi.i18n.kmk.pref_theme_cover_based_style_vibrant
import tachiyomi.i18n.kmk.theme_cloudflare
import tachiyomi.i18n.kmk.theme_doom
import tachiyomi.i18n.kmk.theme_matrix
import tachiyomi.i18n.kmk.theme_mocha
import tachiyomi.i18n.kmk.theme_sapphire
import tachiyomi.i18n.label_default
import tachiyomi.i18n.pref_app_theme
import tachiyomi.i18n.pref_category_appearance
import tachiyomi.i18n.pref_dark_theme_pure_black
import tachiyomi.i18n.pref_date_format
import tachiyomi.i18n.pref_display_images_description
import tachiyomi.i18n.pref_reader_navigation
import tachiyomi.i18n.pref_relative_format
import tachiyomi.i18n.sy.SYMR
import tachiyomi.i18n.sy.toggle_expand_search_filters
import tachiyomi.i18n.theme_catppuccin
import tachiyomi.i18n.theme_dark
import tachiyomi.i18n.theme_greenapple
import tachiyomi.i18n.theme_lavender
import tachiyomi.i18n.theme_light
import tachiyomi.i18n.theme_midnightdusk
import tachiyomi.i18n.theme_monochrome
import tachiyomi.i18n.theme_nord
import tachiyomi.i18n.theme_strawberrydaiquiri
import tachiyomi.i18n.theme_system
import tachiyomi.i18n.theme_tako
import tachiyomi.i18n.theme_tealturquoise
import tachiyomi.i18n.theme_tidalwave
import tachiyomi.i18n.theme_yinyang
import tachiyomi.i18n.theme_yotsuba
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.compat.localized
import zoukan.desktop.ui.common.Corners
import zoukan.desktop.ui.common.Dates
import zoukan.desktop.ui.common.LazyRow
import zoukan.desktop.ui.common.Spacing
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.common.colorScheme
import zoukan.desktop.ui.common.pickableThemes
import zoukan.desktop.ui.common.verticalScrollWithBar
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.always_show_navigation_labels
import zoukan.i18n.desktop.brightness
import zoukan.i18n.desktop.cotton_candy
import zoukan.i18n.desktop.custom_2
import zoukan.i18n.desktop.custom_color
import zoukan.i18n.desktop.entry_page
import zoukan.i18n.desktop.fruit_salad
import zoukan.i18n.desktop.hex
import zoukan.i18n.desktop.hidden
import zoukan.i18n.desktop.hue
import zoukan.i18n.desktop.otherwise_only_the_open_tabs
import zoukan.i18n.desktop.page_preview_rows
import zoukan.i18n.desktop.saturation
import zoukan.i18n.desktop.show_history_button
import zoukan.i18n.desktop.show_updates_button
import zoukan.i18n.desktop.the_color_the_custom_theme_is
import zoukan.i18n.desktop.today_instead_of
import zoukan.i18n.desktop.tonal_spot
import java.time.LocalDate

/**
 * Settings > Appearance, as the Android app's SettingsAppearanceScreen: theme mode, color scheme,
 * custom color and its style, pure black, date format, relative timestamps and the navigation
 * options. Every setting is the Android one (UiPreferences), so backups carry them both ways.
 */
fun LazyListScope.appearanceSettings() {
    settingsGroup(localized(MR.strings.pref_category_appearance))
    item(key = "appearance-theme") { ThemeSection() }
    item(key = "appearance-display") { DisplaySection() }
    // ZOUKAN -->
    // One "Entry page" group: a header's key is its id (the title by default), and two with one key
    // crash the list, so a second group with the same title needs its own id
    settingsGroup(localized(DMR.strings.entry_page))
    item(key = "appearance-manga-info") { MangaInfoSection() }
    item(key = "appearance-previews") {
        val ui = remember { Injekt.get<UiPreferences>() }
        SliderPreference(localized(DMR.strings.page_preview_rows), ui.previewsRowCount(), 0..10) { if (it == 0) localized(DMR.strings.hidden) else "$it" }
    }
    // ZOUKAN <--
    settingsGroup(localized(MR.strings.pref_reader_navigation))
    item(key = "appearance-navigation") { NavigationSection() }
    // ZOUKAN -->
    // KMK's panorama covers in the feed and global search rows (Android: Appearance > fork settings)
    settingsGroup(localized(MR.strings.browse))
    item(key = "appearance-panorama-cover-flow") {
        val ui = remember { Injekt.get<UiPreferences>() }
        SwitchPreference(localized(KMR.strings.pref_panorama_cover_flow), ui.usePanoramaCoverFlow(), localized(KMR.strings.pref_panorama_cover_flow_summary))
    }
    // SY's "Expand all search filters by default" (Android: Appearance > fork settings)
    item(key = "appearance-expand-filters") {
        val ui = remember { Injekt.get<UiPreferences>() }
        SwitchPreference(localized(SYMR.strings.toggle_expand_search_filters), ui.expandFilters())
    }
    // ZOUKAN <--
}

@Composable
internal fun ThemeSection() {
    val ui = remember { Injekt.get<UiPreferences>() }
    val mode by ui.themeMode().collectAsState()
    val theme by ui.appTheme().collectAsState()
    val amoled by ui.themeDarkAmoled().collectAsState()
    val seed by ui.colorTheme().collectAsState()
    val style by ui.customThemeStyle().collectAsState()
    var pickingColor by remember { mutableStateOf(false) }
    val dark = when (mode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
    }
    // Android's "Dynamic" is the default there; desktops have no wallpaper colors, so it is "Default"
    val shownTheme = if (theme == AppTheme.MONET) AppTheme.DEFAULT else theme

    Column {
        SettingRow(localized(MR.strings.pref_app_theme))
        Row(Modifier.padding(horizontal = Spacing.SettingsRowInset), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(ThemeMode.SYSTEM to localized(MR.strings.theme_system), ThemeMode.LIGHT to localized(MR.strings.theme_light), ThemeMode.DARK to localized(MR.strings.theme_dark)).forEach { (value, label) ->
                FilterChip(selected = mode == value, onClick = { ui.themeMode().set(value) }, label = { Text(label) })
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = Spacing.SettingsRowInset, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            scrollbarModifier = Modifier.testTag("theme-row-scrollbar").padding(horizontal = Spacing.SettingsRowInset),
        ) {
            items(pickableThemes, key = { it.name }) { appTheme ->
                ThemePreview(
                    appTheme = appTheme,
                    label = themeLabel(appTheme),
                    selected = appTheme == shownTheme,
                    dark = dark,
                    amoled = amoled,
                    seed = seed,
                    style = style,
                    onClick = { ui.appTheme().set(appTheme) },
                )
            }
        }
        SettingRow(
            localized(DMR.strings.custom_color),
            localized(DMR.strings.the_color_the_custom_theme_is),
            enabled = shownTheme == AppTheme.CUSTOM,
            onClick = { pickingColor = true },
        ) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(seed)))
        }
        ChoiceSetting(
            localized(KMR.strings.pref_custom_theme_style),
            style,
            PaletteStyle.entries.map { it to paletteStyleLabel(it) },
            enabled = shownTheme == AppTheme.CUSTOM,
        ) { ui.customThemeStyle().set(it) }
        SwitchSetting(localized(MR.strings.pref_dark_theme_pure_black), checked = amoled, enabled = mode != ThemeMode.LIGHT) { ui.themeDarkAmoled().set(it) }
    }
    if (pickingColor) {
        ColorPickerDialog(
            initial = Color(seed),
            onDismiss = { pickingColor = false },
            onPick = {
                ui.colorTheme().set(it.toArgb())
                pickingColor = false
            },
        )
    }
}

// ZOUKAN -->
/**
 * Android's "Manga info" group: the entry page in its cover's colors and their style, and a wide
 * cover shown as a panorama.
 */
@Composable
private fun MangaInfoSection() {
    val ui = remember { Injekt.get<UiPreferences>() }
    val coverBased by ui.themeCoverBased().collectAsState()
    val style by ui.themeCoverBasedStyle().collectAsState()
    Column {
        SwitchSetting(localized(KMR.strings.pref_theme_cover_based), checked = coverBased) { ui.themeCoverBased().set(it) }
        ChoiceSetting(
            localized(KMR.strings.pref_theme_cover_based_style),
            style,
            PaletteStyle.entries.map { it to paletteStyleLabel(it) },
            enabled = coverBased,
        ) { ui.themeCoverBasedStyle().set(it) }
        // KMK's "Panorama Cover": the entry page shows a wide cover wide
        SwitchPreference(localized(KMR.strings.pref_panorama_cover), ui.usePanoramaCoverMangaInfo(), localized(KMR.strings.pref_panorama_cover_summary))
    }
}
// ZOUKAN <--

@Composable
private fun ThemePreview(
    appTheme: AppTheme,
    label: String,
    selected: Boolean,
    dark: Boolean,
    amoled: Boolean,
    seed: Int,
    style: PaletteStyle,
    onClick: () -> Unit,
) {
    val scheme = remember(appTheme, dark, amoled, seed, style) { colorScheme(appTheme, dark, amoled, seed, style) }
    Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 96.dp, height = 150.dp)
                .clip(Corners.Large)
                .border(
                    width = if (selected) 3.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    shape = Corners.Large,
                )
                .background(scheme.background)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .semantics { contentDescription = label }
                .padding(8.dp),
        ) {
            // A miniature screen: top bar, a cover with badges, and the navigation bar
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(10.dp).clip(Corners.Small).background(scheme.onSurface.copy(alpha = 0.6f)))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.size(width = 44.dp, height = 60.dp).clip(Corners.Medium).background(scheme.onSurface.copy(alpha = 0.15f))) {
                    Row(Modifier.padding(4.dp)) {
                        Box(Modifier.size(width = 10.dp, height = 8.dp).background(scheme.tertiary))
                        Box(Modifier.size(width = 10.dp, height = 8.dp).background(scheme.secondary))
                    }
                }
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().clip(Corners.Medium)
                    .background(scheme.surfaceContainer).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                Box(Modifier.size(width = 16.dp, height = 8.dp).clip(CircleShape).background(scheme.secondaryContainer))
                Box(Modifier.size(8.dp).clip(CircleShape).background(scheme.onSurfaceVariant.copy(alpha = 0.6f)))
                Box(Modifier.size(8.dp).clip(CircleShape).background(scheme.onSurfaceVariant.copy(alpha = 0.6f)))
            }
            if (selected) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).size(20.dp),
                )
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** A color picker for the custom theme: hue, saturation and value sliders, a hex field and presets. */
@Composable
private fun ColorPickerDialog(initial: Color, onDismiss: () -> Unit, onPick: (Color) -> Unit) {
    fun formatHex(c: Color): String = "%06X".format(c.toArgb() and 0xFFFFFF)

    fun parseHexRgb(value: String): Int? =
        value.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c in 'A'..'F' } }?.toIntOrNull(16)

    val hsv = remember {
        FloatArray(3).also { java.awt.Color.RGBtoHSB((initial.red * 255).toInt(), (initial.green * 255).toInt(), (initial.blue * 255).toInt(), it) }
    }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var saturation by remember { mutableFloatStateOf(hsv[1]) }
    var value by remember { mutableFloatStateOf(hsv[2]) }
    val color = Color(java.awt.Color.HSBtoRGB(hue, saturation, value) or (0xFF shl 24))
    var hex by remember { mutableStateOf(formatHex(initial)) }
    var hexSource by remember { mutableStateOf(false) }
    val parsedHex = parseHexRgb(hex)
    val hexValid = parsedHex != null
    val activeColor = if (hexSource && parsedHex != null) Color(parsedHex or (0xFF shl 24)) else color

    fun updateHsvFromColor(c: Color) {
        val out = FloatArray(3)
        java.awt.Color.RGBtoHSB((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), out)
        hue = out[0]
        saturation = out[1]
        value = out[2]
    }

    fun updateFromSliders(newHue: Float = hue, newSaturation: Float = saturation, newValue: Float = value) {
        hue = newHue
        saturation = newSaturation
        value = newValue
        hexSource = false
        hex = formatHex(Color(java.awt.Color.HSBtoRGB(newHue, newSaturation, newValue) or (0xFF shl 24)))
    }

    fun pickPreset(c: Color) {
        updateHsvFromColor(c)
        hexSource = false
        hex = formatHex(c)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(DMR.strings.custom_color)) },
        text = {
            Column(Modifier.width(360.dp).verticalScrollWithBar()) {
                Box(Modifier.fillMaxWidth().height(56.dp).clip(Corners.Large).background(activeColor))
                Spacer(Modifier.height(12.dp))
                Text(localized(DMR.strings.hue), style = MaterialTheme.typography.labelMedium)
                Slider(hue, { updateFromSliders(newHue = it) }, Modifier.semantics { contentDescription = localized(DMR.strings.hue) }, valueRange = 0f..1f)
                Text(localized(DMR.strings.saturation), style = MaterialTheme.typography.labelMedium)
                Slider(saturation, { updateFromSliders(newSaturation = it) }, Modifier.semantics { contentDescription = localized(DMR.strings.saturation) }, valueRange = 0f..1f)
                Text(localized(DMR.strings.brightness), style = MaterialTheme.typography.labelMedium)
                Slider(value, { updateFromSliders(newValue = it) }, Modifier.semantics { contentDescription = localized(DMR.strings.brightness) }, valueRange = 0f..1f)
                OutlinedTextField(
                    hex,
                    { text ->
                        val cleaned = text.removePrefix("#").take(6).uppercase()
                        hex = cleaned
                        parseHexRgb(cleaned)?.let { rgb ->
                            hexSource = true
                            updateHsvFromColor(Color(rgb or (0xFF shl 24)))
                        }
                    },
                    singleLine = true,
                    isError = !hexValid,
                    label = { Text(localized(DMR.strings.hex)) },
                    prefix = { Text("#") },
                )
                // KMK's palettes (ThemeColorPickerWidget): a color picks it into the sliders
                Column(Modifier.heightIn(max = 240.dp).verticalScrollWithBar()) {
                    themePalettes.forEach { (name, colors) ->
                        Text(
                            localized(name),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            colors.forEach { preset ->
                                Box(
                                    Modifier.size(32.dp).clip(Corners.Small).background(Color(preset))
                                        .clickable(role = Role.Button) { pickPreset(Color(preset)) }
                                        .semantics { contentDescription = "#%06X".format(preset and 0xFFFFFF) }
                                        .testTag("theme-palette-%08X".format(preset)),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = hexValid, onClick = { onPick(activeColor) }) { Text(localized(KMR.strings.action_confirm_color)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

/** KMK's custom theme palettes, in its order (ThemeColorPickerWidget's colorsPalette). */
private val themePalettes: List<Pair<StringResource, List<Int>>> = listOf(
    KMR.strings.custom_theme_palette_sunset to listOf(0xFF3e9cbf, 0xFFa7ecf2, 0xFFf2c43d, 0xFFf17c37, 0xFFf26d50),
    KMR.strings.custom_theme_palette_outrun to listOf(0xFFfffc40, 0xFFfaba61, 0xFFff8172, 0xFFff2fa9, 0xFF3a579a),
    KMR.strings.custom_theme_palette_raspberry to listOf(0xFF730517, 0xFFf44560, 0xFF44d1df, 0xFF32a4a7, 0xFF1e7069),
    KMR.strings.custom_theme_palette_cathode to listOf(0xFFa8216b, 0xFFf1184c, 0xFFf36943, 0xFFf7dc66, 0xFF2e9599),
    KMR.strings.custom_theme_palette_bubblegum to listOf(0xFFf8cd82, 0xFFf65b74, 0xFFf72078, 0xFF23b0bd, 0xFF0df7db),
    KMR.strings.custom_theme_palette_springfield to listOf(0xFF89d1dc, 0xFFf89cfa, 0xFFc386f1, 0xFFf0d689, 0xFFaff28b),
    KMR.strings.custom_theme_palette_spectral to listOf(0xFF471337, 0xFFb13254, 0xFFff5349, 0xFFff7249, 0xFFff9248),
    KMR.strings.custom_theme_palette_night_at_the_beach to listOf(0xFF262335, 0xFF503c52, 0xFF9f6c66, 0xFFd4896a, 0xFFffbb6c),
    KMR.strings.custom_theme_palette_casual to listOf(0xFF4f6a8f, 0xFF88a2bc, 0xFFf0dbb0, 0xFFefb680, 0xFFd99477),
    KMR.strings.custom_theme_palette_patagonia to listOf(0xFF202e32, 0xFF85937a, 0xFF586c5c, 0xFFa9af90, 0xFFdfdcb9),
    KMR.strings.custom_theme_palette_lcd to listOf(0xFF0f370e, 0xFF30622f, 0xFF8bad0d, 0xFF9bbc0e),
    KMR.strings.custom_theme_palette_pop to listOf(0xFF00ff3f, 0xFF35b5ff, 0xFFff479c, 0xFFfffb38),
    KMR.strings.custom_theme_palette_pico to listOf(
        0xFF1d2b53, 0xFF7e2453, 0xFF008751, 0xFFab5236, 0xFF5f574e, 0xFFc2c3c7, 0xFFff004d,
        0xFFffa300, 0xFFffec27, 0xFF00e536, 0xFF29aeff, 0xFF83769c, 0xFFff77a8, 0xFFffcdaa,
    ),
).map { (name, colors) -> name to colors.map { it.toInt() } }

@Composable
private fun DisplaySection() {
    val ui = remember { Injekt.get<UiPreferences>() }
    val now = remember { LocalDate.now() }
    val format by ui.dateFormat().collectAsState()
    Column {
        ChoiceSetting(
            localized(MR.strings.pref_date_format),
            format,
            Dates.formats.map { pattern -> pattern to "${pattern.ifEmpty { localized(MR.strings.label_default) }} (${Dates.format(now, pattern)})" },
        ) { ui.dateFormat().set(it) }
        SwitchPreference(
            localized(MR.strings.pref_relative_format),
            ui.relativeTime(),
            localized(DMR.strings.today_instead_of, Dates.format(now, format)),
        )
        // ZOUKAN -->
        // Android's "Render images in manga descriptions", for the entry page's description
        SwitchPreference(localized(MR.strings.pref_display_images_description), ui.imagesInDescription())
        // ZOUKAN <--
    }
}

@Composable
private fun NavigationSection() {
    val ui = remember { Injekt.get<UiPreferences>() }
    Column {
        SwitchPreference(localized(DMR.strings.show_updates_button), ui.showNavUpdates())
        SwitchPreference(localized(DMR.strings.show_history_button), ui.showNavHistory())
        SwitchPreference(localized(DMR.strings.always_show_navigation_labels), ui.bottomBarLabels(), localized(DMR.strings.otherwise_only_the_open_tabs))
    }
}

/** The Android app's English theme names. */
fun themeLabel(theme: AppTheme): String = when (theme) {
    AppTheme.DEFAULT, AppTheme.MONET -> localized(MR.strings.label_default)
    AppTheme.CUSTOM -> localized(DMR.strings.custom_2)
    AppTheme.COTTONCANDY -> localized(DMR.strings.cotton_candy)
    AppTheme.MOCHA -> localized(KMR.strings.theme_mocha)
    AppTheme.CATPPUCCIN -> localized(MR.strings.theme_catppuccin)
    AppTheme.GREEN_APPLE -> localized(MR.strings.theme_greenapple)
    AppTheme.LAVENDER -> localized(MR.strings.theme_lavender)
    AppTheme.MIDNIGHT_DUSK -> localized(MR.strings.theme_midnightdusk)
    AppTheme.NORD -> localized(MR.strings.theme_nord)
    AppTheme.STRAWBERRY_DAIQUIRI -> localized(MR.strings.theme_strawberrydaiquiri)
    AppTheme.TAKO -> localized(MR.strings.theme_tako)
    AppTheme.TEALTURQUOISE -> localized(MR.strings.theme_tealturquoise)
    AppTheme.TIDAL_WAVE -> localized(MR.strings.theme_tidalwave)
    AppTheme.YINYANG -> localized(MR.strings.theme_yinyang)
    AppTheme.YOTSUBA -> localized(MR.strings.theme_yotsuba)
    AppTheme.MONOCHROME -> localized(MR.strings.theme_monochrome)
    AppTheme.CLOUDFLARE -> localized(KMR.strings.theme_cloudflare)
    AppTheme.DOOM -> localized(KMR.strings.theme_doom)
    AppTheme.MATRIX -> localized(KMR.strings.theme_matrix)
    AppTheme.SAPPHIRE -> localized(KMR.strings.theme_sapphire)
    else -> theme.name
}

internal fun paletteStyleLabel(style: PaletteStyle): String = when (style) {
    PaletteStyle.TonalSpot -> localized(DMR.strings.tonal_spot)
    PaletteStyle.Neutral -> localized(KMR.strings.pref_theme_cover_based_style_neutral)
    PaletteStyle.Vibrant -> localized(KMR.strings.pref_theme_cover_based_style_vibrant)
    PaletteStyle.Expressive -> localized(KMR.strings.pref_theme_cover_based_style_expressive)
    PaletteStyle.Rainbow -> localized(KMR.strings.pref_theme_cover_based_style_rainbow)
    PaletteStyle.FruitSalad -> localized(DMR.strings.fruit_salad)
    PaletteStyle.Monochrome -> localized(MR.strings.theme_monochrome)
    PaletteStyle.Fidelity -> localized(KMR.strings.pref_theme_cover_based_style_fidelity)
    PaletteStyle.Content -> localized(KMR.strings.pref_theme_cover_based_style_content)
}
