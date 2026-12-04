package io.github.jipipayo.rbn

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
import rbn.core.Callsigns
import rbn.core.CtyDatabase
import rbn.core.Entity
import rbn.core.Feed
import rbn.core.Flags
import rbn.core.RbnClient
import rbn.core.RbnEvent
import rbn.core.Spot
import rbn.core.SpotGroup
import rbn.core.SpotGrouper
import rbn.core.parseEntityNames

private const val BUFFER_SIZE = 5000
private const val MAX_ROWS = 200
private const val REFRESH_MILLIS = 700L

data class Row(val group: SpotGroup, val entity: Entity?, val flag: String?)

data class Country(val entity: Entity, val flag: String?)

/** A receiver that can be chosen in the filters. */
data class Spotter(val callsign: String, val country: Country?)

data class UiState(
    val loaded: Boolean = false,
    val settings: Settings = Settings(),
    val status: Map<Feed, RbnEvent> = emptyMap(),
    val rows: List<Row> = emptyList(),
    /** Receivers heard since the app started, plus the chosen ones. */
    val spotters: List<Spotter> = emptyList(),
    val unrecognizedCount: Int = 0,
    val lastUnrecognized: String? = null,
    val hasCountries: Boolean = true,
)

private class Countries(val cty: CtyDatabase?, val flags: Flags?)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)

    // Spots survive reconnects and the app going to the background.
    private val lock = Mutex()
    private val spots = ArrayDeque<Spot>()
    private val status = mutableMapOf<Feed, RbnEvent>()
    private val heardSpotters = mutableSetOf<String>()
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
            delay(REFRESH_MILLIS)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState())

    fun update(transform: (Settings) -> Settings) {
        viewModelScope.launch { store.update(transform) }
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
                RbnClient(call, feed.port).events().collect { event -> handle(feed, event) }
            }
        }
    }

    private suspend fun handle(feed: Feed, event: RbnEvent) = lock.withLock {
        when (event) {
            is RbnEvent.Received -> {
                spots.addLast(event.spot)
                heardSpotters.add(event.spot.spotter)
                if (spots.size > BUFFER_SIZE) spots.removeFirst()
            }
            is RbnEvent.Unrecognized -> {
                unrecognizedCount++
                lastUnrecognized = event.line
            }
            else -> status[feed] = event
        }
    }

    private fun snapshot(settings: Settings, db: Countries): UiState {
        val visible = spots.filter { spot ->
            settings.filter.matches(spot) { call -> db.cty?.lookup(call)?.continent }
        }
        val rows = SpotGrouper.group(visible).take(MAX_ROWS).map { group ->
            val entity = db.cty?.lookup(group.dx)
            Row(group, entity, entity?.let { db.flags?.emoji(it) })
        }
        return UiState(
            loaded = true,
            settings = settings,
            status = status.toMap(),
            rows = rows,
            spotters = (heardSpotters + settings.filter.onlySpotters).sorted().map { call ->
                val entity = db.cty?.lookup(call)
                Spotter(call, entity?.let { Country(it, db.flags?.emoji(it)) })
            },
            unrecognizedCount = unrecognizedCount,
            lastUnrecognized = lastUnrecognized,
            hasCountries = db.cty != null,
        )
    }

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
        )
    }
}
