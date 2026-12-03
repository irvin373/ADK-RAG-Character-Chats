package com.meetup.ragclient.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.ragClientPreferences: DataStore<Preferences> by preferencesDataStore(
    name = "rag_client_preferences",
)

/** Theme preference storage (dark chat theme defaults to `true`). */
interface ThemePreferencesRepository {
    val isDarkChatTheme: Flow<Boolean>
    suspend fun setDarkChatTheme(isDark: Boolean)
}

class DataStoreThemePreferencesRepository(
    private val context: Context,
) : ThemePreferencesRepository {

    override val isDarkChatTheme: Flow<Boolean> =
        context.ragClientPreferences.data.map { prefs ->
            prefs[KEY_DARK_CHAT_THEME] ?: true
        }

    override suspend fun setDarkChatTheme(isDark: Boolean) {
        context.ragClientPreferences.edit { prefs ->
            prefs[KEY_DARK_CHAT_THEME] = isDark
        }
    }

    private companion object {
        val KEY_DARK_CHAT_THEME = booleanPreferencesKey("is_dark_chat_theme")
    }
}
