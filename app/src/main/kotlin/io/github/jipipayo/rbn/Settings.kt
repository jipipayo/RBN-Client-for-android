package io.github.jipipayo.rbn

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import rbn.core.Band
import rbn.core.Feed
import rbn.core.SpotFilter

private val Context.dataStore by preferencesDataStore("settings")

data class Settings(
    val callsign: String = "",
    val feeds: Set<Feed> = setOf(Feed.CW_RTTY),
    val filter: SpotFilter = SpotFilter(),
)

class SettingsStore(private val context: Context) {
    val settings: Flow<Settings> = context.dataStore.data.map { it.toSettings() }

    suspend fun update(transform: (Settings) -> Settings) {
        context.dataStore.edit { p ->
            val s = transform(p.toSettings())
            p[CALLSIGN] = s.callsign
            p[FEEDS] = s.feeds.map { it.name }.toSet()
            p[BANDS] = s.filter.hiddenBands.map { it.name }.toSet()
            p[MODES] = s.filter.hiddenModes
            p[DX] = s.filter.hiddenDxContinents
            p[SPOTTER] = s.filter.hiddenSpotterContinents
            p[MIN_WPM] = s.filter.minWpm
            p[MAX_WPM] = s.filter.maxWpm
            p[ONLY_SPOTTERS] = s.filter.onlySpotters
        }
    }

    private fun Preferences.toSettings() = Settings(
        callsign = this[CALLSIGN].orEmpty(),
        feeds = this[FEEDS]?.mapNotNull { name -> Feed.entries.find { it.name == name } }?.toSet()
            ?: setOf(Feed.CW_RTTY),
        filter = SpotFilter(
            hiddenBands = this[BANDS].orEmpty().mapNotNull { name -> Band.entries.find { it.name == name } }.toSet(),
            hiddenModes = this[MODES].orEmpty(),
            hiddenDxContinents = this[DX].orEmpty(),
            hiddenSpotterContinents = this[SPOTTER].orEmpty(),
            minWpm = this[MIN_WPM] ?: 0,
            maxWpm = this[MAX_WPM] ?: Int.MAX_VALUE,
            onlySpotters = this[ONLY_SPOTTERS].orEmpty(),
        ),
    )

    private companion object {
        val CALLSIGN = stringPreferencesKey("callsign")
        val FEEDS = stringSetPreferencesKey("feeds")
        val BANDS = stringSetPreferencesKey("hidden_bands")
        val MODES = stringSetPreferencesKey("hidden_modes")
        val DX = stringSetPreferencesKey("hidden_dx_continents")
        val SPOTTER = stringSetPreferencesKey("hidden_spotter_continents")
        val MIN_WPM = intPreferencesKey("min_wpm")
        val MAX_WPM = intPreferencesKey("max_wpm")
        val ONLY_SPOTTERS = stringSetPreferencesKey("only_spotters")
    }
}
