package com.maitouch.dx.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.maiTouchDataStore: DataStore<Preferences> by preferencesDataStore(name = "maitouch_dx_prefs")

/**
 * DataStore-backed persistence for [PlayerSettings] and favorites.
 *
 * The web stores `maitouch_dx_settings_v1` / `maitouch_dx_fav_v1` in localStorage; on Android
 * both live in Preferences DataStore. Settings are round-tripped as JSON using the exact
 * web field names so defaults and older payloads keep working.
 */
class SettingsStore(context: Context) {
    private val store: DataStore<Preferences> = context.applicationContext.maiTouchDataStore
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; encodeDefaults = true }

    val settings: Flow<PlayerSettings> = store.data
        .map { prefs -> PlayerSettings.fromJsonOrNull(prefs[KEY_SETTINGS]) ?: PlayerSettings.DEFAULT }
        .distinctUntilChanged()

    val favorites: Flow<Set<String>> = store.data
        .map { prefs -> decodeFavorites(prefs[KEY_FAVORITES]) }
        .distinctUntilChanged()

    suspend fun saveSettings(settings: PlayerSettings) {
        store.edit { prefs ->
            prefs[KEY_SETTINGS] = json.encodeToString(PlayerSettings.serializer(), settings)
        }
    }

    /** Atomic read-modify-write so concurrent UI edits never lose fields. */
    suspend fun updateSettings(transform: (PlayerSettings) -> PlayerSettings) {
        store.edit { prefs ->
            val current = PlayerSettings.fromJsonOrNull(prefs[KEY_SETTINGS]) ?: PlayerSettings.DEFAULT
            prefs[KEY_SETTINGS] = json.encodeToString(PlayerSettings.serializer(), transform(current))
        }
    }

    /** Returns the new favorite state (true = added), mirroring `toggleFavorite`. */
    suspend fun toggleFavorite(songId: String): Boolean {
        var next = false
        store.edit { prefs ->
            val favs = decodeFavorites(prefs[KEY_FAVORITES]).toMutableSet()
            next = !favs.contains(songId)
            if (next) favs.add(songId) else favs.remove(songId)
            prefs[KEY_FAVORITES] = json.encodeToString(ListSerializer(String.serializer()), favs.toList().sorted())
        }
        return next
    }

    suspend fun setFavorite(songId: String, favorite: Boolean) {
        store.edit { prefs ->
            val favs = decodeFavorites(prefs[KEY_FAVORITES]).toMutableSet()
            if (favorite) favs.add(songId) else favs.remove(songId)
            prefs[KEY_FAVORITES] = json.encodeToString(ListSerializer(String.serializer()), favs.toList().sorted())
        }
    }

    /** Used when a local song is deleted so stale favorites do not linger. */
    suspend fun removeFavorite(songId: String) = setFavorite(songId, false)

    private fun decodeFavorites(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return try {
            json.decodeFromString(ListSerializer(String.serializer()), raw).toSet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private companion object {
        val KEY_SETTINGS = stringPreferencesKey("maitouch_dx_settings_v1")
        val KEY_FAVORITES = stringPreferencesKey("maitouch_dx_fav_v1")
    }
}
