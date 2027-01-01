package tv.cleanyour.ui.design.component

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import tv.cleanyour.core.flows.CustomLauncherOverrides
import tv.cleanyour.core.flows.LookEdit
import tv.cleanyour.core.spec.HighlightChoice
import tv.cleanyour.core.spec.LookKeys
import tv.cleanyour.ui.design.R
import tv.cleanyour.ui.design.theme.CytTheme

private data class SyncedSettingItem(
    val key: String,
    val type: String, // "bool", "int", or "string"
    val defaultValue: String = "",
    val description: String = "",
)

private val FALLBACK_SETTINGS = listOf(
    SyncedSettingItem("columns", "int", "4", "Tiles per row on Home (1 to 8)."),
    SyncedSettingItem("rows_below_dock", "int", "1", "Grid rows visible under the dock."),
    SyncedSettingItem("sky_intensity", "int", "0", "Time-of-day sky backdrop strength (0 to 100)."),
    SyncedSettingItem("wallpaper_dim", "int", "0", "Darken wallpaper behind tiles (0 to 90)."),
    SyncedSettingItem("dock_opacity", "int", "100", "Dock band opacity percentage (30 to 100)."),
    SyncedSettingItem("dock_glass", "bool", "false", "Frosted glass dock band."),
    SyncedSettingItem("dock_band", "bool", "true", "Show dock background band."),
    SyncedSettingItem("dock_title", "bool", "true", "Show focused app name above the dock."),
    SyncedSettingItem("ambient_glow", "bool", "true", "Ambient color glow behind Home."),
    SyncedSettingItem("app_glow", "bool", "true", "Glow matching the focused app icon."),
    SyncedSettingItem("glass_style", "string", "glass", "Focus highlight style (glass, rim, halo)."),
    SyncedSettingItem("icon_only_buttons", "bool", "false", "Icon-only top bar buttons."),
    SyncedSettingItem("icon_only_inputs", "bool", "false", "Icon-only Inputs button."),
    SyncedSettingItem("wifi_status_color", "bool", "false", "Color Wi-Fi icon by connection status."),
    SyncedSettingItem("show_labels", "bool", "false", "Show app labels under tiles."),
    SyncedSettingItem("show_greeting", "bool", "true", "Show time-of-day greeting."),
    SyncedSettingItem("header_white", "bool", "false", "Pure white header text."),
    SyncedSettingItem("tile_menu", "bool", "false", "Enable tile context menu on long press."),
    SyncedSettingItem("fade_rows", "bool", "false", "Fade unfocused rows slightly."),
    SyncedSettingItem("focus_overshoot", "bool", "false", "Subtle bounce animation on focus."),
    SyncedSettingItem("advanced_effects", "bool", "false", "Enable richer shader/blur effects."),
    SyncedSettingItem("app_library", "bool", "false", "Show App Library pill after the last row."),
    SyncedSettingItem("uniform_tiles", "bool", "false", "Render uniform icon-on-card tiles."),
    SyncedSettingItem("background_color", "string", "#000000", "Hex background color behind Home."),
    SyncedSettingItem("accent_color", "string", "", "Hex accent color override."),
)

private fun loadSyncedSettings(context: Context): List<SyncedSettingItem> {
    val raw = runCatching {
        context.assets.open("bundled/settings-index.json").bufferedReader().use { it.readText() }
    }.getOrNull() ?: return FALLBACK_SETTINGS

    return runCatching {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("settings") ?: return@runCatching FALLBACK_SETTINGS
        val parsed = mutableListOf<SyncedSettingItem>()
        val seen = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val el = arr.opt(i) ?: continue
            val item = when (el) {
                is String -> SyncedSettingItem(key = el, type = guessType(el, ""))
                is JSONObject -> {
                    val key = el.optString("key").ifBlank { el.optString("name") }
                    if (key.isBlank()) continue
                    val def = if (el.has("default") && !el.isNull("default")) el.opt("default")?.toString().orEmpty() else ""
                    val rawType = el.optString("type").lowercase()
                    val normType = when {
                        rawType.contains("bool") -> "bool"
                        rawType.contains("int") || rawType.contains("num") || rawType.contains("float") -> "int"
                        rawType.contains("str") || rawType.contains("color") || rawType.contains("enum") -> "string"
                        else -> guessType(key, def)
                    }
                    val desc = el.optString("description").ifBlank { el.optString("summary") }
                    SyncedSettingItem(key = key, type = normType, defaultValue = def, description = desc)
                }
                else -> continue
            }
            if (seen.add(item.key)) parsed.add(item)
        }
        if (parsed.isEmpty()) FALLBACK_SETTINGS else parsed.sortedBy { it.key }
    }.getOrDefault(FALLBACK_SETTINGS)
}

private fun guessType(key: String, defaultValue: String): String {
    if (defaultValue == "true" || defaultValue == "false") return "bool"
    if (defaultValue.toIntOrNull() != null) return "int"
    return when {
        key.startsWith("show_") || key.startsWith("hide_") || key.startsWith("dock_glass") ||
            key.startsWith("dock_band") || key.startsWith("icon_only_") || key.endsWith("_enabled") -> "bool"
        key.endsWith("_minutes") || key.endsWith("_opacity") || key.endsWith("_dim") ||
            key.endsWith("_intensity") || key == "columns" || key == "rows_below_dock" -> "int"
        else -> "string"
    }
}

@Composable
internal fun ColumnScope.LookAdvancedPage(state: LookEditorState, onEdit: (LookEdit) -> Unit, onCopied: (String) -> Unit) {
    val keys = state.keyNames
    LookBody(stringResource(R.string.cyt_look_adv_lead), Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 16.dp))
    val r = state.rows
    if (r != null) {
        if (r.lift.visible) {
            ListGroup {
                LookSwitchRow(
                    stringResource(R.string.cyt_look_lift), r.lift.enabled && r.lift.value == true, { onEdit(LookEdit.SetLift(it)) },
                    description = stringResource(R.string.cyt_look_lift_desc), enabled = r.lift.enabled,
                    lines = listOfNotNull(r.lift.reason?.takeUnless { r.lift.enabled }?.let { reasonText(it) }),
                    warning = r.liftSlowRamMb?.let { lookMsg(R.string.cyt_look_lift_low_memory, "size" to memoryWords(it)) },
                    keyName = KEY_NAMES["lift"].takeIf { keys },
                )
            }
        }
        val x = ExtraRows(state)
        if (x.highlight) {
            LookSublabel(stringResource(R.string.cyt_look_highlight))
            LookRadioList(
                listOf(
                    RadioChoice(HighlightChoice.GLASS.id, stringResource(R.string.cyt_look_highlight_glass), stringResource(R.string.cyt_look_highlight_glass_desc)),
                    RadioChoice(HighlightChoice.RIM.id, stringResource(R.string.cyt_look_highlight_rim), stringResource(R.string.cyt_look_highlight_rim_desc)),
                    RadioChoice(HighlightChoice.HALO.id, stringResource(R.string.cyt_look_highlight_halo), stringResource(R.string.cyt_look_highlight_halo_desc)),
                ),
                x.acting.highlight.id, { id -> HighlightChoice.entries.firstOrNull { it.id == id }?.let { h -> x.edit(onEdit) { copy(highlight = h) } } },
                keyName = KEY_NAMES["highlight"].takeIf { keys },
            )
        }
        val seeTitle = stringResource(R.string.cyt_look_see_amount)
        LookSublabel(seeTitle)
        val options = LookKeys.SEE_THROUGH.map { v ->
            val label = lookMsg(R.string.cyt_look_percent, "value" to v)
            SegmentOption(v.toString(), label, label)
        }
        val seeReason = r.seeThrough.reason?.let { reasonText(it) }
        SegmentedChoice(
            options, (r.seeThrough.value ?: LookKeys.SEE_THROUGH_DEFAULT).toString(), { onEdit(LookEdit.SetSeeThrough(it.key.toInt())) },
            enabled = r.seeThrough.enabled, disabledReason = seeReason, groupLabel = seeTitle,
        )
        LookBody(
            if (r.seeThrough.enabled) stringResource(R.string.cyt_look_see_amount_desc) else seeReason.orEmpty(),
            Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp),
        )
        if (keys) KeyNameLine(KEY_NAMES.getValue("see"), Modifier.padding(start = 4.dp))
        ListGroup(Modifier.padding(top = 14.dp)) {
            LookSliderRow(
                stringResource(R.string.cyt_look_sky_strength), r.skyStrength.value ?: LookKeys.SKY_STRENGTH_DEFAULT, 20..100, 5,
                { onEdit(LookEdit.SetSkyStrength(it)) }, enabled = r.skyStrength.enabled,
                reason = r.skyStrength.reason?.let { reasonText(it) }, keyName = KEY_NAMES["skyStr"].takeIf { keys },
            )
        }
    }
    ListGroup(Modifier.padding(top = 14.dp)) {
        LookSwitchRow(
            stringResource(R.string.cyt_look_key_names), keys, { onEdit(LookEdit.SetKeyNames(it)) },
            description = stringResource(R.string.cyt_look_key_names_desc), keyName = stringResource(R.string.cyt_look_key_names_phone_only).takeIf { keys },
        )
    }

    // Searchable CleanYourTV settings editor (reads synced bundled/settings-index.json).
    val context = LocalContext.current
    val allSettings = remember(context) { loadSyncedSettings(context) }
    var search by remember { mutableStateOf("") }
    var onlyModified by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val overrides = remember(revision) { CustomLauncherOverrides.allRaw() }
    val filtered = remember(allSettings, search, onlyModified, overrides) {
        val q = search.trim().lowercase()
        allSettings.filter { item ->
            (!onlyModified || item.key in overrides) &&
                (q.isEmpty() || item.key.lowercase().contains(q) || item.description.lowercase().contains(q))
        }
    }
    val c = CytTheme.colors

    LookSection("All CleanYourTV settings (${allSettings.size})")
    LookBody(
        "Search and override synced launcher keys. Changes are included when you tap Put it on the TV.",
        Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
    )
    OutlinedTextField(
        value = search,
        onValueChange = { search = it },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        singleLine = true,
        label = { Text("Search settings") },
    )
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { onlyModified = !onlyModified }) {
            Text(if (onlyModified) "Showing modified (${overrides.size})" else "Filter modified (${overrides.size})")
        }
        if (overrides.isNotEmpty()) {
            TextButton(onClick = { CustomLauncherOverrides.clear(); revision++ }) {
                Text("Reset all")
            }
        }
    }
    ListGroup(Modifier.fillMaxWidth()) {
        val shown = filtered.take(80)
        if (shown.isEmpty()) {
            LookBody("No matching settings.", Modifier.padding(12.dp))
        } else {
            for (item in shown) {
                val rawOverride = overrides[item.key]
                val label = item.key.replace('_', ' ').replaceFirstChar { it.uppercase() }
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(label, color = c.textPrimary, style = CytTheme.type.bodySmall)
                            Text(
                                buildString {
                                    append(item.key)
                                    if (item.description.isNotBlank()) append(" • ").append(item.description)
                                },
                                color = c.textSecondary,
                                style = CytTheme.type.bodySmall,
                            )
                        }
                        if (rawOverride != null) {
                            TextButton(onClick = { CustomLauncherOverrides.remove(item.key); revision++ }) {
                                Text("Reset")
                            }
                        }
                        if (item.type == "bool") {
                            val checked = (rawOverride ?: item.defaultValue).equals("true", ignoreCase = true)
                            Switch(
                                checked = checked,
                                onCheckedChange = {
                                    CustomLauncherOverrides.setBoolean(item.key, it)
                                    revision++
                                },
                            )
                        }
                    }
                    if (item.type != "bool") {
                        var draftText by remember(item.key, rawOverride) {
                            mutableStateOf(rawOverride ?: item.defaultValue)
                        }
                        OutlinedTextField(
                            value = draftText,
                            onValueChange = { next ->
                                draftText = next
                                val trimmed = next.trim()
                                if (trimmed.isEmpty()) {
                                    CustomLauncherOverrides.remove(item.key)
                                } else if (item.type == "int") {
                                    trimmed.toIntOrNull()?.let { CustomLauncherOverrides.setInt(item.key, it) }
                                } else {
                                    CustomLauncherOverrides.setString(item.key, trimmed)
                                }
                                revision++
                            },
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                            singleLine = true,
                            label = {
                                Text(if (item.type == "int") "Number value" else "Text value")
                            },
                        )
                    }
                }
            }
            if (filtered.size > shown.size) {
                LookBody(
                    "Showing first ${shown.size} of ${filtered.size}. Type in search to narrow down.",
                    Modifier.padding(12.dp),
                )
            }
        }
    }

    LookSection(stringResource(R.string.cyt_look_file_title))
    LookBody(stringResource(R.string.cyt_look_file_desc), Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp))
    val copy = rememberCopy()
    val title = stringResource(R.string.cyt_look_file_title)
    val copied = stringResource(R.string.cyt_look_file_copied)
    MonospaceBlock(
        state.settingsFile.lines(), Modifier.fillMaxWidth(), copyLabel = stringResource(R.string.cyt_look_file_copy),
        onCopy = { copy(title, state.fullFile); onCopied(copied) },
    )
    LookBody(stringResource(R.string.cyt_look_not_here), Modifier.padding(start = 4.dp, end = 4.dp, top = 16.dp).align(Alignment.Start))
}
