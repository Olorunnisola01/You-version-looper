package com.example.bibleloop.engine

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter

const val YOUVERSION_PACKAGE = "com.sirma.mobile.bible.android"

data class NowPlaying(
    val sessionFound: Boolean = false,
    val rawTitle: String? = null,
    val displayTitle: String? = null,
    val subtitle: String? = null,
    val ref: ChapterRef? = null,
    val stateName: String = "NONE",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

/** Process-wide state shared between the listener service (engine) and the UI. */
object LoopStateHub {
    private const val TAG = "BibleLoop"
    private const val MAX_LOG_LINES = 50
    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    val listenerConnected = MutableStateFlow(false)
    val nowPlaying = MutableStateFlow(NowPlaying())
    val completedLoops = MutableStateFlow(0)

    private val logLines = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = logLines.asStateFlow()

    /** Set while the notification listener is connected; used by the UI's "Go to loop start" button. */
    @Volatile
    var engine: LoopEngine? = null

    fun log(message: String) {
        Log.i(TAG, message)
        val line = "${LocalTime.now().format(timeFormat)}  $message"
        logLines.update { (it + line).takeLast(MAX_LOG_LINES) }
    }

    fun clearLog() {
        logLines.value = emptyList()
    }
}

/** 83_450 → "1:23.4"; negative → "—". */
fun formatMs(ms: Long): String {
    if (ms < 0) return "—"
    val totalSeconds = ms / 1000
    val tenths = (ms % 1000) / 100
    return "%d:%02d.%d".format(totalSeconds / 60, totalSeconds % 60, tenths)
}
