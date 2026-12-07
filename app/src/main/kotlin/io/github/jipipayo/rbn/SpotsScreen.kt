package io.github.jipipayo.rbn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row as LayoutRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import rbn.core.Band
import rbn.core.Callsigns
import rbn.core.Feed
import rbn.core.Maidenhead
import rbn.core.RbnEvent
import rbn.core.ReceiverMap
import rbn.core.Spot
import rbn.core.SpotGroup

private val CHIP_TOUCH_HEIGHT = 40.dp
private val CHIP_GAP = 4.dp
private val NEAR_RADIUS_KM = listOf(250, 500, 1000, 2000)
private val MODES = listOf("CW", "RTTY", "FT8", "FT4", "PSK31", "PSK63", "PSK125")
private val CONTINENTS = listOf("EU", "NA", "SA", "AF", "AS", "OC")
private val UTC = DateTimeFormatter.ofPattern("HH:mm'Z'").withZone(ZoneOffset.UTC)
private val UTC_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotsScreen(
    state: UiState,
    country: (String) -> Country?,
    update: ((Settings) -> Settings) -> Unit,
    setPaused: (Boolean) -> Unit,
    setView: (ListView) -> Unit,
    kmTo: (String) -> Int?,
    receiverMap: (SpotGroup) -> ReceiverMap?,
) {
    var ownOnly by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(ownOnly, search) { setView(ListView(ownOnly, search)) }
    var selected by remember { mutableStateOf<Row?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    if (!showFilters) {
                        TextButton(onClick = { setPaused(!state.paused) }) {
                            Text(stringResource(if (state.paused) R.string.resume else R.string.pause))
                        }
                    }
                    TextButton(onClick = { showFilters = !showFilters }) {
                        Text(stringResource(if (showFilters) R.string.done else R.string.filters))
                    }
                    TextButton(onClick = { showSettings = true }) { Text(stringResource(R.string.settings)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (showFilters) {
                Filters(state, update)
            } else {
                // The two views exclude each other.
                StationBar(
                    ownOnly,
                    search,
                    toggleOwn = { ownOnly = !ownOnly; search = "" },
                    onSearch = { search = it; ownOnly = false },
                )
                Spots(state, ownOnly, search, update) { selected = it }
            }
        }
    }

    selected?.let { previous ->
        // Follow the signal while new reports arrive; keep the last data if it leaves the list.
        val current = state.rows.firstOrNull { it.isSameSignal(previous) } ?: previous
        SideEffect { if (selected != null) selected = current }
        val listenOnly: (String) -> Unit = { spotter ->
            update { s -> s.copy(filter = s.filter.copy(onlySpotters = setOf(spotter))) }
            setPaused(false)
            // Otherwise the chosen receiver would have no effect, as this view ignores the filters.
            ownOnly = false
            selected = null
        }
        SpotDetails(current, country, kmTo, receiverMap, listenOnly) { selected = null }
    }

    val needsCallsign = state.loaded && !Callsigns.isValid(state.settings.callsign)
    if (showSettings || needsCallsign) {
        SettingsDialog(state.settings, canDismiss = !needsCallsign, update) { showSettings = false }
    }
}

@Composable
private fun DoubtfulCall(probably: String) =
    Text(stringResource(R.string.doubtful_call, probably), color = MaterialTheme.colorScheme.error)

@Composable
private fun StationBar(ownOnly: Boolean, search: String, toggleOwn: () -> Unit, onSearch: (String) -> Unit) {
    val focus = LocalFocusManager.current
    LayoutRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = search,
            onValueChange = { onSearch(it.uppercase()) },
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.search_station), maxLines = 1) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Search,
            ),
            // The list filters while typing; the key only has to get the keyboard out of the way.
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            trailingIcon = if (search.isEmpty()) null else {
                { TextButton(onClick = { onSearch("") }) { Text("✕") } }
            },
        )
        FilterChip(selected = ownOnly, onClick = toggleOwn, label = { Text(stringResource(R.string.who_hears_me)) })
    }
}

@Composable
private fun Spots(
    state: UiState,
    ownOnly: Boolean,
    search: String,
    update: ((Settings) -> Settings) -> Unit,
    onSelect: (Row) -> Unit,
) {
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
    val chosen = state.settings.filter.onlySpotters.size
    if (ownOnly) Small(stringResource(R.string.own_help, state.settings.callsign))
    val s = state.settings
    if (s.nearOnly && !ownOnly && Maidenhead.isValid(s.locator)) {
        Small(stringResource(R.string.near_active, s.nearRadiusKm, s.locator))
    }
    if (chosen > 0 && !ownOnly) {
        Small(pluralStringResource(R.plurals.only_spotters, chosen, chosen))
        TextButton(onClick = { update { s -> s.copy(filter = s.filter.copy(onlySpotters = emptySet())) } }) {
            Text(stringResource(R.string.clear_spotters))
        }
    }
    if (state.paused) {
        Small(pluralStringResource(R.plurals.paused, state.newWhilePaused, state.newWhilePaused))
    }
    state.lastUnrecognized?.let { line ->
        Small(stringResource(R.string.unrecognized, state.unrecognizedCount))
        TextButton(onClick = { copy(context, line) }) { Text(stringResource(R.string.copy)) }
    }
    if (state.rows.isEmpty()) {
        val empty = when {
            ownOnly -> stringResource(R.string.own_waiting, state.settings.callsign)
            search.isNotBlank() -> stringResource(R.string.search_waiting)
            else -> stringResource(R.string.waiting)
        }
        Text(empty, Modifier.padding(16.dp))
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(state.rows) { row ->
            val g = row.group
            ListItem(
                modifier = Modifier.clickable { onSelect(row) },
                headlineContent = { Text(listOfNotNull(row.flag, g.dx).joinToString(" ")) },
                supportingContent = {
                    val speed = g.spots.last().let { s -> s.speed?.let { "$it ${s.speedUnit}" } }
                    Column {
                        Text(
                            listOfNotNull(
                                row.entity?.name, g.mode, "${g.bestSnrDb} dB", speed,
                                pluralStringResource(R.plurals.spotters, g.spotterCount, g.spotterCount),
                            ).joinToString(SEPARATOR) { it.keepTogether() }
                        )
                        if (row.near.isNotEmpty()) {
                            Text(
                                stringResource(R.string.near_spotters, row.near.size, row.near.maxOf { it.spot.snrDb }),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        row.probably?.let { DoubtfulCall(it) }
                    }
                },
                trailingContent = {
                    FrequencyAndTime(g.frequencyKhz, UTC.format(g.lastTime))
                },
            )
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SpotDetails(
    row: Row,
    country: (String) -> Country?,
    kmTo: (String) -> Int?,
    receiverMap: (SpotGroup) -> ReceiverMap?,
    listenOnly: (String) -> Unit,
    close: () -> Unit,
) {
    // The receiver whose actions are unfolded.
    var open by remember { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val g = row.group
    val speeds = g.spots.mapNotNull { it.speed }
    val unit = g.spots.firstNotNullOfOrNull { it.speedUnit }
    ModalBottomSheet(onDismissRequest = close) {
        LazyColumn(Modifier.fillMaxWidth()) {
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(
                        listOfNotNull(row.flag, g.dx).joinToString(" "),
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    row.probably?.let { DoubtfulCall(it) }
                    row.entity?.let { Text("${it.name} · ${it.continent}") }
                    Text(
                        String.format(Locale.US, "%.1f kHz", g.spots.map { it.frequencyKhz }.average()),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        listOfNotNull(
                            g.mode,
                            if (speeds.isEmpty()) null else "${speeds.average().roundToInt()} $unit",
                            g.spots.last().type.ifEmpty { null },
                        ).joinToString(SEPARATOR) { it.keepTogether() }
                    )
                    Text(
                        stringResource(
                            R.string.last_heard,
                            UTC_DATE_TIME.format(g.lastTime),
                            CLOCK.format(g.lastTime.atZone(ZoneId.systemDefault())),
                        )
                    )
                    TextButton(onClick = { uriHandler.openUri("https://www.qrz.com/db/${g.dx}") }) {
                        Text(stringResource(R.string.open_qrz))
                    }
                    Text(
                        pluralStringResource(R.plurals.spotters, g.spotterCount, g.spotterCount),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
            item {
                val map = remember(g.dx, g.spots.size) { receiverMap(g) }
                if (map != null) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        ReceiverMapView(map)
                        Text(stringResource(R.string.map_caption), style = MaterialTheme.typography.bodySmall)
                        if (map.station != null) Text(stringResource(R.string.map_station_note), style = MaterialTheme.typography.bodySmall)
                        if (map.unlocated > 0) {
                            Text(
                                pluralStringResource(R.plurals.map_unlocated, map.unlocated, map.unlocated),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            // One row per receiver, strongest signal first.
            items(g.latestBySnr, key = { it.spotter }) { spot ->
                val from = country(spot.spotter)
                ListItem(
                    modifier = Modifier.clickable { open = if (open == spot.spotter) null else spot.spotter },
                    headlineContent = { Text(listOfNotNull(from?.flag, spot.spotter).joinToString(" ")) },
                    supportingContent = {
                        Text(
                            listOfNotNull(
                                from?.entity?.name,
                                "${spot.snrDb} dB",
                                spot.speed?.let { "$it ${spot.speedUnit}" },
                                kmTo(spot.spotter)?.let { "$it km" },
                            ).joinToString(SEPARATOR) { it.keepTogether() }
                        )
                    },
                    trailingContent = {
                        FrequencyAndTime(spot.frequencyKhz, UTC.format(spot.time))
                    },
                )
                if (open == spot.spotter) {
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        // QRZ knows the station, not the numbered receiver (CALL-2).
                        val station = spot.spotter.substringBefore('-')
                        TextButton(onClick = { uriHandler.openUri("https://www.qrz.com/db/$station") }) {
                            Text(stringResource(R.string.open_qrz))
                        }
                        TextButton(onClick = { listenOnly(spot.spotter) }) {
                            Text(stringResource(R.string.listen_only))
                        }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

private fun Row.isSameSignal(other: Row) =
    group.dx == other.group.dx && group.mode == other.group.mode &&
        abs(group.frequencyKhz - other.group.frequencyKhz) <= 0.5

@Composable
private fun Small(text: String) =
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall)

@Composable
private fun feedName(feed: Feed) = stringResource(
    if (feed == Feed.CW_RTTY) R.string.feed_cw else R.string.feed_digital
)

@Composable
private fun Filters(state: UiState, update: ((Settings) -> Settings) -> Unit) {
    // Less empty space between the rows of chips, so more filters fit on the screen.
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides CHIP_TOUCH_HEIGHT) {
        FilterList(state, update)
    }
}

@Composable
private fun FilterList(state: UiState, update: ((Settings) -> Settings) -> Unit) {
    val filter = state.settings.filter
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Chips(R.string.bands, Band.entries, { it.label }, filter.hiddenBands) { band ->
            update { s -> s.copy(filter = s.filter.copy(hiddenBands = s.filter.hiddenBands.toggle(band))) }
        }
        Chips(R.string.modes, MODES, { it }, filter.hiddenModes) { mode ->
            update { s -> s.copy(filter = s.filter.copy(hiddenModes = s.filter.hiddenModes.toggle(mode))) }
        }
        if ("CW" !in filter.hiddenModes) {
            WpmRange(filter.minWpm, filter.maxWpm) { min, max ->
                update { s -> s.copy(filter = s.filter.copy(minWpm = min, maxWpm = max)) }
            }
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
        NearFilter(state.settings, update)
    }
}

/** A line may only wrap at the separators, never between a number and its unit. */
/** The dot stays glued to the item after it, so a line never ends with a lone dot. */
private const val SEPARATOR = " ·\u00A0"

private fun String.keepTogether() = if (this.length > 20) this else replace(' ', '\u00A0')

/** The frequency is what the user tunes to, so it stands out from the time. */
@Composable
private fun FrequencyAndTime(khz: Double, time: String) {
    Column(horizontalAlignment = Alignment.End) {
        Text(
            String.format(Locale.US, "%.1f", khz),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(time, style = MaterialTheme.typography.bodySmall)
    }
}

/** Keeps the stations heard by receivers close to the user's locator. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NearFilter(settings: Settings, update: ((Settings) -> Settings) -> Unit) {
    Text(stringResource(R.string.near_title), style = MaterialTheme.typography.titleSmall)
    if (!Maidenhead.isValid(settings.locator)) {
        Text(stringResource(R.string.near_need_locator), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
        return
    }
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(CHIP_GAP)) {
        FilterChip(
            selected = settings.nearOnly,
            onClick = { update { it.copy(nearOnly = !it.nearOnly) } },
            label = { Text(stringResource(R.string.near_only)) },
        )
    }
    // The radius only matters while the filter is on.
    if (!settings.nearOnly) return
    Text(stringResource(R.string.near_radius, settings.nearRadiusKm), style = MaterialTheme.typography.bodySmall)
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(CHIP_GAP)) {
        NEAR_RADIUS_KM.forEach { km ->
            FilterChip(
                selected = settings.nearRadiusKm == km,
                onClick = { update { it.copy(nearRadiusKm = km) } },
                label = { Text("$km km") },
            )
        }
    }
}

// The ends of the slider mean "no limit".
private const val SLIDER_MIN_WPM = 5
private const val SLIDER_MAX_WPM = 60

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WpmRange(min: Int, max: Int, onChange: (Int, Int) -> Unit) {
    var range by remember(min, max) {
        mutableStateOf(
            min.coerceIn(SLIDER_MIN_WPM, SLIDER_MAX_WPM).toFloat()..
                max.coerceIn(SLIDER_MIN_WPM, SLIDER_MAX_WPM).toFloat()
        )
    }
    val low = range.start.roundToInt()
    val high = range.endInclusive.roundToInt()
    val highLabel = if (high == SLIDER_MAX_WPM) "$high+" else "$high"
    Text(stringResource(R.string.cw_speed, low, highLabel), style = MaterialTheme.typography.titleSmall)
    RangeSlider(
        value = range,
        onValueChange = { range = it },
        valueRange = SLIDER_MIN_WPM.toFloat()..SLIDER_MAX_WPM.toFloat(),
        // Saved on release only, to avoid writing the settings while dragging.
        onValueChangeFinished = {
            onChange(
                if (range.start.roundToInt() == SLIDER_MIN_WPM) 0 else range.start.roundToInt(),
                if (range.endInclusive.roundToInt() == SLIDER_MAX_WPM) Int.MAX_VALUE else range.endInclusive.roundToInt(),
            )
        },
        modifier = Modifier.padding(bottom = 4.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(title: Int, all: List<T>, label: (T) -> String, hidden: Set<T>, onToggle: (T) -> Unit) {
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(CHIP_GAP)) {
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
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var locator by rememberSaveable { mutableStateOf(settings.locator) }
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
                    OutlinedTextField(
                        value = locator,
                        onValueChange = { locator = it.uppercase() },
                        label = { Text(stringResource(R.string.locator)) },
                        supportingText = { Text(stringResource(R.string.locator_help)) },
                        isError = locator.isNotBlank() && !Maidenhead.isValid(locator),
                        singleLine = true,
                    )
                    Text(stringResource(R.string.feeds), style = MaterialTheme.typography.titleSmall)
                    FilterChip(selected = cw, onClick = { cw = !cw }, label = { Text(feedName(Feed.CW_RTTY)) })
                    FilterChip(selected = digital, onClick = { digital = !digital }, label = { Text(feedName(Feed.DIGITAL)) })
                    TextButton(onClick = { showAbout = true }) { Text(stringResource(R.string.about)) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = Callsigns.isValid(call) && (cw || digital) && (locator.isBlank() || Maidenhead.isValid(locator)),
                onClick = {
                    val feeds = setOfNotNull(Feed.CW_RTTY.takeIf { cw }, Feed.DIGITAL.takeIf { digital })
                    update { it.copy(callsign = call.trim(), feeds = feeds, locator = locator.trim().uppercase()) }
                    close()
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = if (canDismiss) {
            { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } }
        } else null,
    )

    if (showAbout) AboutDialog { showAbout = false }
}

private const val SOURCE_URL = "https://github.com/jipipayo/RBN-Client-for-android"
private const val PRIVACY_URL = "$SOURCE_URL/blob/master/PRIVACY.md"

@Composable
private fun AboutDialog(close: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.app_name) + " " + BuildConfig.VERSION_NAME) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.about_text))
                TextButton(onClick = { uriHandler.openUri(SOURCE_URL) }) { Text(stringResource(R.string.source_code)) }
                TextButton(onClick = { uriHandler.openUri(PRIVACY_URL) }) { Text(stringResource(R.string.privacy_policy)) }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.done)) } },
    )
}

private fun <T> Set<T>.toggle(item: T) = if (item in this) this - item else this + item

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("RBN", text))
}
