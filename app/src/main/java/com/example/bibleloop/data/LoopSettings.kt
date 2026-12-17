package com.example.bibleloop.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException

/** SINGLE = one chapter, RANGE = consecutive chapters, SEGMENT = verse(s) as an A–B time segment. */
enum class LoopMode { SINGLE, RANGE, SEGMENT }

data class LoopSettings(
    val loopEnabled: Boolean = false,
    val mode: LoopMode = LoopMode.SINGLE,
    val book: String = "",
    val startChapter: Int = 1,
    val endChapter: Int = 1,
    val bufferMs: Int = 800,
    /** 0 = loop forever. */
    val loopLimit: Int = 0,
    val segBook: String = "",
    val segChapter: Int = 0,
    val segStartMs: Long = -1L,
    val segEndMs: Long = -1L,
) {
    val effectiveEnd: Int get() = maxOf(startChapter, endChapter)

    val segmentReady: Boolean
        get() = segBook.isNotBlank() && segChapter > 0 && segStartMs >= 0 && segEndMs > segStartMs
}

private val Context.loopDataStore: DataStore<Preferences> by preferencesDataStore(name = "loop_settings")

class SettingsRepository private constructor(context: Context) {

    private val store: DataStore<Preferences> = context.loopDataStore

    val settings: Flow<LoopSettings> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { read(it) }
        .distinctUntilChanged()

    suspend fun update(transform: (LoopSettings) -> LoopSettings) {
        store.edit { prefs -> write(prefs, transform(read(prefs))) }
    }

    private fun read(p: Preferences): LoopSettings = LoopSettings(
        loopEnabled = p[Keys.ENABLED] ?: false,
        mode = p[Keys.MODE]?.let { name -> LoopMode.entries.firstOrNull { it.name == name } } ?: LoopMode.SINGLE,
        book = p[Keys.BOOK] ?: "",
        startChapter = (p[Keys.START] ?: 1).coerceAtLeast(1),
        endChapter = (p[Keys.END] ?: 1).coerceAtLeast(1),
        bufferMs = (p[Keys.BUFFER] ?: 800).coerceIn(300, 2000),
        loopLimit = (p[Keys.LIMIT] ?: 0).coerceAtLeast(0),
        segBook = p[Keys.SEG_BOOK] ?: "",
        segChapter = p[Keys.SEG_CHAPTER] ?: 0,
        segStartMs = p[Keys.SEG_START] ?: -1L,
        segEndMs = p[Keys.SEG_END] ?: -1L,
    )

    private fun write(p: MutablePreferences, s: LoopSettings) {
        p[Keys.ENABLED] = s.loopEnabled
        p[Keys.MODE] = s.mode.name
        p[Keys.BOOK] = s.book
        p[Keys.START] = s.startChapter
        p[Keys.END] = s.endChapter
        p[Keys.BUFFER] = s.bufferMs
        p[Keys.LIMIT] = s.loopLimit
        p[Keys.SEG_BOOK] = s.segBook
        p[Keys.SEG_CHAPTER] = s.segChapter
        p[Keys.SEG_START] = s.segStartMs
        p[Keys.SEG_END] = s.segEndMs
    }

    private object Keys {
        val ENABLED = booleanPreferencesKey("loop_enabled")
        val MODE = stringPreferencesKey("mode")
        val BOOK = stringPreferencesKey("book")
        val START = intPreferencesKey("start_chapter")
        val END = intPreferencesKey("end_chapter")
        val BUFFER = intPreferencesKey("buffer_ms")
        val LIMIT = intPreferencesKey("loop_limit")
        val SEG_BOOK = stringPreferencesKey("seg_book")
        val SEG_CHAPTER = intPreferencesKey("seg_chapter")
        val SEG_START = longPreferencesKey("seg_start_ms")
        val SEG_END = longPreferencesKey("seg_end_ms")
    }

    companion object {
        @Volatile
        private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository =
            instance ?: synchronized(this) {
                instance ?: SettingsRepository(context.applicationContext).also { instance = it }
            }
    }
}
