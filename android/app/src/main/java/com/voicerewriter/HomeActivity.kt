package com.voicerewriter

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import com.voicerewriter.ui.BrandViolet
import com.voicerewriter.ui.MarkLight
import com.voicerewriter.ui.Mulish
import com.voicerewriter.ui.SoksakTheme
import com.voicerewriter.ui.PlexMono
import com.voicerewriter.ui.DuskBrush
import com.voicerewriter.ui.trackedFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The app's home: a stat band over a day-grouped feed of recent dictations, with a
 * Material-3 bottom nav (Home · Talk · Settings). Talk opens the existing dictation
 * sheet; Settings opens the existing full settings screen — only Home is new here.
 * Implements the upstream "OpenWispr Mobile" design handoff (Home tab).
 */
/** How many unfinished recordings to show before collapsing the rest behind "See all". */
private const val UNFINISHED_PREVIEW = 3

class HomeActivity : ComponentActivity() {
    private var pendingSettingsPage by mutableStateOf<SettingsPage?>(null)
    private var pairToast by mutableStateOf<String?>(null)
    private var pairEventSeq by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge() // draw under the status/nav bars; the mist/night bg fills the whole screen
        super.onCreate(savedInstanceState)
        setContent { SoksakTheme { HomeScreen(); UpdatePrompt() } }
        handlePairIntent(intent)
        // First launch: route once into onboarding (it returns here when finished).
        lifecycleScope.launch {
            val done = withContext(Dispatchers.IO) {
                // Cheap, and this is the app's entry point: drop download leftovers from models
                // we no longer offer before anything starts fetching ~1GB of new ones. Sidecars
                // for current models are kept, since those are what a resume needs.
                ModelDownloader.sweepOrphans(this@HomeActivity)
                // Data files of retired features (LLM style memory, per-app tone). The corpus
                // holds dictated text, so it should not outlive the feature that kept it.
                listOf("correction_corpus.jsonl", "app_tone.json").forEach {
                    runCatching { java.io.File(filesDir, it).delete() }
                }
                val s = SettingsRepository(this@HomeActivity).get()
                if (I18n.mode != s.uiLanguage) I18n.mode = s.uiLanguage
                s.hasCompletedOnboarding
            }
            if (!done && !isFinishing) startActivity(OnboardingActivity.intent(this@HomeActivity))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairIntent(intent)
    }

    /** `soksak://pair?host=...&code=...` 딥링크를 파싱해 PC 연결 정보와 프로필을 즉시 저장한다. */
    private fun handlePairIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val raw = intent.dataString ?: return
        if (!raw.trim().lowercase().startsWith("soksak://pair")) return
        // 화면 회전·재생성 시 동일 딥링크가 반복 적용되지 않도록 소비 처리한다.
        intent.data = null
        val info = PcLink.parsePairUri(raw)
        if (info == null) {
            pairToast = tr("Invalid pairing link.")
            pairEventSeq++
            return
        }
        lifecycleScope.launch {
            val repo = SettingsRepository(applicationContext)
            val updated = PcLink.applyPairInfo(repo.get(), info)
            repo.save(updated)
            BubbleService.instance?.refreshGating()
            pendingSettingsPage = SettingsPage.PC
            pairToast = trf("Paired with %s", info.name.ifBlank { info.host })
            pairEventSeq++
        }
    }

    private data class HomeData(
        val keepHistory: Boolean,
        val entries: List<DictationEntry>,
        val stats: DictationStats,
        /** Recordings whose transcription never landed — offered back to the user to retry. */
        val unfinished: List<PendingRecording>,
        val settings: Settings,
        val readyModels: List<WhisperModelManager.WhisperModel>,
        val activeModelLabel: String?,
        val todayCount: Int,
        val vocabCount: Int,
        val micGranted: Boolean,
        val bubbleOn: Boolean,
    )

    private data class DayGroup(val label: String, val items: List<DictationEntry>)

    @Composable
    private fun HomeScreen() {
        val ctx = this
        val scope = rememberCoroutineScope()
        val lifecycle = LocalLifecycleOwner.current.lifecycle

        var data by remember { mutableStateOf<HomeData?>(null) }
        var korean by remember { mutableStateOf(I18n.korean) }
        var viewBefore by remember { mutableStateOf(setOf<String>()) }
        var teachOpen by remember { mutableStateOf<String?>(null) }
        var editOpen by remember { mutableStateOf<String?>(null) }
        var toast by remember { mutableStateOf<String?>(null) }
        var searchQuery by rememberSaveable { mutableStateOf("") }
        var searchOpen by rememberSaveable { mutableStateOf(false) }
        var selectedApp by rememberSaveable { mutableStateOf<String?>(null) }
        var playingId by remember { mutableStateOf<String?>(null) }
        var stopPlayback by remember { mutableStateOf<(() -> Unit)?>(null) }
        // Unfinished recordings are capped on first paint: they lead the screen, and an
        // unlucky run of failures used to push Recent and everything below it off the bottom.
        var showAllUnfinished by remember { mutableStateOf(false) }
        // Settings is a tab here, so only the content slides and the bottom bar stays put.
        var tab by rememberSaveable { mutableStateOf(AppTab.HOME) }
        var a11yStuck by remember { mutableStateOf(false) }
        val settingsRepo = remember { SettingsRepository(applicationContext) }

        fun stopAudio() {
            stopPlayback?.invoke()
            stopPlayback = null
            playingId = null
        }

        fun togglePlay(recId: String) {
            if (playingId == recId) {
                stopAudio()
            } else {
                stopAudio()
                playingId = recId
                stopPlayback = PendingAudio.playWav(ctx, recId) {
                    scope.launch(Dispatchers.Main) {
                        if (playingId == recId) {
                            playingId = null
                            stopPlayback = null
                        }
                    }
                }
            }
        }

        fun reload() {
            scope.launch {
                val (isKo, d) = withContext(Dispatchers.IO) {
                    val savedSettings = settingsRepo.get()
                    if (I18n.mode != savedSettings.uiLanguage) I18n.mode = savedSettings.uiLanguage
                    I18n.korean to loadHome(ctx, savedSettings)
                }
                korean = isKo
                data = d
            }
        }

        // Reload every time the screen resumes (stats change as you dictate).
        DisposableEffect(lifecycle) {
            val obs = LifecycleEventObserver { _, e ->
                if (e == Lifecycle.Event.ON_RESUME) {
                    reload(); restoreBubbleIfWanted(ctx); DictateWidget.refreshAll(ctx)
                    // After a moment: a process that has just started is still being bound.
                    scope.launch { kotlinx.coroutines.delay(1500); a11yStuck = SetupUtils.accessibilityStuck(ctx) }
                } else if (e == Lifecycle.Event.ON_PAUSE) {
                    stopAudio()
                }
            }
            lifecycle.addObserver(obs)
            onDispose {
                stopAudio()
                lifecycle.removeObserver(obs)
            }
        }

        LaunchedEffect(toast) {
            if (toast != null) { kotlinx.coroutines.delay(2200); toast = null }
        }

        fun showToast(m: String) { toast = m }

        LaunchedEffect(pairEventSeq) {
            if (pairEventSeq == 0) return@LaunchedEffect
            if (pendingSettingsPage != null) tab = AppTab.SETTINGS
            pairToast?.let {
                showToast(it)
                pairToast = null
            }
        }

        // A settings change (history on/off) can change what Home shows.
        fun goHome() { tab = AppTab.HOME; reload() }
        fun openSettings(page: SettingsPage? = null) {
            if (page != null) pendingSettingsPage = page
            tab = AppTab.SETTINGS
        }
        BackHandler(enabled = tab == AppTab.SETTINGS) { goHome() }

        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    // Home stays composed while Settings is shown: rebuilding up to 100 history cards
                    // on every return held the slide back ~0.25s on the phone. Only the content moves.
                    val shift = remember { Animatable(0f) }
                    val settingsShown by remember { derivedStateOf { tab == AppTab.SETTINGS || shift.value > 0f } }
                    LaunchedEffect(tab) {
                        // Settings' first frame is the slow one; start the clock after it, or the
                        // slide is already over by the time anything is drawn.
                        if (tab == AppTab.SETTINGS) withFrameNanos { }
                        shift.animateTo(if (tab == AppTab.SETTINGS) 1f else 0f, tween(250))
                    }
                    // The keyboard covers the bottom bar too, so only the part above the bar
                    // shrinks the list; padding by the whole keyboard left a bar-high gap.
                    var barPx by remember { mutableIntStateOf(0) }
                    key(korean) {
                    Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    if (settingsShown) {
                        Box(Modifier.fillMaxSize().graphicsLayer { translationX = (1 - shift.value) * size.width }) {
                            SettingsScreen(
                                repo = settingsRepo,
                                initialPage = pendingSettingsPage,
                                onInitialPageConsumed = { pendingSettingsPage = null },
                            ) { lifecycleScope.launch { it() } }
                        }
                    }
                    // Scroll area (LazyColumn for smooth scrolling up to 500 history entries)
                    val d = data
                    val appFilters = remember(d?.entries) {
                        buildHomeAppFilters(d?.entries.orEmpty())
                    }
                    val activeApp = selectedApp?.takeIf { sel -> appFilters.any { it.raw == sel } }
                    val filteredGroups = remember(d?.entries, searchQuery, activeApp, korean) {
                        val all = d?.entries.orEmpty()
                        val q = searchQuery.trim().lowercase()
                        val filtered = all.filter { entry ->
                            (activeApp == null || entry.appLabel.trim() == activeApp) &&
                                (q.isEmpty() ||
                                    entry.after.lowercase().contains(q) ||
                                    entry.before.lowercase().contains(q) ||
                                    entry.appLabel.lowercase().contains(q))
                        }
                        // 목록 전체를 단일 기준 시각으로 그룹화해 Calendar 반복 할당을 제거한다.
                        val dayBounds = HomeDayBounds(System.currentTimeMillis())
                        val map = LinkedHashMap<String, MutableList<DictationEntry>>()
                        for (e in filtered) {
                            map.getOrPut(dayBounds.format(e.timestamp)) { mutableListOf() }.add(e)
                        }
                        map.map { DayGroup(it.key, it.value) }
                    }
                    val pcConfigured = d?.settings?.let { PcLink.configured(it) } == true
                    val homeStatus = if (d == null) HomeStatusKind.READY else resolveHomeStatus(
                        micGranted = d.micGranted,
                        a11yStuck = a11yStuck,
                        hasReadyModel = d.readyModels.isNotEmpty(),
                        bubbleOn = d.bubbleOn,
                    )

                    // WindowInsets.ime 읽기를 목록 래퍼에만 격리해 키보드 애니메이션 중 홈 전체 리컴포지션을 막는다.
                    ImeShrinkBox(
                        barPx = { barPx },
                        modifier = Modifier.fillMaxSize()
                            .graphicsLayer { translationX = -shift.value * size.width }
                            .statusBarsPadding(),
                    ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 28.dp),
                    ) {
                        item(key = "header") {
                            TopLockup(
                                status = homeStatus,
                                onStatusClick = when (homeStatus) {
                                    HomeStatusKind.SETUP_NEEDED -> ({ openSettings() })
                                    HomeStatusKind.MODEL_MISSING -> ({ openSettings(SettingsPage.MODELS) })
                                    HomeStatusKind.BUBBLE_OFF -> ({ openSettings(SettingsPage.BUBBLE) })
                                    HomeStatusKind.READY -> null
                                },
                            )
                            UpdateBanner(Modifier.padding(top = 12.dp))
                            if (a11yStuck) AccessibilityStuckBanner(Modifier.padding(top = 12.dp)) {
                                runCatching { startActivity(SetupUtils.accessibilitySettingsIntent()) }
                            }
                            Spacer(Modifier.height(14.dp))
                            StatBand(
                                data = d,
                                onOpenModels = { openSettings(SettingsPage.MODELS) },
                                onOpenDictation = { openSettings(SettingsPage.DICTATION) },
                                onOpenVoiceLock = { openSettings(SettingsPage.VOICE_LOCK) },
                                onOpenPc = { openSettings(SettingsPage.PC) },
                                onOpenVocab = { startActivity(Intent(ctx, VocabActivity::class.java)) },
                            )
                        }

                        // Unfinished recordings sit above "Recent": they're the only thing on
                        // this screen that still needs the user, so they lead.
                        if (d != null && d.unfinished.isNotEmpty()) {
                            item(key = "unfinished_header") {
                                // The expand control lives in the header, not under the list: once
                                // expanded there can be a dozen cards, and a "Show fewer" at the
                                // bottom of them is somewhere you have to go looking for.
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        tr("Unfinished"),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (d.unfinished.size > UNFINISHED_PREVIEW) {
                                        ActionText(
                                            if (showAllUnfinished) tr("Show fewer") else trf("See all %s", d.unfinished.size),
                                            onClick = { showAllUnfinished = !showAllUnfinished },
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                // Said once for the whole section rather than on every card. It is the
                                // same sentence every time, and repeating it was most of each card's height.
                                Text(
                                    if (d.unfinished.size == 1)
                                        tr("This didn't finish transcribing. The audio is still on this device.")
                                    else
                                        tr("These didn't finish transcribing. The audio is still on this device."),
                                    fontFamily = Mulish, fontSize = 12.5.sp, lineHeight = 18.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 10.dp),
                                )
                            }
                            val shown = if (showAllUnfinished) d.unfinished else d.unfinished.take(UNFINISHED_PREVIEW)
                            items(shown, key = { "unfinished:${it.id}" }) { rec ->
                                UnfinishedCard(
                                    rec = rec,
                                    playing = playingId == rec.id,
                                    readyModels = d.readyModels,
                                    onPlayToggle = { togglePlay(rec.id) },
                                    onRetry = { modelId ->
                                        stopAudio()
                                        startActivity(RewriteActivity.retryIntent(ctx, rec.id, modelId = modelId))
                                    },
                                    onDelete = {
                                        if (playingId == rec.id) stopAudio()
                                        scope.launch {
                                            withContext(Dispatchers.IO) { PendingAudio.discard(ctx, rec.id) }
                                            reload(); showToast(tr("Recording deleted"))
                                        }
                                    },
                                )
                                Spacer(Modifier.height(7.dp))
                            }
                            item(key = "unfinished_spacer") { Spacer(Modifier.height(2.dp)) }
                        }

                        item(key = "recent_header") {
                            val hasEntries = d != null && d.keepHistory && d.entries.isNotEmpty()
                            val searchVisible = hasEntries && (searchOpen || searchQuery.isNotEmpty())
                            Row(
                                Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    tr("Recent"),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                if (hasEntries) {
                                    val cs = MaterialTheme.colorScheme
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.size(34.dp)
                                            .clip(CircleShape)
                                            .background(if (searchVisible) cs.primaryContainer else Color.Transparent)
                                            .clickable {
                                                if (searchVisible) {
                                                    searchQuery = ""
                                                    searchOpen = false
                                                } else {
                                                    searchOpen = true
                                                }
                                            },
                                    ) {
                                        Icon(
                                            if (searchVisible) Icons.Default.Close else Icons.Default.Search,
                                            contentDescription = if (searchVisible) tr("Close") else tr("Search"),
                                            tint = if (searchVisible) cs.primary else cs.onSurfaceVariant,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                }
                            }
                            if (hasEntries) {
                                Column(Modifier.fillMaxWidth()) {
                                    AnimatedVisibility(visible = searchVisible) {
                                        SearchBar(
                                            query = searchQuery,
                                            onQueryChange = { searchQuery = it },
                                            autoFocus = searchOpen && searchQuery.isEmpty(),
                                            modifier = Modifier.padding(bottom = 10.dp),
                                        )
                                    }
                                }
                                if (appFilters.size > 1) {
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                                    ) {
                                        item(key = "filter:all") {
                                            FilterChipPill(
                                                label = tr("All"),
                                                selected = activeApp == null,
                                                onClick = { selectedApp = null },
                                            )
                                        }
                                        items(appFilters, key = { "filter:${it.raw}" }) { app ->
                                            FilterChipPill(
                                                label = app.display,
                                                selected = activeApp == app.raw,
                                                onClick = { selectedApp = if (activeApp == app.raw) null else app.raw },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        when {
                            d == null -> Unit
                            !d.keepHistory -> item(key = "history_off") { HistoryOffCard { tab = AppTab.SETTINGS } }
                            d.entries.isEmpty() -> item(key = "empty_history") { EmptyHistoryCard() }
                            filteredGroups.isEmpty() -> item(key = "empty_search") { EmptySearchCard() }
                            else -> filteredGroups.forEach { group ->
                                item(key = "day:${group.label}") { DayHeader(group.label) }
                                items(group.items, key = { "entry:${it.id}" }) { e ->
                                    EntryCard(
                                        entry = e,
                                        showBefore = viewBefore.contains(e.id),
                                        teachOpen = teachOpen == e.id,
                                        editOpen = editOpen == e.id,
                                        onToggleBefore = { before ->
                                            viewBefore = if (before) viewBefore + e.id else viewBefore - e.id
                                        },
                                        onCopy = {
                                            val txt = if (viewBefore.contains(e.id)) e.before else e.after
                                            copyToClipboard(txt); showToast(tr("Copied to clipboard"))
                                        },
                                        onSendToPc = if (pcConfigured) {
                                            {
                                                val txt = if (viewBefore.contains(e.id)) e.before else e.after
                                                val s = d.settings
                                                scope.launch {
                                                    showToast(tr("Sending to PC…"))
                                                    val sent = PcLink.send(s.pcHost, s.pcCode, txt, s.pcType, s.pcEnter)
                                                    val msg = when {
                                                        sent.error != null -> tr(sent.error)
                                                        sent.clipboardOnly -> tr("On the PC clipboard")
                                                        else -> tr("Sent to PC")
                                                    }
                                                    showToast(msg)
                                                }
                                            }
                                        } else null,
                                        onEdit = {
                                            editOpen = if (editOpen == e.id) null else e.id
                                            if (editOpen == e.id) teachOpen = null
                                        },
                                        onSaveEdit = { newText, pairs ->
                                            val old = e.after
                                            if (newText.isNotBlank() && newText != old) {
                                                scope.launch {
                                                    val learned = withContext(Dispatchers.IO) {
                                                        DictationHistory.update(ctx, e.id, newText)
                                                        val repo = VocabRepository(ctx)
                                                        val manual = pairs.map { it.first.trim() to it.second.trim() }
                                                            .filter { it.first.isNotEmpty() && it.second.isNotEmpty() && !it.first.equals(it.second, ignoreCase = true) }
                                                        val auto = runCatching { VocabRepository.extractCorrections(old, newText) }
                                                            .getOrDefault(emptyList())
                                                        val combined = LinkedHashMap<String, Pair<String, String>>()
                                                        for (p in manual + auto) {
                                                            combined.putIfAbsent("${p.first.lowercase()}->${p.second.lowercase()}", p)
                                                        }
                                                        val list = combined.values.toList()
                                                        // 수동·자동 추출 쌍을 일괄 학습으로 묶어 단어장 파일을 1회만 저장한다.
                                                        runCatching { repo.learnAliases(list) }
                                                        list
                                                    }
                                                    editOpen = null
                                                    reload()
                                                    val msg = when {
                                                        learned.isEmpty() -> tr("Changes saved")
                                                        learned.size == 1 -> trf("Learned: '%s' → '%s'", learned[0].first, learned[0].second)
                                                        else -> trf("Learned %s: '%s' → '%s'", learned.size, learned[0].first, learned[0].second)
                                                    }
                                                    showToast(msg)
                                                }
                                            } else {
                                                editOpen = null
                                            }
                                        },
                                        onCloseEdit = { editOpen = null },
                                        onTeach = {
                                            teachOpen = if (teachOpen == e.id) null else e.id
                                            if (teachOpen == e.id) editOpen = null
                                        },
                                        onDelete = {
                                            scope.launch {
                                                withContext(Dispatchers.IO) { DictationHistory.delete(ctx, e.id) }
                                                if (teachOpen == e.id) teachOpen = null
                                                if (editOpen == e.id) editOpen = null
                                                reload(); showToast(tr("Dictation deleted"))
                                            }
                                        },
                                        onSaveTeach = { pairs ->
                                            scope.launch {
                                                val valid = pairs.map { it.first.trim() to it.second.trim() }
                                                    .filter { it.first.isNotBlank() && it.second.isNotBlank() }
                                                if (valid.isNotEmpty()) {
                                                    withContext(Dispatchers.IO) {
                                                        VocabRepository(ctx).learnAliases(valid)
                                                    }
                                                    showToast(if (valid.size == 1) tr("Correction saved") else trf("%s corrections saved", valid.size))
                                                }
                                                teachOpen = null
                                            }
                                        },
                                        onCloseTeach = { teachOpen = null },
                                    )
                                    Spacer(Modifier.height(11.dp))
                                }
                                item(key = "day_spacer:${group.label}") { Spacer(Modifier.height(13.dp)) }
                            }
                        }
                        item(key = "bottom_spacer") { Spacer(Modifier.height(8.dp)) }
                    }
                    }
                    }

                    Box(Modifier.onSizeChanged { barPx = it.height }) {
                        AppBottomBar(tab, onHome = ::goHome, onTalk = { AppNav.talk(this@HomeActivity) }, onSettings = { tab = AppTab.SETTINGS })
                    }
                    }
                }

                // Snackbar
                AnimatedVisibility(
                    visible = toast != null,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 104.dp),
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.inverseSurface,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) {
                        Text(
                            toast ?: "",
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(16.dp, 13.dp),
                        )
                    }
                }
            }
        }
    }

    // ---------------- pieces ----------------

    /** WindowInsets.ime 높이를 읽어 하단 패딩만 갱신하는 격리 래퍼. */
    @Composable
    private fun ImeShrinkBox(
        barPx: () -> Int,
        modifier: Modifier = Modifier,
        content: @Composable () -> Unit,
    ) {
        val density = LocalDensity.current
        val pad = with(density) { (WindowInsets.ime.getBottom(density) - barPx()).coerceAtLeast(0).toDp() }
        Box(modifier.padding(bottom = pad)) {
            content()
        }
    }

    @Composable
    private fun TopLockup(status: HomeStatusKind, onStatusClick: (() -> Unit)?) {
        val cs = MaterialTheme.colorScheme
        val warn = status == HomeStatusKind.SETUP_NEEDED || status == HomeStatusKind.MODEL_MISSING
        val warnColor = Color(0xFFD98A3C)
        val statusLabel = when (status) {
            HomeStatusKind.READY -> tr("Ready")
            HomeStatusKind.BUBBLE_OFF -> tr("Bubble off")
            HomeStatusKind.MODEL_MISSING -> tr("No model")
            HomeStatusKind.SETUP_NEEDED -> tr("Setup needed")
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    painterResource(R.drawable.ic_mark),
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    tr("Soksak"),
                    fontFamily = Mulish,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    letterSpacing = (-0.02).em,
                    color = cs.onBackground,
                )
            }
            val pillMod = Modifier
                .clip(RoundedCornerShape(16.dp))
                .then(
                    if (warn) Modifier.background(warnColor.copy(alpha = 0.16f))
                    else if (status == HomeStatusKind.BUBBLE_OFF) Modifier.background(cs.surfaceVariant)
                    else Modifier
                )
                .then(if (onStatusClick != null) Modifier.clickable(onClick = onStatusClick) else Modifier)
                .padding(horizontal = if (onStatusClick != null) 10.dp else 4.dp, vertical = 5.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = pillMod,
            ) {
                Box(
                    Modifier.size(9.dp).clip(CircleShape).then(
                        when (status) {
                            HomeStatusKind.READY -> Modifier.background(DuskBrush)
                            HomeStatusKind.BUBBLE_OFF -> Modifier.background(cs.onSurfaceVariant.copy(alpha = 0.55f))
                            HomeStatusKind.MODEL_MISSING, HomeStatusKind.SETUP_NEEDED -> Modifier.background(warnColor)
                        }
                    ),
                )
                Text(
                    statusLabel.uppercase(),
                    style = TextStyle(fontFamily = PlexMono, fontSize = 10.5.sp, letterSpacing = 0.08.em).trackedFor(statusLabel),
                    color = if (warn) warnColor else cs.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }

    @Composable
    private fun StatBand(
        data: HomeData?,
        onOpenModels: () -> Unit,
        onOpenDictation: () -> Unit,
        onOpenVoiceLock: () -> Unit,
        onOpenPc: () -> Unit,
        onOpenVocab: () -> Unit,
    ) {
        val cs = MaterialTheme.colorScheme
        val stats = data?.stats
        val settings = data?.settings
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        val quietDot = if (dark) Color(0xFFE8A3C6) else Color(0xFFB4608E)
        val voiceDot = if (dark) Color(0xFF88CFAF) else Color(0xFF2E7D5B)
        val warnDot = Color(0xFFD98A3C)

        Surface(
            color = cs.surface,
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, cs.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp, 15.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    StatCell(tr("Words"), formatWordCount(stats?.totalWords ?: 0L), Modifier.weight(1f))
                    StatDivider()
                    StatCell(tr("Saved"), formatSaved(stats?.timeSavedMinutes ?: 0.0), Modifier.weight(1f))
                    StatDivider()
                    StatCell(tr("Streak"), (stats?.streakDays ?: 0).toString(), Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(cs.outline.copy(alpha = 0.55f)))
                Spacer(Modifier.height(11.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                ) {
                    val modelLabel = data?.activeModelLabel
                    StatusChip(
                        label = modelLabel ?: tr("Download model"),
                        dotColor = if (modelLabel != null) cs.primary else warnDot,
                        highlighted = modelLabel == null,
                        onClick = onOpenModels,
                    )
                    if (settings != null && settings.quietMode) {
                        StatusChip(
                            label = tr("Quiet mode"),
                            dotColor = quietDot,
                            highlighted = true,
                            onClick = onOpenDictation,
                        )
                    }
                    if (settings != null && settings.voiceIsolation) {
                        StatusChip(
                            label = tr("Isolate my voice"),
                            dotColor = voiceDot,
                            highlighted = true,
                            onClick = onOpenVoiceLock,
                        )
                    }
                    if (settings != null && PcLink.configured(settings) && PcLink.mode(settings) != PcLink.OFF) {
                        val pcName = PcLink.activeProfile(settings)?.name?.takeIf { it.isNotBlank() }
                        val pcLabel = if (pcName != null) "${tr("PC")} · $pcName" else tr(PcLink.label(PcLink.mode(settings)))
                        StatusChip(
                            label = pcLabel,
                            dotColor = cs.primary,
                            highlighted = true,
                            onClick = onOpenPc,
                        )
                    }
                    if (data != null && data.todayCount > 0) {
                        StatusChip(
                            label = trf("Today %s", data.todayCount),
                            dotColor = null,
                            highlighted = false,
                            onClick = null,
                        )
                    }
                    if (data != null && data.vocabCount > 0) {
                        StatusChip(
                            label = trf("Dict %s", data.vocabCount),
                            dotColor = null,
                            highlighted = false,
                            onClick = onOpenVocab,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
        val cs = MaterialTheme.colorScheme
        // 한글 단위("분", "시간")는 24sp 정폭 글리프가 숫자보다 크게 그려져 좁은 셀에서 넘치므로
        // 숫자에 비례하는 크기(0.65em)로 줄여 시각적 균형과 가로 여유를 함께 확보한다.
        val display = remember(value) {
            val (lead, unit) = splitStatValue(value)
            if (unit.isEmpty()) AnnotatedString(value)
            else buildAnnotatedString {
                append(lead)
                withStyle(
                    SpanStyle(
                        fontSize = 0.65.em,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.em,
                    )
                ) {
                    append(unit)
                }
            }
        }
        val valueBoxHeight = with(LocalDensity.current) { 36.sp.toDp() }
        Column(modifier) {
            Box(Modifier.width(18.dp).height(2.5.dp).clip(RoundedCornerShape(3.dp)).background(cs.primary))
            Spacer(Modifier.height(7.dp))
            // 한글 대체 글꼴이나 자동 축소로 숫자 줄 높이가 달라져도 세 칸의 라벨이 같은 높이에 오도록
            // 고정 높이 박스(36sp, 24sp 한글 대체 글꼴의 ~1.45em 수용) 안에서 수직 중앙 정렬한다.
            Box(
                modifier = Modifier.fillMaxWidth().height(valueBoxHeight),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicText(
                    text = display,
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    // 좁은 화면·큰 시스템 글꼴·긴 수치에서도 한 줄 안에서 자동 축소해 잘림과 넘침을 막는다.
                    autoSize = TextAutoSize.StepBased(
                        minFontSize = 13.sp,
                        maxFontSize = 24.sp,
                        stepSize = 0.5.sp,
                    ),
                    style = androidx.compose.material3.LocalTextStyle.current.copy(
                        fontFamily = Mulish,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 24.sp,
                        letterSpacing = (-0.02).em,
                        color = cs.onSurface,
                    ),
                )
            }
            Spacer(Modifier.height(4.dp))
            Eyebrow(label, size = 9.5f, maxLines = 1)
        }
    }

    @Composable
    private fun StatDivider() {
        Box(Modifier.padding(horizontal = 10.dp).width(1.dp).height(48.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)))
    }

    @Composable
    private fun StatusChip(
        label: String,
        dotColor: Color?,
        highlighted: Boolean,
        onClick: (() -> Unit)?,
    ) {
        val cs = MaterialTheme.colorScheme
        val tint = dotColor ?: cs.primary
        val bg = if (highlighted) tint.copy(alpha = 0.14f) else cs.surfaceVariant
        val border = if (highlighted) androidx.compose.foundation.BorderStroke(1.dp, tint.copy(alpha = 0.45f)) else null
        Surface(
            color = bg,
            shape = RoundedCornerShape(18.dp),
            border = border,
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.5.dp),
            ) {
                if (dotColor != null) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                }
                Text(
                    label,
                    fontFamily = Mulish,
                    fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 12.sp,
                    color = if (highlighted) tint else cs.onSurface,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }

    @Composable
    private fun DayHeader(label: String) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 11.dp),
        ) {
            Eyebrow(label, size = 10f, tracking = 0.14)
            Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)))
        }
    }

    @Composable
    private fun SearchBar(
        query: String,
        onQueryChange: (String) -> Unit,
        autoFocus: Boolean = false,
        modifier: Modifier = Modifier,
    ) {
        val cs = MaterialTheme.colorScheme
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(autoFocus) {
            if (autoFocus) runCatching { focusRequester.requestFocus() }
        }
        Surface(
            color = cs.surface,
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, cs.outline),
            modifier = modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.Search, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            tr("Search history…"),
                            fontFamily = Mulish,
                            fontSize = 14.sp,
                            color = cs.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = Mulish,
                            fontSize = 14.sp,
                            color = cs.onSurface,
                        ),
                        cursorBrush = SolidColor(cs.primary),
                        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = tr("Clear"),
                        tint = cs.onSurfaceVariant,
                        modifier = Modifier.size(18.dp).clip(CircleShape).clickable { onQueryChange("") },
                    )
                }
            }
        }
    }

    @Composable
    private fun FilterChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
        val cs = MaterialTheme.colorScheme
        Surface(
            color = if (selected) cs.primary else cs.surface,
            shape = RoundedCornerShape(20.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) cs.primary else cs.outline),
            modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick),
        ) {
            Text(
                label,
                fontFamily = Mulish,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 12.sp,
                color = if (selected) cs.onPrimary else cs.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 136.dp).padding(horizontal = 12.dp, vertical = 5.5.dp),
            )
        }
    }

    @Composable
    private fun EntryCard(
        entry: DictationEntry,
        showBefore: Boolean,
        teachOpen: Boolean,
        editOpen: Boolean,
        onToggleBefore: (Boolean) -> Unit,
        onCopy: () -> Unit,
        onSendToPc: (() -> Unit)?,
        onEdit: () -> Unit,
        onSaveEdit: (String, List<Pair<String, String>>) -> Unit,
        onCloseEdit: () -> Unit,
        onTeach: () -> Unit,
        onDelete: () -> Unit,
        onSaveTeach: (List<Pair<String, String>>) -> Unit,
        onCloseTeach: () -> Unit,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(14.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                // header: app + compact meta (duration · words · clock)
                val appDisplay = compactAppLabel(entry.appLabel)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier.size(22.dp).clip(RoundedCornerShape(7.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                appDisplay.take(1).uppercase(),
                                fontFamily = PlexMono, fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            appDisplay,
                            fontFamily = Mulish,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val entryMeta = "${durationLabel(entry.durationSec)} · ${trf("%s words", entry.words)} · ${clockTime(entry.timestamp)}"
                    Text(
                        entryMeta,
                        style = TextStyle(fontFamily = PlexMono, fontSize = 10.sp).trackedFor(entryMeta),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                // text (before / after) — or the inline editor when editing
                if (editOpen) {
                    EditForm(entry = entry, onSave = onSaveEdit, onCancel = onCloseEdit)
                } else {
                    Text(
                        if (showBefore) entry.before else entry.after,
                        fontFamily = Mulish,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = if (showBefore) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        fontStyle = if (showBefore) androidx.compose.ui.text.font.FontStyle.Italic else androidx.compose.ui.text.font.FontStyle.Normal,
                    )
                }

                if (teachOpen) TeachForm(onSave = onSaveTeach, onCancel = onCloseTeach)

                // footer: before/after toggle + actions (hidden while the inline editor is open)
                if (!editOpen) {
                    // Before/After only when they differ. With cleanup and polish gone, "after" is
                    // the transcript plus dictionary fixes, so most entries have nothing to compare —
                    // and the toggle plus four actions overflowed a phone-width card, squeezing
                    // Delete into a one-letter-wide column. Actions sit right; if a toggle is
                    // shown and space runs out, they wrap to their own line instead of squeezing.
                    val changed = entry.before.trim() != entry.after.trim()
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (changed) BeforeAfterToggle(showBefore, onToggleBefore) else Spacer(Modifier.width(1.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (onSendToPc != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                        .clickable(onClick = onSendToPc)
                                        .padding(8.dp, 6.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.Computer,
                                        contentDescription = tr("Send to PC"),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        tr("PC"),
                                        fontFamily = Mulish,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                            ActionText(tr("Edit"), onClick = onEdit)
                            ActionText(tr("Copy"), onClick = onCopy)
                            ActionText(tr("Teach"), onClick = onTeach)
                            ActionText(tr("Delete"), onClick = onDelete, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    private fun unfinishedReasonLabel(reason: String): String? = when (reason.trim()) {
        "" -> null
        "gate_rejected" -> tr("Not your voice")
        "empty" -> tr("Nothing recognized")
        "error" -> tr("Transcription error")
        else -> tr(reason)
    }

    /**
     * A recording whose transcription never landed. The point of the card is reassurance
     * first — the audio is still here — and a one-tap way to play or run it again.
     */
    @Composable
    private fun UnfinishedCard(
        rec: PendingRecording,
        playing: Boolean,
        readyModels: List<WhisperModelManager.WhisperModel>,
        onPlayToggle: () -> Unit,
        onRetry: (modelId: String?) -> Unit,
        onDelete: () -> Unit,
    ) {
        var modelMenuOpen by remember { mutableStateOf(false) }
        val reasonLabel = unfinishedReasonLabel(rec.reason)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(14.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = 13.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                rec.appLabel.ifBlank { tr("Dictation") },
                                fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (reasonLabel != null) {
                                Box(
                                    Modifier.clip(RoundedCornerShape(6.dp))
                                        .background(MaterialTheme.colorScheme.errorContainer)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        reasonLabel,
                                        fontFamily = Mulish,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        val meta = buildList {
                            add(durationLabel(rec.durationSec))
                            add(clockTime(rec.timestamp))
                            if (rec.quietMode) add(tr("Quiet mode"))
                            if (rec.voiceIsolation) add(tr("Isolate my voice"))
                            add(tr("audio saved"))
                        }.joinToString(" · ")
                        Text(
                            meta,
                            style = TextStyle(fontFamily = PlexMono, fontSize = 10.sp).trackedFor(meta),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onPlayToggle, modifier = Modifier.size(34.dp)) {
                        Icon(
                            if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = if (playing) tr("Stop") else tr("Play"),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    ActionText(tr("Delete"), onClick = onDelete, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(6.dp))
                    Box {
                        Row(
                            Modifier.clip(RoundedCornerShape(20.dp))
                                .background(MaterialTheme.colorScheme.primary),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tr("Retry"),
                                fontFamily = Mulish,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.clickable { onRetry(null) }
                                    .padding(
                                        start = 14.dp,
                                        end = if (readyModels.size > 1) 6.dp else 14.dp,
                                        top = 8.dp,
                                        bottom = 8.dp,
                                    ),
                            )
                            if (readyModels.size > 1) {
                                Box(
                                    Modifier.width(1.dp).height(18.dp)
                                        .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.35f)),
                                )
                                Box(
                                    Modifier.clickable { modelMenuOpen = true }
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        Icons.Default.ArrowDropDown,
                                        contentDescription = tr("Retry with model"),
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                        DropdownMenu(
                            expanded = modelMenuOpen,
                            onDismissRequest = { modelMenuOpen = false },
                        ) {
                            readyModels.forEach { m ->
                                val tag = if (m.id == rec.sttModel) " (${tr("original")})" else ""
                                DropdownMenuItem(
                                    text = { Text("${m.label}$tag") },
                                    onClick = {
                                        modelMenuOpen = false
                                        onRetry(m.id)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun BeforeAfterToggle(showBefore: Boolean, onToggle: (Boolean) -> Unit) {
        Row(
            Modifier.clip(RoundedCornerShape(9.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp),
        ) {
            SegItem(tr("Before"), selected = showBefore) { onToggle(true) }
            SegItem(tr("After"), selected = !showBefore) { onToggle(false) }
        }
    }

    @Composable
    private fun SegItem(label: String, selected: Boolean, onClick: () -> Unit) {
        Box(
            Modifier.clip(RoundedCornerShape(7.dp))
                .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(11.dp, 5.dp),
        ) {
            Text(
                label,
                fontFamily = Mulish,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 12.sp,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    @Composable
    private fun ActionText(label: String, onClick: () -> Unit, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
        Text(
            label,
            fontFamily = Mulish,
            fontWeight = FontWeight.Medium,
            fontSize = 12.5.sp,
            color = color,
            maxLines = 1,
            softWrap = false, // never break a label into a vertical strip of letters
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(8.dp, 6.dp),
        )
    }

    @Composable
    private fun TeachForm(onSave: (List<Pair<String, String>>) -> Unit, onCancel: () -> Unit) {
        // One or more corrections in a single pass — "When I say X, write Y" rows you can stack
        // before saving, so fixing several mis-heard words doesn't mean reopening the form N times.
        var pairs by remember { mutableStateOf(listOf("" to "")) }
        fun setFrom(i: Int, v: String) { pairs = pairs.toMutableList().also { it[i] = v to it[i].second } }
        fun setTo(i: Int, v: String) { pairs = pairs.toMutableList().also { it[i] = it[i].first to v } }
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(11.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Eyebrow(tr(if (pairs.size > 1) "Teach corrections" else "Teach a correction"), size = 10f, tracking = 0.1)
                pairs.forEachIndexed { i, (from, to) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)))
                    TeachField(tr("When I say"), from, { setFrom(i, it) }, "distil")
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { TeachField(tr("Write"), to, { setTo(i, it) }, "DistilWhisper") }
                        if (pairs.size > 1) {
                            Text(tr("Remove"), fontFamily = Mulish, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                    .clickable { pairs = pairs.filterIndexed { idx, _ -> idx != i }.ifEmpty { listOf("" to "") } }
                                    .padding(8.dp, 18.dp))
                        }
                    }
                }
                Text(tr("+ Add another"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { pairs = pairs + ("" to "") }.padding(6.dp, 4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.primary)
                            .clickable { onSave(pairs) }.padding(18.dp, 9.dp),
                    ) {
                        Text(tr("Save"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onPrimary)
                    }
                    Text(tr("Cancel"), fontFamily = Mulish, fontWeight = FontWeight.Medium, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onCancel).padding(14.dp, 9.dp))
                }
            }
        }
    }

    /**
     * Inline editor for a past dictation's kept text. Primary mode renders the sentence
     * with each word individually tappable — tap a mis-transcribed word and fix just that
     * word in place (no retyping the rest). A "full text" fallback exposes the whole string
     * for bigger changes. On save the caller updates the stored entry and teaches the fix.
     */
    /** Below the fix row: "Edit full text" and the Save/Cancel row, kept above the keyboard. */
    private val SAVE_ROOM = 96.dp

    @Composable
    private fun EditForm(
        entry: DictationEntry,
        onSave: (String, List<Pair<String, String>>) -> Unit,
        onCancel: () -> Unit,
    ) {
        val cs = MaterialTheme.colorScheme
        var working by remember(entry.id) { mutableStateOf(entry.after) }
        var fullText by remember(entry.id) { mutableStateOf(false) }
        var editIdx by remember(entry.id) { mutableStateOf<Int?>(null) }
        var draft by remember(entry.id) { mutableStateOf("") }
        val pairs = remember(entry.id) { mutableStateListOf<Pair<String, String>>() }

        val tokens = remember(working) { EDIT_WORD_RE.findAll(working).toList() }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(11.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, cs.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Eyebrow(tr(if (fullText) "Edit full text" else "Tap a word to fix it"), size = 10f, tracking = 0.1)

                if (fullText) {
                    Surface(
                        color = cs.surface, shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, cs.outline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(Modifier.padding(11.dp, 9.dp)) {
                            BasicTextField(
                                value = working, onValueChange = { working = it },
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    fontFamily = Mulish, fontSize = 15.sp, lineHeight = 22.sp, color = cs.onSurface,
                                ),
                                cursorBrush = SolidColor(cs.primary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                } else {
                    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                    val annotated = buildAnnotatedString {
                        append(working)
                        editIdx?.let { i ->
                            tokens.getOrNull(i)?.let { m ->
                                addStyle(SpanStyle(color = cs.primary, fontWeight = FontWeight.Bold), m.range.first, m.range.last + 1)
                            }
                        }
                    }
                    Text(
                        annotated,
                        fontFamily = Mulish, fontSize = 15.sp, lineHeight = 22.sp, color = cs.onSurface,
                        onTextLayout = { layout = it },
                        modifier = Modifier.fillMaxWidth().pointerInput(tokens) {
                            detectTapGestures { pos ->
                                val lr = layout ?: return@detectTapGestures
                                val off = lr.getOffsetForPosition(pos)
                                val idx = tokens.indexOfFirst { off >= it.range.first && off <= it.range.last + 1 }
                                if (idx >= 0) { editIdx = idx; draft = tokens[idx].value }
                            }
                        },
                    )

                    if (editIdx != null) {
                        val original = tokens.getOrNull(editIdx!!)?.value ?: ""
                        // Open the keyboard on the tapped word, and keep the fix row plus the
                        // Save row under it ([SAVE_ROOM]) clear of the keyboard, not just the field.
                        val fixArea = remember { BringIntoViewRequester() }
                        val focus = remember { FocusRequester() }
                        var fixSize by remember { mutableStateOf(IntSize.Zero) }
                        val density = LocalDensity.current
                        val imeBottom = WindowInsets.ime.getBottom(density)
                        LaunchedEffect(editIdx) { runCatching { focus.requestFocus() } }
                        LaunchedEffect(editIdx, imeBottom, fixSize) {
                            if (fixSize != IntSize.Zero) {
                                val room = with(density) { SAVE_ROOM.toPx() }
                                fixArea.bringIntoView(Rect(0f, 0f, fixSize.width.toFloat(), fixSize.height + room))
                            }
                        }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.bringIntoViewRequester(fixArea).onSizeChanged { fixSize = it },
                        ) {
                            Text(trf("Fix “%s”", original), fontFamily = Mulish, fontSize = 11.sp, color = cs.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(
                                    color = cs.surface, shape = RoundedCornerShape(8.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, cs.outline),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Box(Modifier.padding(11.dp, 9.dp)) {
                                        BasicTextField(
                                            value = draft, onValueChange = { draft = it }, singleLine = true,
                                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                                fontFamily = Mulish, fontSize = 14.sp, color = cs.onSurface,
                                            ),
                                            cursorBrush = SolidColor(cs.primary),
                                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                                        )
                                    }
                                }
                                Text(
                                    tr("Set"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = cs.primary,
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                                        val i = editIdx
                                        val m = i?.let { tokens.getOrNull(it) }
                                        val fixed = draft.trim()
                                        if (m != null && fixed.isNotEmpty() && !fixed.equals(m.value, ignoreCase = true)) {
                                            pairs.add(m.value to fixed)
                                            working = working.replaceRange(m.range, fixed)
                                        }
                                        editIdx = null
                                    }.padding(10.dp, 8.dp),
                                )
                                Text(
                                    tr("Cancel"), fontFamily = Mulish, fontSize = 13.sp, color = cs.onSurfaceVariant,
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { editIdx = null }.padding(8.dp, 8.dp),
                                )
                            }
                        }
                    }
                }

                Text(
                    tr(if (fullText) "Fix words" else "Edit full text"),
                    fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = cs.primary,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { fullText = !fullText; editIdx = null }.padding(6.dp, 4.dp),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.clip(RoundedCornerShape(20.dp)).background(cs.primary)
                            .clickable { onSave(working, pairs.toList()) }.padding(18.dp, 9.dp),
                    ) {
                        Text(tr("Save"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = cs.onPrimary)
                    }
                    Text(
                        tr("Cancel"), fontFamily = Mulish, fontWeight = FontWeight.Medium, fontSize = 13.sp, color = cs.onSurfaceVariant,
                        modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable(onClick = onCancel).padding(14.dp, 9.dp),
                    )
                }
            }
        }
    }

    @Composable
    private fun TeachField(label: String, value: String, onChange: (String) -> Unit, placeholder: String) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, fontFamily = Mulish, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(Modifier.padding(11.dp, 9.dp)) {
                    if (value.isEmpty()) {
                        Text(placeholder, fontFamily = Mulish, fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = Mulish, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    @Composable
    private fun HistoryOffCard(onOpen: () -> Unit) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        ) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.size(46.dp).clip(CircleShape).background(DuskBrush), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_mark), null, tint = MarkLight, modifier = Modifier.size(26.dp))
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(tr("History is off"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface)
                    Text(tr("Nothing is saved to disk. Tap to turn it on in Settings."),
                        fontFamily = Mulish, fontSize = 12.5.sp, lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    @Composable
    private fun EmptyHistoryCard() {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth().padding(36.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(tr("No history yet"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(tr("Your dictations will appear here."), fontFamily = Mulish, fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    private fun EmptySearchCard() {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(tr("No matching dictations"), fontFamily = Mulish, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(tr("Try a different keyword or app filter."), fontFamily = Mulish, fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    private fun Eyebrow(
        text: String,
        size: Float = 11f,
        tracking: Double = 0.1,
        maxLines: Int = Int.MAX_VALUE,
    ) {
        Text(
            text.uppercase(),
            style = TextStyle(fontFamily = PlexMono, fontSize = size.sp, letterSpacing = tracking.em).trackedFor(text),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = maxLines,
            overflow = if (maxLines == 1) TextOverflow.Ellipsis else TextOverflow.Clip,
        )
    }

    // ---------------- nav ----------------


    private fun copyToClipboard(text: String) {
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("dictation", text))
    }

    /**
     * Second line of defence behind [BootReceiver]: if the user wants the bubble but it isn't
     * running, start it when they open the app. Covers the cases the boot broadcast misses, which
     * on real devices is most of them — an OEM battery manager killing the service, a force-stop,
     * or an aggressive task-killer. Cheap: a SharedPreferences read and a static check.
     */
    private fun restoreBubbleIfWanted(ctx: Context) {
        // Running but without the microphone (started at boot, or restarted by the system in
        // the background): a start from this visible activity lets it acquire it now.
        if (BubbleService.isRunning && BubbleService.micReady) return
        if (!BubblePrefs.enabled(ctx)) return
        if (!SetupUtils.canDrawOverlays(ctx)) return
        try {
            SetupUtils.startBubble(ctx)
        } catch (e: Exception) {
            android.util.Log.w("HomeActivity", "couldn't restore the bubble", e)
        }
    }

    // ---------------- data + formatting ----------------

    private suspend fun loadHome(ctx: Context, settings: Settings): HomeData {
        val keep = DictationHistory.keepHistory(ctx)
        val entries = if (keep) DictationHistory.all(ctx) else emptyList()
        // "Unfinished" is derived, never stored: a saved recording with no result that nothing
        // is currently transcribing. After a crash that set is exactly right with no repair.
        val unfinished = if (keep) PendingAudio.unfinished(ctx) else emptyList()
        val readyModels = WhisperModelManager.MODELS.filter { WhisperModelManager.isReady(ctx, it.id) }
        val activeId = if (settings.quietMode) settings.quietModel else OnDeviceStt.resolveModel(ctx, settings.sttModel)
        val activeModel = readyModels.firstOrNull { it.id == activeId } ?: readyModels.firstOrNull()
        val activeModelLabel = activeModel?.let { ModelPicker.compactModelLabel(it.label) }
        val todayCount = countTodayEntries(entries)
        val vocabCount = runCatching { VocabRepository(ctx).get().size }.getOrDefault(0)
        val micGranted = SetupUtils.micGranted(ctx)
        val bubbleOn = BubbleService.isRunning || (BubblePrefs.enabled(ctx) && SetupUtils.canDrawOverlays(ctx))
        return HomeData(
            keepHistory = keep,
            entries = entries,
            stats = DictationHistory.stats(ctx),
            unfinished = unfinished,
            settings = settings,
            readyModels = readyModels,
            activeModelLabel = activeModelLabel,
            todayCount = todayCount,
            vocabCount = vocabCount,
            micGranted = micGranted,
            bubbleOn = bubbleOn,
        )
    }

    private fun formatSaved(minutes: Double): String = formatHomeSavedTime(minutes)

    private fun durationLabel(sec: Int): String = "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"

    private fun clockTime(ts: Long): String = formatHomeClockTime(ts)
}

private val EDIT_WORD_RE = Regex("[\\p{L}\\p{N}'’.@/-]+")

private val HOME_CLOCK_KO = ThreadLocal.withInitial { SimpleDateFormat("a h:mm", Locale.KOREAN) }
private val HOME_CLOCK_EN = ThreadLocal.withInitial { SimpleDateFormat("h:mm a", Locale.US) }
private val HOME_WEEKDAY_KO = ThreadLocal.withInitial { SimpleDateFormat("EEEE", Locale.KOREAN) }
private val HOME_WEEKDAY_EN = ThreadLocal.withInitial { SimpleDateFormat("EEEE", Locale.US) }
private val HOME_FULL_DAY_KO = ThreadLocal.withInitial { SimpleDateFormat("M월 d일 · EEEE", Locale.KOREAN) }
private val HOME_FULL_DAY_EN = ThreadLocal.withInitial { SimpleDateFormat("EEEE · MMM d", Locale.US) }

/** 단일 기준 시각(nowMs)의 날짜 경계를 1회 계산해 수백 건의 기록 그룹 라벨을 O(1) 비교로 생성한다. */
private class HomeDayBounds(nowMs: Long) {
    private val todayStart: Long
    private val tomorrowStart: Long
    private val yesterdayStart: Long
    private val sixDaysAgoStart: Long

    init {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        todayStart = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, 1)
        tomorrowStart = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -2)
        yesterdayStart = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -5)
        sixDaysAgoStart = cal.timeInMillis
    }

    fun format(ts: Long): String = when {
        ts in todayStart until tomorrowStart -> tr("Today")
        ts in yesterdayStart until todayStart -> tr("Yesterday")
        ts in sixDaysAgoStart until yesterdayStart -> {
            val fmt = (if (I18n.korean) HOME_WEEKDAY_KO else HOME_WEEKDAY_EN).get()!!
            fmt.timeZone = TimeZone.getDefault()
            fmt.format(Date(ts))
        }
        else -> {
            val fmt = (if (I18n.korean) HOME_FULL_DAY_KO else HOME_FULL_DAY_EN).get()!!
            fmt.timeZone = TimeZone.getDefault()
            fmt.format(Date(ts))
        }
    }
}

internal enum class HomeStatusKind { READY, BUBBLE_OFF, MODEL_MISSING, SETUP_NEEDED }

internal data class HomeAppFilter(val raw: String, val display: String)

/** 홈 우상단 실시간 런타임 상태 배지를 결정한다. */
internal fun resolveHomeStatus(
    micGranted: Boolean,
    a11yStuck: Boolean,
    hasReadyModel: Boolean,
    bubbleOn: Boolean,
): HomeStatusKind = when {
    !micGranted || a11yStuck -> HomeStatusKind.SETUP_NEEDED
    !hasReadyModel -> HomeStatusKind.MODEL_MISSING
    !bubbleOn -> HomeStatusKind.BUBBLE_OFF
    else -> HomeStatusKind.READY
}

/** 오늘(로컬 자정 이후) 기록된 받아쓰기 개수를 센다. */
internal fun countTodayEntries(entries: List<DictationEntry>, nowMs: Long = System.currentTimeMillis()): Int {
    val startOfDay = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return entries.count { it.timestamp >= startOfDay }
}

/** 원시 Android 패키지/라벨을 읽기 좋은 짧은 앱 이름으로 정리한다. */
internal fun compactAppLabel(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return trimmed
    return when (trimmed.lowercase(Locale.US)) {
        "googlequicksearchbox", "com.google.android.googlequicksearchbox" -> "Google"
        "com.android.chrome" -> "Chrome"
        "com.kakao.talk" -> "KakaoTalk"
        else -> {
            val base = if ('.' in trimmed && !trimmed.contains(' ')) {
                trimmed.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
            } else trimmed
            base
        }
    }
}

/** 기록 빈도 내림차순(동률이면 최근 사용순)으로 홈 앱 필터 목록을 만든다. */
internal fun buildHomeAppFilters(entries: List<DictationEntry>): List<HomeAppFilter> {
    if (entries.isEmpty()) return emptyList()
    val counts = LinkedHashMap<String, Int>()
    for (e in entries) {
        val label = e.appLabel.trim()
        if (label.isEmpty()) continue
        counts[label] = (counts[label] ?: 0) + 1
    }
    return counts.entries
        .sortedByDescending { it.value }
        .map { HomeAppFilter(raw = it.key, display = compactAppLabel(it.key)) }
}

internal fun formatHomeSavedTime(minutes: Double): String {
    if (minutes < 1) return trf("%sm", 0)
    val hours = minutes / 60.0
    return when {
        hours >= 99.95 -> trf("%sh", Math.round(hours))
        minutes >= 60 -> trf("%sh", "%.1f".format(Locale.US, hours))
        else -> trf("%sm", minutes.toInt())
    }
}

/** 통계 값 문자열을 앞쪽 숫자 부분과 뒤쪽 한글 단위 접미사("분", "시간" 등)로 나눈다. */
internal fun splitStatValue(value: String): Pair<String, String> {
    var splitIdx = value.length
    while (splitIdx > 0 && value[splitIdx - 1] in '가'..'힣') {
        splitIdx--
    }
    return if (splitIdx in 1 until value.length) {
        value.substring(0, splitIdx) to value.substring(splitIdx)
    } else {
        value to ""
    }
}

internal fun formatHomeClockTime(ts: Long): String {
    val fmt = (if (I18n.korean) HOME_CLOCK_KO else HOME_CLOCK_EN).get()!!
    fmt.timeZone = TimeZone.getDefault()
    return fmt.format(Date(ts))
}

internal fun formatHomeDayLabel(ts: Long, nowMs: Long = System.currentTimeMillis()): String =
    HomeDayBounds(nowMs).format(ts)

/** The stat band's word count: exact while it fits the cell, then at most six characters. */
internal fun formatWordCount(n: Long): String = when {
    n < 10_000 -> "%,d".format(n)
    n < 999_950 -> "%.1fK".format(n / 1_000.0)
    else -> "%.1fM".format(n / 1_000_000.0)
}
