package io.github.jipipayo.rbn

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import rbn.core.Callsigns
import rbn.core.Coastline
import rbn.core.CtyDatabase
import rbn.core.Entity
import rbn.core.Feed
import rbn.core.Flags
import rbn.core.Geo
import rbn.core.LatLon
import rbn.core.Maidenhead
import rbn.core.Near
import rbn.core.NearbySpotters
import rbn.core.NodeLocations
import rbn.core.RbnClient
import rbn.core.RbnEvent
import rbn.core.ReceiverMap
import rbn.core.ReceiverMaps
import rbn.core.RecentBuffer
import rbn.core.Spot
import rbn.core.SpotGroup
import rbn.core.SpotGrouper
import rbn.core.StationMatch
import rbn.core.parseEntityNames

private const val KEEP_MILLIS = 20 * 60 * 1000L
// Only a guard for memory, in case the traffic is far heavier than usual.
private const val MAX_BUFFER_SIZE = 50_000
private const val OWN_BUFFER_SIZE = 1000
private const val MAX_ROWS = 200
private const val REFRESH_MILLIS = 700L

data class Row(
    val group: SpotGroup,
    val entity: Entity?,
    val flag: String?,
    /** Receivers close to the user that heard this signal, closest first. */
    val near: List<Near> = emptyList(),
    /** Longer callsign this one is probably a cut-off copy of. */
    val probably: String? = null,
)

data class Country(val entity: Entity, val flag: String?)

/** What the list shows on top of the saved filters; not stored between launches. */
data class ListView(
    /** Only reports of the user's own station, ignoring the filters. */
    val ownOnly: Boolean = false,
    /** Callsign or prefix of the heard station; narrows the filtered list. */
    val search: String = "",
)

data class UiState(
    val loaded: Boolean = false,
    val settings: Settings = Settings(),
    val status: Map<Feed, RbnEvent> = emptyMap(),
    val rows: List<Row> = emptyList(),
    val unrecognizedCount: Int = 0,
    val lastUnrecognized: String? = null,
    val hasCountries: Boolean = true,
    val paused: Boolean = false,
    /** Reports matching the filters that arrived since the list was paused. */
    val newWhilePaused: Int = 0,
)

/** A report and its position in the order of arrival. */
private class Arrival(val number: Long, val spot: Spot)

/** The reports on screen when the list was paused, and the number of the last one of them. */
private class Pause(val spots: List<Arrival>, val own: List<Arrival>, val lastNumber: Long)

private class Countries(val cty: CtyDatabase?, val flags: Flags?, val nodes: NodeLocations?, val coast: Coastline?)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)

    // Spots survive reconnects and the app going to the background.
    private val lock = Mutex()
    private val spots = RecentBuffer<Arrival>(KEEP_MILLIS, MAX_BUFFER_SIZE)
    // The list is rebuilt all the time, mostly from the same callsigns. Guarded by [lock].
    private val continents = HashMap<String, String?>()
    // Kept apart so the busy general traffic does not push the user's own reports out.
    private val ownSpots = ArrayDeque<Arrival>()
    private var view = ListView()
    private val status = mutableMapOf<Feed, RbnEvent>()
    @Volatile
    private var myPosition: LatLon? = null
    private var received = 0L
    private var shownAt = 0L
    private var pause: Pause? = null
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    private var unrecognizedCount = 0
    private var lastUnrecognized: String? = null

    @Volatile
    private var countries: Countries? = null

    /** Connections only live while the UI is observing this state. */
    val state = channelFlow {
        val db = countries ?: loadCountries().also { countries = it }
        launch {
            store.settings
                .map { it.callsign to it.feeds }
                .distinctUntilChanged()
                .flatMapLatest { (call, feeds) -> connections(call, feeds) }
                .collect { }
        }
        var settings = store.settings.first()
        launch { store.settings.collect { settings = it } }
        while (true) {
            send(lock.withLock { snapshot(settings, db) })
            withTimeoutOrNull(REFRESH_MILLIS) { refresh.receive() }
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    fun update(transform: (Settings) -> Settings) {
        viewModelScope.launch { store.update(transform) }
    }

    /** Freezes or releases the list. Reports keep arriving meanwhile. */
    fun setPaused(paused: Boolean) {
        viewModelScope.launch {
            lock.withLock {
                pause = if (!paused) {
                    null
                } else {
                    // Freeze what is on screen, not what arrived since the last refresh.
                    pause ?: Pause(
                        spots.items(now()).filter { it.number <= shownAt },
                        ownSpots.filter { it.number <= shownAt },
                        shownAt,
                    )
                }
            }
            refresh.trySend(Unit)
        }
    }

    fun setView(view: ListView) {
        viewModelScope.launch {
            lock.withLock { this@MainViewModel.view = view }
            refresh.trySend(Unit)
        }
    }

    /** Distance from the user's locator to a receiver, when both are known. */
    fun kmTo(receiver: String): Int? {
        val me = myPosition ?: return null
        val position = countries?.nodes?.get(receiver) ?: return null
        return Geo.distanceKm(me, position).roundToInt()
    }

    /** The receivers that heard [group] around the user's locator; null without a locator or positions. */
    fun receiverMap(group: SpotGroup): ReceiverMap? {
        val me = myPosition ?: return null
        val db = countries ?: return null
        return ReceiverMaps.of(group, db.nodes ?: NodeLocations.parse(""), db.coast, me, db.cty?.lookup(group.dx)?.position)
    }

    fun country(callsign: String): Country? {
        val db = countries ?: return null
        val entity = db.cty?.lookup(callsign) ?: return null
        return Country(entity, db.flags?.emoji(entity))
    }

    private fun connections(call: String, feeds: Set<Feed>) = channelFlow<Unit> {
        lock.withLock { status.clear() }
        if (!Callsigns.isValid(call)) return@channelFlow
        feeds.forEach { feed ->
            launch {
                RbnClient(call, feed.port).events().collect { event -> handle(feed, call, event) }
            }
        }
    }

    private suspend fun handle(feed: Feed, call: String, event: RbnEvent) = lock.withLock {
        when (event) {
            is RbnEvent.Received -> {
                val arrival = Arrival(++received, event.spot)
                spots.add(arrival, now())
                if (StationMatch.isStation(event.spot.dx, call)) {
                    ownSpots.addLast(arrival)
                    if (ownSpots.size > OWN_BUFFER_SIZE) ownSpots.removeFirst()
                }
            }
            is RbnEvent.Unrecognized -> {
                unrecognizedCount++
                lastUnrecognized = event.line
            }
            else -> status[feed] = event
        }
    }

    private fun snapshot(settings: Settings, db: Countries): UiState {
        val ownOnly = view.ownOnly
        fun matches(spot: Spot) = if (ownOnly) {
            StationMatch.isStation(spot.dx, settings.callsign)
        } else {
            StationMatch.startsWith(spot.dx, view.search) &&
                settings.filter.matches(spot) { call -> continent(db, call) }
        }
        val frozen = pause
        if (frozen == null) shownAt = received
        val live = if (ownOnly) ownSpots else spots.items(now())
        val shown = if (frozen == null) live else if (ownOnly) frozen.own else frozen.spots
        val visible = shown.map { it.spot }.filter(::matches)
        val newWhilePaused = if (frozen == null) 0 else {
            live.count { it.number > frozen.lastNumber && matches(it.spot) }
        }
        val groups = SpotGrouper.group(visible)
        val me = Maidenhead.toLatLon(settings.locator)
        myPosition = me
        val nodes = db.nodes
        fun near(group: SpotGroup) =
            if (me == null || nodes == null) emptyList() else NearbySpotters.of(group, nodes, me, settings.nearRadiusKm)
        // The own-station view ignores every filter.
        val listed = if (settings.nearOnly && me != null && !ownOnly) groups.filter { near(it).isNotEmpty() } else groups
        val rows = listed.take(MAX_ROWS).map { group ->
            val entity = db.cty?.lookup(group.dx)
            Row(group, entity, entity?.let { db.flags?.emoji(it) }, near(group), SpotGrouper.completionOf(group, groups))
        }
        return UiState(
            loaded = true,
            settings = settings,
            status = status.toMap(),
            rows = rows,
            unrecognizedCount = unrecognizedCount,
            lastUnrecognized = lastUnrecognized,
            hasCountries = db.cty != null,
            paused = frozen != null,
            newWhilePaused = newWhilePaused,
        )
    }

    private fun continent(db: Countries, call: String): String? {
        if (call !in continents) continents[call] = db.cty?.lookup(call)?.continent
        return continents[call]
    }

    // Counts time asleep too, and does not jump when the clock is changed.
    private fun now() = SystemClock.elapsedRealtime()

    private fun loadCountries(): Countries {
        fun asset(name: String): String? = try {
            getApplication<Application>().assets.open(name).bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            null
        }
        val namesAsset = getApplication<Application>().getString(R.string.entity_names_asset)
        val names = if (namesAsset.isEmpty()) null else asset(namesAsset)?.let(::parseEntityNames)
        return Countries(
            asset("cty.dat")?.let { CtyDatabase.parse(it, names.orEmpty()) },
            asset("itu_iso_mapping.txt")?.let(Flags::parse),
            asset("node_locators.txt")?.let(NodeLocations::parse),
            asset("coast.txt")?.let(Coastline::parse),
        )
    }
}
