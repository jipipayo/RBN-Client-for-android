package io.github.jipipayo.rbn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import rbn.core.Band
import rbn.core.Callsigns
import rbn.core.Feed
import rbn.core.RbnEvent

private val MODES = listOf("CW", "RTTY", "FT8", "FT4", "PSK31", "PSK63", "PSK125")
private val CONTINENTS = listOf("EU", "NA", "SA", "AF", "AS", "OC")
private val UTC = DateTimeFormatter.ofPattern("HH:mm'Z'").withZone(ZoneOffset.UTC)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotsScreen(state: UiState, update: ((Settings) -> Settings) -> Unit) {
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    TextButton(onClick = { showFilters = !showFilters }) {
                        Text(stringResource(if (showFilters) R.string.done else R.string.filters))
                    }
                    TextButton(onClick = { showSettings = true }) { Text(stringResource(R.string.settings)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (showFilters) Filters(state, update) else Spots(state)
        }
    }

    val needsCallsign = state.loaded && !Callsigns.isValid(state.settings.callsign)
    if (showSettings || needsCallsign) {
        SettingsDialog(state.settings, canDismiss = !needsCallsign, update) { showSettings = false }
    }
}

@Composable
private fun Spots(state: UiState) {
    val context = LocalContext.current
    state.status.forEach { (feed, event) ->
        val text = when (event) {
            RbnEvent.Connected -> stringResource(R.string.connected)
            RbnEvent.Connecting -> stringResource(R.string.connecting)
            is RbnEvent.Disconnected -> stringResource(R.string.disconnected, event.reason)
            else -> ""
        }
        Small("${feedName(feed)}: $text")
    }
    if (state.loaded && !state.hasCountries) Small(stringResource(R.string.no_cty))
    state.lastUnrecognized?.let { line ->
        Small(stringResource(R.string.unrecognized, state.unrecognizedCount))
        TextButton(onClick = { copy(context, line) }) { Text(stringResource(R.string.copy)) }
    }
    if (state.rows.isEmpty()) {
        Text(stringResource(R.string.waiting), Modifier.padding(16.dp))
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(state.rows) { row ->
            val g = row.group
            ListItem(
                headlineContent = { Text(listOfNotNull(row.flag, g.dx).joinToString(" ")) },
                supportingContent = {
                    val speed = g.spots.last().let { s -> s.speed?.let { "$it ${s.speedUnit}" } }
                    Text(
                        listOfNotNull(
                            row.entity?.name, g.mode, "${g.bestSnrDb} dB", speed,
                            stringResource(R.string.spotters, g.spotterCount),
                        ).joinToString(" · ")
                    )
                },
                trailingContent = {
                    Text(String.format(Locale.US, "%.1f\n%s", g.frequencyKhz, UTC.format(g.lastTime)))
                },
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun Small(text: String) =
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall)

@Composable
private fun feedName(feed: Feed) = stringResource(
    if (feed == Feed.CW_RTTY) R.string.feed_cw else R.string.feed_digital
)

@Composable
private fun Filters(state: UiState, update: ((Settings) -> Settings) -> Unit) {
    val filter = state.settings.filter
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        Chips(R.string.bands, Band.entries, { it.label }, filter.hiddenBands) { band ->
            update { s -> s.copy(filter = s.filter.copy(hiddenBands = s.filter.hiddenBands.toggle(band))) }
        }
        Chips(R.string.modes, MODES, { it }, filter.hiddenModes) { mode ->
            update { s -> s.copy(filter = s.filter.copy(hiddenModes = s.filter.hiddenModes.toggle(mode))) }
        }
        if (state.hasCountries) {
            Chips(R.string.dx_continent, CONTINENTS, { it }, filter.hiddenDxContinents) { c ->
                update { s -> s.copy(filter = s.filter.copy(hiddenDxContinents = s.filter.hiddenDxContinents.toggle(c))) }
            }
            Chips(R.string.spotter_continent, CONTINENTS, { it }, filter.hiddenSpotterContinents) { c ->
                update { s ->
                    s.copy(filter = s.filter.copy(hiddenSpotterContinents = s.filter.hiddenSpotterContinents.toggle(c)))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(title: Int, all: List<T>, label: (T) -> String, hidden: Set<T>, onToggle: (T) -> Unit) {
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { item ->
            FilterChip(selected = item !in hidden, onClick = { onToggle(item) }, label = { Text(label(item)) })
        }
    }
}

@Composable
private fun SettingsDialog(
    settings: Settings,
    canDismiss: Boolean,
    update: ((Settings) -> Settings) -> Unit,
    close: () -> Unit,
) {
    var call by rememberSaveable { mutableStateOf(settings.callsign) }
    var cw by rememberSaveable { mutableStateOf(Feed.CW_RTTY in settings.feeds) }
    var digital by rememberSaveable { mutableStateOf(Feed.DIGITAL in settings.feeds) }

    AlertDialog(
        onDismissRequest = { if (canDismiss) close() },
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Surface(color = androidx.compose.ui.graphics.Color.Transparent) {
                Column {
                    OutlinedTextField(
                        value = call,
                        onValueChange = { call = it.uppercase() },
                        label = { Text(stringResource(R.string.callsign)) },
                        supportingText = { Text(stringResource(R.string.callsign_help)) },
                        singleLine = true,
                    )
                    Text(stringResource(R.string.feeds), style = MaterialTheme.typography.titleSmall)
                    FilterChip(selected = cw, onClick = { cw = !cw }, label = { Text(feedName(Feed.CW_RTTY)) })
                    FilterChip(selected = digital, onClick = { digital = !digital }, label = { Text(feedName(Feed.DIGITAL)) })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = Callsigns.isValid(call) && (cw || digital),
                onClick = {
                    val feeds = setOfNotNull(Feed.CW_RTTY.takeIf { cw }, Feed.DIGITAL.takeIf { digital })
                    update { it.copy(callsign = call.trim(), feeds = feeds) }
                    close()
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = if (canDismiss) {
            { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
        } else null,
    )
}

private fun <T> Set<T>.toggle(item: T) = if (item in this) this - item else this + item

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("RBN", text))
}
