package com.example.bibleloop.engine

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.example.bibleloop.data.LoopMode
import com.example.bibleloop.data.LoopSettings
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Watches YouVersion's MediaController and keeps playback inside the loop target using only
 * public transport controls (seekTo, skipToPrevious, skipToNext, pause).
 * Every method runs on the main thread.
 */
class LoopEngine(private val settingsProvider: () -> LoopSettings) {

    private companion object {
        const val POLL_INTERVAL_MS = 250L
        const val COOLDOWN_MS = 1_200L
        const val MAX_RETRIES = 5
        const val ROLLOVER_DELAY_MS = 200L
        const val DOUBLE_SKIP_CHECK_MS = 350L
        const val STALL_TIMEOUT_MS = 2_000L
        const val ROLLOVER_WINDOW_MS = 5_000L
        const val MAX_NAV_DISTANCE = 30
        const val ARRIVE_SEEK_DELAY_MS = 400L
    }

    private class Navigation(
        val target: ChapterRef,
        val maxAttempts: Int,
        val onArrive: (() -> Unit)?,
    ) {
        var attempts = 0
        var seq = 0
        var refAtCommand: ChapterRef? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null

    private var rawTitle: String? = null
    private var displayTitle: String? = null
    private var subtitle: String? = null
    private var metadataSignature: String? = null
    private var currentRef: ChapterRef? = null
    private var durationMs = 0L

    private var lastState: PlaybackState? = null
    private var lastStateCode = -1
    private var lastRemainingMs = Long.MAX_VALUE
    private var lastActionAt = 0L
    private var polling = false
    private var nav: Navigation? = null

    val isAttached: Boolean get() = controller != null

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            handleMetadata(metadata, initial = false)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            handleState(state)
        }

        override fun onSessionDestroyed() {
            LoopStateHub.log("YouVersion media session ended")
            detach()
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!polling) return
            tick()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private val stepRunnable = Runnable { stepNavigation() }

    // ---------------------------------------------------------------- attach / detach

    fun attach(newController: MediaController) {
        val existing = controller
        if (existing != null && existing.sessionToken == newController.sessionToken) return
        detach(silent = true)
        controller = newController
        newController.registerCallback(callback, handler)
        LoopStateHub.log("Attached to YouVersion media session")
        handleMetadata(newController.metadata, initial = true)
        handleState(newController.playbackState)
    }

    fun detach(silent: Boolean = false) {
        val c = controller ?: return
        try {
            c.unregisterCallback(callback)
        } catch (e: Exception) {
            LoopStateHub.log("unregisterCallback failed: ${e.message}")
        }
        controller = null
        stopPolling()
        cancelNavigation()
        rawTitle = null
        displayTitle = null
        subtitle = null
        metadataSignature = null
        currentRef = null
        durationMs = 0L
        lastState = null
        lastStateCode = -1
        lastRemainingMs = Long.MAX_VALUE
        LoopStateHub.nowPlaying.value = NowPlaying()
        if (!silent) LoopStateHub.log("Detached from YouVersion media session")
    }

    // ---------------------------------------------------------------- metadata

    private fun handleMetadata(md: MediaMetadata?, initial: Boolean) {
        if (md == null) {
            LoopStateHub.log("Metadata: (none)")
            return
        }
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)
        val dTitle = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val dSub = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val signature = "$title|$dTitle|$dSub|$duration"
        if (signature == metadataSignature) return
        metadataSignature = signature

        rawTitle = title
        displayTitle = dTitle
        subtitle = dSub
        durationMs = if (duration > 0) duration else 0L

        LoopStateHub.log("Metadata: ${describe(md)}")

        val ref = ChapterParser.parseFirst(
            title,
            dTitle,
            dSub,
            md.getString(MediaMetadata.METADATA_KEY_ALBUM),
            md.getString(MediaMetadata.METADATA_KEY_ARTIST),
        )
        LoopStateHub.log(if (ref != null) "Parsed → ${ref.label()}" else "Parsed → no book + chapter found")

        val previous = currentRef
        val previousRemaining = lastRemainingMs
        currentRef = ref
        if (!sameChapter(previous, ref)) lastRemainingMs = Long.MAX_VALUE
        publish()

        if (!initial && ref != null && !sameChapter(previous, ref)) {
            onChapterChanged(previous, ref, previousRemaining)
        }
    }

    private fun describe(md: MediaMetadata): String {
        val parts = mutableListOf<String>()
        for (key in md.keySet().sorted()) {
            val shortKey = key.removePrefix("android.media.metadata.")
            val isImage = !key.endsWith("_URI") && (key.contains("ART") || key.contains("ICON"))
            if (isImage) {
                parts += "$shortKey=<image>"
                continue
            }
            val text = md.getText(key)
            parts += if (text != null) "$shortKey=\"$text\"" else "$shortKey=${md.getLong(key)}"
        }
        return if (parts.isEmpty()) "(empty)" else parts.joinToString(", ")
    }

    // ---------------------------------------------------------------- playback state

    private fun handleState(state: PlaybackState?) {
        lastState = state
        val code = state?.state ?: PlaybackState.STATE_NONE
        if (code != lastStateCode) {
            lastStateCode = code
            LoopStateHub.log("Playback state → ${stateName(code)}")
        }
        if (code == PlaybackState.STATE_PLAYING) {
            startPolling()
        } else {
            stopPolling()
        }
        publish()
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        handler.post(pollRunnable)
    }

    private fun stopPolling() {
        polling = false
        handler.removeCallbacks(pollRunnable)
    }

    private fun currentPosition(st: PlaybackState): Long {
        if (st.position < 0) return -1L
        var p = st.position
        if (st.state == PlaybackState.STATE_PLAYING && st.lastPositionUpdateTime > 0) {
            val speed = if (st.playbackSpeed > 0f) st.playbackSpeed else 1f
            p += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * speed).toLong()
        }
        if (durationMs > 0) p = p.coerceIn(0L, durationMs)
        return p
    }

    private fun publish(knownPosition: Long? = null) {
        val st = lastState
        val pos = knownPosition ?: st?.let { currentPosition(it) } ?: 0L
        LoopStateHub.nowPlaying.value = NowPlaying(
            sessionFound = controller != null,
            rawTitle = rawTitle,
            displayTitle = displayTitle,
            subtitle = subtitle,
            ref = currentRef,
            stateName = stateName(st?.state ?: PlaybackState.STATE_NONE),
            isPlaying = st?.state == PlaybackState.STATE_PLAYING,
            positionMs = max(pos, 0L),
            durationMs = durationMs,
        )
    }

    // ---------------------------------------------------------------- the 250 ms loop check

    private fun tick() {
        val st = lastState ?: return
        val pos = currentPosition(st)
        if (durationMs > 0 && pos >= 0) lastRemainingMs = durationMs - pos
        publish(pos)

        val c = controller ?: return
        val ref = currentRef ?: return
        val s = settingsProvider()
        if (!s.loopEnabled || nav != null || pos < 0 || limitReached(s)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastActionAt < COOLDOWN_MS) return

        when (s.mode) {
            LoopMode.SINGLE -> {
                if (durationMs <= 0 || !inTarget(ref, s)) return
                val remaining = durationMs - pos
                if (remaining > s.bufferMs) return
                lastActionAt = now
                if (registerLoop(c, s)) {
                    c.transportControls.seekTo(0L)
                    LoopStateHub.log("Pre-end seek: $remaining ms left in ${ref.label()} → seekTo(0)")
                }
            }

            LoopMode.RANGE -> {
                if (durationMs <= 0 || s.book.isBlank()) return
                if (!ChapterParser.booksMatch(ref.book, s.book) || ref.chapter != s.effectiveEnd) return
                val remaining = durationMs - pos
                if (remaining > s.bufferMs) return
                lastActionAt = now
                if (!registerLoop(c, s)) return
                c.transportControls.seekTo(0L)
                if (s.startChapter >= s.effectiveEnd) {
                    LoopStateHub.log("Pre-end seek: $remaining ms left in ${ref.label()} → seekTo(0)")
                } else {
                    LoopStateHub.log("End of range (${ref.label()}): seekTo(0), then stepping back to ${s.book} ${s.startChapter}")
                    startNavigation(ChapterRef(s.book, s.startChapter), "range wrap", null, 300L)
                }
            }

            LoopMode.SEGMENT -> {
                if (!inTarget(ref, s)) return
                var end = s.segEndMs
                if (durationMs > 0) {
                    val safeEnd = durationMs - s.bufferMs
                    if (safeEnd > s.segStartMs) end = min(end, safeEnd)
                }
                if (pos < end) return
                lastActionAt = now
                if (registerLoop(c, s)) {
                    c.transportControls.seekTo(s.segStartMs)
                    LoopStateHub.log("Segment end at ${formatMs(pos)} → seekTo(${formatMs(s.segStartMs)})")
                }
            }
        }
    }

    /** Counts a finished loop. Returns false (and pauses) when the loop limit has been reached. */
    private fun registerLoop(c: MediaController, s: LoopSettings): Boolean {
        val count = LoopStateHub.completedLoops.value + 1
        LoopStateHub.completedLoops.value = count
        if (s.loopLimit > 0 && count >= s.loopLimit) {
            c.transportControls.pause()
            LoopStateHub.log("Loop limit reached ($count/${s.loopLimit}) → pause()")
            return false
        }
        LoopStateHub.log("Completed loop #$count")
        return true
    }

    private fun limitReached(s: LoopSettings): Boolean =
        s.loopLimit > 0 && LoopStateHub.completedLoops.value >= s.loopLimit

    // ---------------------------------------------------------------- targets

    private fun sameChapter(a: ChapterRef?, b: ChapterRef?): Boolean =
        a != null && b != null && a.chapter == b.chapter && ChapterParser.booksMatch(a.book, b.book)

    private fun inTarget(ref: ChapterRef, s: LoopSettings): Boolean = when (s.mode) {
        LoopMode.SINGLE ->
            s.book.isNotBlank() && ChapterParser.booksMatch(ref.book, s.book) && ref.chapter == s.startChapter
        LoopMode.RANGE ->
            s.book.isNotBlank() && ChapterParser.booksMatch(ref.book, s.book) &&
                ref.chapter in s.startChapter..s.effectiveEnd
        LoopMode.SEGMENT ->
            s.segmentReady && ChapterParser.booksMatch(ref.book, s.segBook) && ref.chapter == s.segChapter
    }

    private fun loopStart(s: LoopSettings): ChapterRef? = when (s.mode) {
        LoopMode.SINGLE, LoopMode.RANGE ->
            if (s.book.isBlank()) null else ChapterRef(s.book, s.startChapter)
        LoopMode.SEGMENT ->
            if (s.segmentReady) ChapterRef(s.segBook, s.segChapter) else null
    }

    private fun arriveAction(s: LoopSettings): (() -> Unit)? {
        if (s.mode != LoopMode.SEGMENT || !s.segmentReady) return null
        val startMs = s.segStartMs
        return {
            handler.postDelayed({
                val c = controller
                if (c != null) {
                    lastActionAt = SystemClock.elapsedRealtime()
                    c.transportControls.seekTo(startMs)
                    LoopStateHub.log("seekTo(${formatMs(startMs)}) — start of verse segment")
                }
            }, ARRIVE_SEEK_DELAY_MS)
        }
    }

    // ---------------------------------------------------------------- rollover fallback

    private fun onChapterChanged(previous: ChapterRef?, now: ChapterRef, previousRemaining: Long) {
        if (nav != null) {
            scheduleStep(ROLLOVER_DELAY_MS)
            return
        }
        val s = settingsProvider()
        if (!s.loopEnabled || inTarget(now, s)) return
        if (limitReached(s)) {
            LoopStateHub.log("Now ${now.label()}; loop limit already reached, not intervening")
            return
        }
        val previousInTarget = previous != null && inTarget(previous, s)
        if (!previousInTarget || previousRemaining > ROLLOVER_WINDOW_MS) {
            LoopStateHub.log("Now ${now.label()} (outside loop target) — looks like a manual change, not intervening")
            return
        }
        val target = loopStart(s) ?: return
        val c = controller ?: return
        LoopStateHub.log("Rollover detected: ${previous?.label()} → ${now.label()}")
        if (!registerLoop(c, s)) return
        val sinceLast = SystemClock.elapsedRealtime() - lastActionAt
        val delay = max(ROLLOVER_DELAY_MS, COOLDOWN_MS - sinceLast)
        startNavigation(target, "rollover fallback", arriveAction(s), delay)
    }

    // ---------------------------------------------------------------- chapter navigation

    private fun startNavigation(target: ChapterRef, reason: String, onArrive: (() -> Unit)?, delayMs: Long) {
        val cur = currentRef
        val distance = if (cur != null && ChapterParser.booksMatch(cur.book, target.book)) {
            abs(cur.chapter - target.chapter)
        } else {
            1
        }
        if (distance > MAX_NAV_DISTANCE) {
            LoopStateHub.log("${target.label()} is $distance chapters away — too far to step there safely")
            return
        }
        cancelNavigation()
        val maxAttempts = distance + MAX_RETRIES
        nav = Navigation(target, maxAttempts, onArrive)
        lastActionAt = SystemClock.elapsedRealtime()
        LoopStateHub.log("Navigating to ${target.label()} ($reason), at most $maxAttempts commands")
        scheduleStep(delayMs)
    }

    private fun scheduleStep(delayMs: Long) {
        handler.removeCallbacks(stepRunnable)
        handler.postDelayed(stepRunnable, delayMs)
    }

    private fun cancelNavigation() {
        nav = null
        handler.removeCallbacks(stepRunnable)
    }

    private fun stepNavigation() {
        val n = nav ?: return
        val c = controller
        if (c == null) {
            cancelNavigation()
            return
        }
        val cur = currentRef
        if (sameChapter(cur, n.target)) {
            nav = null
            LoopStateHub.log("Arrived at ${n.target.label()} after ${n.attempts} command(s)")
            n.onArrive?.invoke()
            return
        }
        if (n.attempts >= n.maxAttempts) {
            nav = null
            LoopStateHub.log("Retry guard: stopped after ${n.attempts} commands without reaching ${n.target.label()}")
            return
        }
        val goBack = cur == null || !ChapterParser.booksMatch(cur.book, n.target.book) || cur.chapter > n.target.chapter
        n.attempts++
        n.seq++
        n.refAtCommand = cur
        lastActionAt = SystemClock.elapsedRealtime()
        if (goBack) {
            c.transportControls.skipToPrevious()
            LoopStateHub.log("skipToPrevious() (${n.attempts}/${n.maxAttempts})")
        } else {
            c.transportControls.skipToNext()
            LoopStateHub.log("skipToNext() (${n.attempts}/${n.maxAttempts})")
        }
        val seq = n.seq
        if (goBack) handler.postDelayed({ verifyBackStep(n, seq) }, DOUBLE_SKIP_CHECK_MS)
        handler.postDelayed({ stallCheck(n, seq) }, STALL_TIMEOUT_MS)
    }

    /** Players usually restart the current track on the first "previous"; if so, send a second one. */
    private fun verifyBackStep(n: Navigation, seq: Int) {
        if (nav !== n || n.seq != seq) return
        if (!sameChapter(currentRef, n.refAtCommand)) return
        if (n.attempts >= n.maxAttempts) return
        val c = controller ?: return
        n.attempts++
        lastActionAt = SystemClock.elapsedRealtime()
        c.transportControls.skipToPrevious()
        LoopStateHub.log("Chapter only restarted → second skipToPrevious() (${n.attempts}/${n.maxAttempts})")
    }

    private fun stallCheck(n: Navigation, seq: Int) {
        if (nav !== n || n.seq != seq) return
        if (!sameChapter(currentRef, n.refAtCommand)) return
        LoopStateHub.log("No chapter change yet — retrying")
        stepNavigation()
    }

    // ---------------------------------------------------------------- UI entry point

    /** Jump to the start of the loop target right now (UI button). Returns a short status message. */
    fun jumpToLoopStart(): String {
        val s = settingsProvider()
        val target = loopStart(s) ?: return "Set a loop target first"
        val c = controller ?: return "Start audio in YouVersion first"
        if (sameChapter(currentRef, target)) {
            val startMs = if (s.mode == LoopMode.SEGMENT) s.segStartMs else 0L
            lastActionAt = SystemClock.elapsedRealtime()
            c.transportControls.seekTo(startMs)
            LoopStateHub.log("Manual restart → seekTo(${formatMs(startMs)})")
            return "Restarted ${target.label()}"
        }
        startNavigation(target, "manual jump", arriveAction(s), 0L)
        return "Moving to ${target.label()}…"
    }

    private fun stateName(code: Int): String = when (code) {
        PlaybackState.STATE_NONE -> "NONE"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_FAST_FORWARDING -> "FAST_FORWARDING"
        PlaybackState.STATE_REWINDING -> "REWINDING"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        PlaybackState.STATE_ERROR -> "ERROR"
        PlaybackState.STATE_CONNECTING -> "CONNECTING"
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> "SKIPPING_TO_PREVIOUS"
        PlaybackState.STATE_SKIPPING_TO_NEXT -> "SKIPPING_TO_NEXT"
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> "SKIPPING_TO_QUEUE_ITEM"
        else -> "STATE_$code"
    }
}
