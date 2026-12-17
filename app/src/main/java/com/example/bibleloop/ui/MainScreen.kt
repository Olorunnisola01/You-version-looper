package com.example.bibleloop.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.bibleloop.R
import com.example.bibleloop.data.LoopMode
import com.example.bibleloop.data.LoopSettings
import com.example.bibleloop.data.SettingsRepository
import com.example.bibleloop.engine.ChapterParser
import com.example.bibleloop.engine.LoopStateHub
import com.example.bibleloop.engine.NowPlaying
import com.example.bibleloop.engine.formatMs
import com.example.bibleloop.service.LoopKeepAliveService
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen() {
    val context = LocalContext.current
    val repo = remember { SettingsRepository.get(context) }
    val scope = rememberCoroutineScope()

    val settingsState = repo.settings.collectAsStateWithLifecycle<LoopSettings?>(initialValue = null)
    val settings = settingsState.value
    val nowPlaying by LoopStateHub.nowPlaying.collectAsStateWithLifecycle()
    val completed by LoopStateHub.completedLoops.collectAsStateWithLifecycle()
    val logLines by LoopStateHub.log.collectAsStateWithLifecycle()
    val listenerConnected by LoopStateHub.listenerConnected.collectAsStateWithLifecycle()

    var perms by remember { mutableStateOf(PermissionStatus.read(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { perms = PermissionStatus.read(context) }
    val notificationPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            perms = PermissionStatus.read(context)
        }

    val save: ((LoopSettings) -> LoopSettings) -> Unit = { transform ->
        scope.launch { repo.update(transform) }
    }

    // Text fields keep their own state so typing never fights the async DataStore writes.
    var formReady by remember { mutableStateOf(false) }
    var bookText by remember { mutableStateOf("") }
    var startText by remember { mutableStateOf("") }
    var endText by remember { mutableStateOf("") }
    var limitText by remember { mutableStateOf("") }
    var bufferValue by remember { mutableFloatStateOf(800f) }
    var logExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(settings != null) {
        val s = settings
        if (s != null && !formReady) {
            bookText = s.book
            startText = s.startChapter.toString()
            endText = s.endChapter.toString()
            limitText = if (s.loopLimit > 0) s.loopLimit.toString() else "3"
            bufferValue = s.bufferMs.toFloat()
            formReady = true
        }
    }

    LaunchedEffect(settings?.loopEnabled) {
        when (settings?.loopEnabled) {
            true -> LoopKeepAliveService.start(context)
            false -> LoopKeepAliveService.stop(context)
            null -> Unit
        }
    }

    val useNowPlaying: () -> Unit = {
        val ref = nowPlaying.ref
        val s = settings
        if (ref == null || s == null) {
            toast(context, "No chapter detected yet — start audio in YouVersion")
        } else {
            val newEnd = if (s.mode == LoopMode.RANGE && s.endChapter >= ref.chapter) s.endChapter else ref.chapter
            bookText = ref.book
            startText = ref.chapter.toString()
            endText = newEnd.toString()
            save { it.copy(book = ref.book, startChapter = ref.chapter, endChapter = newEnd) }
            toast(context, "Loop target set to ${ref.book} ${ref.chapter}")
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
    ) { padding ->
        if (settings == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    PermissionCard(
                        perms = perms,
                        listenerConnected = listenerConnected,
                        onNotificationAccess = { SystemScreens.openNotificationAccess(context) },
                        onNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onBattery = { SystemScreens.openBatteryOptimization(context) },
                        onAppInfo = { SystemScreens.openAppInfo(context) },
                    )
                }

                item {
                    NowPlayingCard(
                        np = nowPlaying,
                        onSetTarget = useNowPlaying,
                        onOpenYouVersion = {
                            if (!SystemScreens.openYouVersion(context)) toast(context, "YouVersion isn't installed")
                        },
                    )
                }

                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Loop enabled", style = MaterialTheme.typography.titleMedium)
                                    Text(targetSummary(settings), style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(
                                    checked = settings.loopEnabled,
                                    onCheckedChange = { on -> save { it.copy(loopEnabled = on) } },
                                )
                            }

                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                LoopMode.entries.forEachIndexed { index, mode ->
                                    SegmentedButton(
                                        selected = settings.mode == mode,
                                        onClick = { save { it.copy(mode = mode) } },
                                        shape = SegmentedButtonDefaults.itemShape(index = index, count = LoopMode.entries.size),
                                    ) {
                                        Text(modeLabel(mode))
                                    }
                                }
                            }

                            when (settings.mode) {
                                LoopMode.SINGLE -> {
                                    BookField(bookText) { v -> bookText = v; save { it.copy(book = v.trim()) } }
                                    NumberField("Chapter", startText, Modifier.fillMaxWidth()) { v ->
                                        startText = v
                                        v.toIntOrNull()?.takeIf { it in 1..150 }?.let { n -> save { it.copy(startChapter = n) } }
                                    }
                                    OutlinedButton(onClick = useNowPlaying, modifier = Modifier.fillMaxWidth()) {
                                        Text("Use currently playing chapter")
                                    }
                                }

                                LoopMode.RANGE -> {
                                    BookField(bookText) { v -> bookText = v; save { it.copy(book = v.trim()) } }
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        NumberField("From chapter", startText, Modifier.weight(1f)) { v ->
                                            startText = v
                                            v.toIntOrNull()?.takeIf { it in 1..150 }?.let { n -> save { it.copy(startChapter = n) } }
                                        }
                                        NumberField("To chapter", endText, Modifier.weight(1f)) { v ->
                                            endText = v
                                            v.toIntOrNull()?.takeIf { it in 1..150 }?.let { n -> save { it.copy(endChapter = n) } }
                                        }
                                    }
                                    if (settings.endChapter < settings.startChapter) {
                                        Text(
                                            "\"To\" is before \"From\", so only chapter ${settings.startChapter} will loop.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                    OutlinedButton(onClick = useNowPlaying, modifier = Modifier.fillMaxWidth()) {
                                        Text("Start range at currently playing chapter")
                                    }
                                }

                                LoopMode.SEGMENT -> SegmentEditor(settings, nowPlaying, save)
                            }

                            HorizontalDivider()

                            Text(
                                "Pre-end seek buffer: ${bufferValue.roundToInt()} ms",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Slider(
                                value = bufferValue,
                                onValueChange = { bufferValue = (it / 50f).roundToInt() * 50f },
                                valueRange = 300f..2000f,
                                steps = 33,
                                onValueChangeFinished = {
                                    val v = bufferValue.roundToInt()
                                    save { it.copy(bufferMs = v) }
                                },
                            )
                            Text(
                                "How early before the end to jump back. Raise it if you hear the next chapter start.",
                                style = MaterialTheme.typography.bodySmall,
                            )

                            HorizontalDivider()

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Loop forever", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = settings.loopLimit == 0,
                                    onCheckedChange = { infinite ->
                                        if (infinite) {
                                            save { it.copy(loopLimit = 0) }
                                        } else {
                                            val n = limitText.toIntOrNull()?.takeIf { it > 0 } ?: 3
                                            limitText = n.toString()
                                            save { it.copy(loopLimit = n) }
                                        }
                                    },
                                )
                            }
                            if (settings.loopLimit > 0) {
                                NumberField("Stop (pause) after this many loops", limitText, Modifier.fillMaxWidth()) { v ->
                                    limitText = v
                                    v.toIntOrNull()?.takeIf { it > 0 }?.let { n -> save { it.copy(loopLimit = n) } }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val of = if (settings.loopLimit > 0) " / ${settings.loopLimit}" else ""
                                Text("Completed loops: $completed$of", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = {
                                    LoopStateHub.completedLoops.value = 0
                                    LoopStateHub.log("Loop counter reset")
                                }) { Text("Reset") }
                            }

                            Button(
                                onClick = {
                                    val msg = LoopStateHub.engine?.jumpToLoopStart()
                                        ?: "Turn on Notification Access first"
                                    toast(context, msg)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Go to loop start now") }
                        }
                    }
                }

                item {
                    LogCard(
                        lines = logLines,
                        expanded = logExpanded,
                        onToggle = { logExpanded = !logExpanded },
                        onCopy = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Bible Loop log", logLines.joinToString("\n")))
                            toast(context, "Log copied")
                        },
                        onClear = { LoopStateHub.clearLog() },
                    )
                }
            }
        }
    }
}

// -------------------------------------------------------------------- cards

@Composable
private fun PermissionCard(
    perms: PermissionStatus,
    listenerConnected: Boolean,
    onNotificationAccess: () -> Unit,
    onNotificationPermission: () -> Unit,
    onBattery: () -> Unit,
    onAppInfo: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Setup", style = MaterialTheme.typography.titleMedium)
            PermissionRow(
                label = "Notification access",
                ok = perms.notificationAccess,
                okText = if (listenerConnected) "Connected" else "Granted",
                missingText = "Needed",
                actionText = "Open",
                onClick = onNotificationAccess,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                PermissionRow(
                    label = "Notifications",
                    ok = perms.postNotifications,
                    okText = "Allowed",
                    missingText = "Off",
                    actionText = "Allow",
                    onClick = onNotificationPermission,
                )
            }
            PermissionRow(
                label = "Battery optimization",
                ok = perms.batteryExempt,
                okText = "Unrestricted",
                missingText = "Restricted",
                actionText = "Exempt",
                onClick = onBattery,
            )
            if (!perms.notificationAccess) {
                Text(
                    "If the switch for Bible Loop Helper is greyed out (\"Restricted setting\"), open App info, " +
                        "tap the ⋮ menu, choose \"Allow restricted settings\", then come back and tap Open again.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onAppInfo) { Text("Open App info") }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    label: String,
    ok: Boolean,
    okText: String,
    missingText: String,
    actionText: String,
    onClick: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            StatusBadge(ok, if (ok) okText else missingText)
        }
        if (!ok) {
            FilledTonalButton(onClick = onClick) { Text(actionText) }
        }
    }
}

@Composable
private fun StatusBadge(ok: Boolean, text: String) {
    Surface(
        color = if (ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
        contentColor = if (ok) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text = (if (ok) "✓ " else "✕ ") + text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun NowPlayingCard(np: NowPlaying, onSetTarget: () -> Unit, onOpenYouVersion: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Now playing in YouVersion", style = MaterialTheme.typography.titleMedium)
            if (!np.sessionFound) {
                Text(
                    "No YouVersion audio found yet. Turn on Notification access above, then press play on a chapter in YouVersion.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = onOpenYouVersion) { Text("Open YouVersion") }
            } else {
                LabeledValue("Raw title", np.rawTitle ?: "—")
                if (!np.displayTitle.isNullOrBlank() && np.displayTitle != np.rawTitle) {
                    LabeledValue("Display title", np.displayTitle)
                }
                if (!np.subtitle.isNullOrBlank()) LabeledValue("Subtitle", np.subtitle)
                LabeledValue("Detected", np.ref?.label() ?: "Not recognised — check the event log")
                LabeledValue("State", np.stateName)
                val fraction = if (np.durationMs > 0) {
                    (np.positionMs.toFloat() / np.durationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    "${formatMs(np.positionMs)} / ${if (np.durationMs > 0) formatMs(np.durationMs) else "—"}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onSetTarget, enabled = np.ref != null, modifier = Modifier.fillMaxWidth()) {
                    Text("Set as loop target")
                }
            }
        }
    }
}

@Composable
private fun SegmentEditor(
    s: LoopSettings,
    np: NowPlaying,
    save: ((LoopSettings) -> LoopSettings) -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Loop one verse or a few verses: while YouVersion plays, tap \"Mark start\" as the first verse begins " +
                "and \"Mark end\" when the last verse finishes. Fine-tune with the ± buttons.",
            style = MaterialTheme.typography.bodySmall,
        )
        val chapterLabel = if (s.segBook.isNotBlank() && s.segChapter > 0) "${s.segBook} ${s.segChapter}" else "not set"
        LabeledValue("Chapter", chapterLabel)

        TimeRow("Start (A)", s.segStartMs,
            onMinus = { save { it.copy(segStartMs = (it.segStartMs - 500).coerceAtLeast(0L)) } },
            onPlus = { save { it.copy(segStartMs = it.segStartMs + 500) } },
            enabled = s.segStartMs >= 0,
        )
        TimeRow("End (B)", s.segEndMs,
            onMinus = { save { it.copy(segEndMs = (it.segEndMs - 500).coerceAtLeast(0L)) } },
            onPlus = { save { it.copy(segEndMs = it.segEndMs + 500) } },
            enabled = s.segEndMs >= 0,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    val ref = np.ref
                    if (ref == null) {
                        toast(context, "Start audio in YouVersion first")
                    } else {
                        val pos = np.positionMs
                        save { cur ->
                            val sameChapter = cur.segChapter == ref.chapter && ChapterParser.booksMatch(cur.segBook, ref.book)
                            val keepEnd = sameChapter && cur.segEndMs > pos
                            cur.copy(
                                segBook = ref.book,
                                segChapter = ref.chapter,
                                segStartMs = pos,
                                segEndMs = if (keepEnd) cur.segEndMs else -1L,
                            )
                        }
                        toast(context, "Start marked at ${formatMs(pos)}")
                    }
                },
            ) { Text("Mark start") }

            Button(
                modifier = Modifier.weight(1f),
                onClick = {
                    val ref = np.ref
                    val pos = np.positionMs
                    when {
                        ref == null -> toast(context, "Start audio in YouVersion first")
                        s.segStartMs < 0 -> toast(context, "Mark the start first")
                        ref.chapter != s.segChapter || !ChapterParser.booksMatch(ref.book, s.segBook) ->
                            toast(context, "End must be in ${s.segBook} ${s.segChapter}")
                        pos <= s.segStartMs + 500 -> toast(context, "End must be after the start")
                        else -> {
                            save { it.copy(segEndMs = pos) }
                            toast(context, "End marked at ${formatMs(pos)}")
                        }
                    }
                },
            ) { Text("Mark end") }
        }
        TextButton(onClick = { save { it.copy(segBook = "", segChapter = 0, segStartMs = -1L, segEndMs = -1L) } }) {
            Text("Clear segment")
        }
    }
}

@Composable
private fun TimeRow(label: String, ms: Long, onMinus: () -> Unit, onPlus: () -> Unit, enabled: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label: ${formatMs(ms)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onMinus, enabled = enabled) { Text("−0.5s") }
        TextButton(onClick = onPlus, enabled = enabled) { Text("+0.5s") }
    }
}

@Composable
private fun LogCard(
    lines: List<String>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Live event log (${lines.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(if (expanded) "Hide ▲" else "Show ▼", style = MaterialTheme.typography.labelLarge)
            }
            if (expanded) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onCopy) { Text("Copy log") }
                    TextButton(onClick = onClear) { Text("Clear") }
                }
                if (lines.isEmpty()) {
                    Text("No events yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    lines.asReversed().forEach { line ->
                        Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------------- small pieces

@Composable
private fun BookField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text("Book (e.g. Psalms, Romans, 1 Corinthians)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { c -> c.isDigit() }.take(3)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

@Composable
private fun LabeledValue(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun modeLabel(mode: LoopMode): String = when (mode) {
    LoopMode.SINGLE -> "Chapter"
    LoopMode.RANGE -> "Chapters"
    LoopMode.SEGMENT -> "Verses"
}

private fun targetSummary(s: LoopSettings): String = when (s.mode) {
    LoopMode.SINGLE ->
        if (s.book.isBlank()) "Choose a book and chapter" else "Repeating ${s.book} ${s.startChapter}"
    LoopMode.RANGE ->
        if (s.book.isBlank()) "Choose a book and chapters" else "Repeating ${s.book} ${s.startChapter}–${s.effectiveEnd}"
    LoopMode.SEGMENT ->
        if (s.segmentReady) {
            "Repeating ${s.segBook} ${s.segChapter}, ${formatMs(s.segStartMs)}–${formatMs(s.segEndMs)}"
        } else {
            "Mark a start and end point"
        }
}

private fun toast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
