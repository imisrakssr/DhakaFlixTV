package com.israk.dhakaflix.player

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.israk.dhakaflix.DhakaFlixApp
import com.israk.dhakaflix.data.PlayItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Holds all player state; the Compose UI only reads it and calls the actions below. */
class PlayerController(
    private val activity: ComponentActivity,
    private val app: DhakaFlixApp,
    initialPlaylist: List<PlayItem>,
    startIndex: Int,
    private val startMode: String,
) : EngineListener {

    enum class Panel { AUDIO, SUBS, SYNC, AUDIO_SYNC, SPEED, ASPECT, OPTIONS, SUB_SIZE, SUB_COLOR, SLEEP, SERVER, BOOST }

    val playlist = mutableStateListOf<PlayItem>().apply { addAll(initialPlaylist) }

    private val repo = app.library
    private val settings = app.settings
    private val scope = activity.lifecycleScope

    var index by mutableIntStateOf(startIndex)
        private set
    val current: PlayItem get() = playlist[index]
    val hasNext: Boolean get() = index < playlist.lastIndex

    var kind by mutableStateOf(if (settings.engine.value == "vlc") EngineKind.VLC else EngineKind.EXO)
        private set
    var engine by mutableStateOf<VideoEngine?>(null)
        private set
    var viewGeneration by mutableIntStateOf(0)
        private set

    var isPlaying by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(true)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set

    var controlsVisible by mutableStateOf(true)
    var interaction by mutableIntStateOf(0)
        private set
    var panel by mutableStateOf<Panel?>(null)
    var resumeAsk by mutableStateOf<Long?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var toast by mutableStateOf<String?>(null)

    var ownSubUrl by mutableStateOf<String?>(null)
        private set
    private var cues: List<Cue> = emptyList()
    var subtitleText by mutableStateOf<String?>(null)
        private set
    var subDelay by mutableLongStateOf(settings.subDelay.value)
        private set
    var audioDelay by mutableLongStateOf(settings.audioDelay.value)
        private set

    /** Exit confirmation shown when BACK is pressed during playback. */
    var exitAsk by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
        private set
    var scaleMode by mutableIntStateOf(0)
        private set

    // ---- servers: the DhakaFlix file plus the same title on other servers (AltServers)
    /** The other copies found for what's playing; empty until the lookup finishes. */
    var altCopies by mutableStateOf<List<com.israk.dhakaflix.data.AltServers.Alt>>(emptyList())
        private set
    var altSearching by mutableStateOf(false)
        private set
    /** Copy being played instead of the DhakaFlix file (null = DhakaFlix). Progress stays on the DhakaFlix file. */
    var altPlaying by mutableStateOf<com.israk.dhakaflix.data.AltServers.Alt?>(null)
        private set
    val playingUrl: String get() = altPlaying?.url ?: current.url
    private var altJob: kotlinx.coroutines.Job? = null

    private suspend fun lookupAlternatives(p: PlayItem): List<com.israk.dhakaflix.data.AltServers.Alt> {
        altJob?.cancel()
        altCopies = emptyList()
        altSearching = true
        val found = kotlinx.coroutines.withTimeoutOrNull(7_000) {
            val m = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.items().get(p.itemId) }
            runCatching { com.israk.dhakaflix.data.AltServers.find(m, p) }.getOrDefault(emptyList())
        } ?: emptyList()
        // how fast each copy answers right now: the best server goes first (not just the 1080p one)
        val speeds = if (found.isEmpty()) emptyMap()
        else com.israk.dhakaflix.data.AltServers.probe(listOf(p.url) + found.map { it.url })
        if (current.url == p.url) { serverSpeed = speeds; altCopies = found; altSearching = false }
        return found
    }

    /** ms to first byte per copy URL from the last check (null = didn't answer). */
    var serverSpeed by mutableStateOf<Map<String, Long?>>(emptyMap())
        private set

    /** Whether a copy answered the last check (unknown counts as yes). */
    fun answers(alt: com.israk.dhakaflix.data.AltServers.Alt?): Boolean {
        val u = alt?.url ?: current.url
        return !serverSpeed.containsKey(u) || serverSpeed[u] != null
    }

    /** Switch to another server's copy (null = back to DhakaFlix), carrying on from the same spot. */
    fun selectServer(alt: com.israk.dhakaflix.data.AltServers.Alt?) {
        panel = null
        if (alt?.url == altPlaying?.url) return
        val pos = maxOf(engine?.position ?: position, 0L)
        save()
        altPlaying = alt
        preferredServer = alt?.server ?: com.israk.dhakaflix.data.AltServers.serverOf(current.url)
        error = null
        triedFallback = false
        clearOwnSubs()
        subsChecked = false
        audioChecked = false
        tracksRestored = false
        toast = alt?.let { "${it.server} · ${it.label}" } ?: com.israk.dhakaflix.data.AltServers.serverOf(current.url)
        start(pos)
    }

    /** Library entry of what's playing (for the pause screen) + the current episode's TMDB info. */
    /** False until the title actually starts showing: the poster-and-logo loading screen is up till then. */
    var firstFrame by mutableStateOf(false)
        private set
    /** Loaded up to here (ms). */
    var buffered by mutableLongStateOf(0L)
        private set

    var meta by mutableStateOf<com.israk.dhakaflix.data.db.ItemEntity?>(null)
        private set
    var episodeInfo by mutableStateOf<com.israk.dhakaflix.data.tmdb.TmdbEpisode?>(null)
        private set
    /** "You're watching" screen shown after a while in pause. */
    var pauseInfo by mutableStateOf(false)

    private var tracksRestored = false

    // ---- skip intro (learned per series from the user's own fast-forward)
    private val introStore = settings.store("intro_memory")
    /** Files last played in the other player than the one set in Settings (e.g. LibVLC after ExoPlayer failed). */
    private val engineStore = settings.store("engine_memory")
    private fun defaultKind() = if (settings.engine.value == "vlc") EngineKind.VLC else EngineKind.EXO
    private fun rememberEngine() {
        val url = current.url
        if (kind == defaultKind()) engineStore.edit().remove(url).apply()
        else engineStore.edit().putString(url, if (kind == EngineKind.VLC) "vlc" else "exo").apply()
    }
    var introWindow by mutableStateOf<Pair<Long, Long>?>(null)
        private set
    private var introSkipped = false
    private var seekOrigin = -1L
    val showSkipIntro: Boolean
        get() {
            val w = introWindow ?: return false
            return !introSkipped && isEpisode && position in (w.first - 1500)..(w.second - 4000)
        }

    /** Series episode (also when the file name didn't give an episode number). */
    private val isEpisode: Boolean get() = current.episode != null || meta?.isSeries == true

    fun skipIntro() {
        val w = introWindow ?: return
        introSkipped = true
        engine?.seekTo(w.second)
        position = w.second
    }

    // ---- sleep timer
    /** elapsedRealtime when playback should pause; 0 = off. */
    var sleepAt by mutableLongStateOf(0L)
        private set
    var sleepEndOfEpisode by mutableStateOf(false)
        private set
    fun setSleep(minutes: Int?) {
        // minutes: null = end of episode, 0 = off
        sleepEndOfEpisode = minutes == null
        sleepAt = if (minutes != null && minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0L
        panel = PlayerController.Panel.OPTIONS
    }

    /** Short player messages in the app language. */
    private fun tr(en: String, dhk: String) = if (settings.language.value == "dhk") dhk else en

    // ---- night mode
    var nightMode by mutableStateOf(settings.nightMode.value)
        private set
    fun toggleNightMode() {
        nightMode = !nightMode
        settings.setNightMode(nightMode)
        engine?.setNightMode(nightMode)
        toast = tr("🌙 Night mode: " + if (nightMode) "On" else "Off", "🌙 নাইট মোড: " + if (nightMode) "চালু" else "বন্ধ")
    }

    private var pendingStart: Long? = null
    private var triedFallback = false
    private var endedHandled = false
    private var lastSave = 0L
    private var seekTarget = -1L
    private var seekJob: kotlinx.coroutines.Job? = null
    private var seekAt = 0L
    private var fetchedNextSeasonFor: Int? = null

    /** Last hidden-controls seek, for the on-screen "+10s" bubble. */
    var seekFlashAt by mutableLongStateOf(0L)
        private set
    var seekFlashDelta by mutableLongStateOf(0L)
        private set

    /** Seek preview frames + when the user last moved the seek position. */
    val thumbs = SeekThumbnailer(
        scope,
        lowEnd = (activity.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).let { am ->
            am.isLowRamDevice || android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem < 2_500_000_000L
        },
        // TV: no seek thumbnails at all (reading frames competed with the video and slowed the TV stick);
        // seeking there shows the slim time bar only
        enabled = !com.israk.dhakaflix.MainActivity.isTvDevice(activity),
    )
    var previewAt by mutableLongStateOf(0L)
        private set
    val previewTarget: Long get() = seekTarget

    /** "Up next" card in the last 40 seconds of an episode. */
    val showUpNext: Boolean
        get() = hasNext && current.episode != null && duration > 120_000 && duration - position in 1L..40_000L

    val nextItem: PlayItem? get() = playlist.getOrNull(index + 1)

    fun begin() { scope.launch { prepare(index, startMode) } }

    private suspend fun prepare(i: Int, mode: String) {
        index = i
        subsChecked = false
        audioChecked = false
        tracksRestored = false
        pauseInfo = false
        introSkipped = false
        // a file last played in a particular player opens in that one again; others keep this session's
        // player (the Settings one at first, or the one switched to for an earlier episode)
        kind = when (engineStore.getString(playlist[i].url, null)) {
            "vlc" -> EngineKind.VLC
            "exo" -> EngineKind.EXO
            else -> kind
        }
        introWindow = introStore.getString(playlist[i].itemId, null)?.split(',')
            ?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
        loadMeta(playlist[i])
        firstFrame = false
        altPlaying = null
        serverAsk = false
        afterServer = null
        prefetchNextSeason()
        error = null; panel = null; endedHandled = false; triedFallback = false
        clearOwnSubs()
        position = 0; duration = 0
        val saved = repo.savedPosition(playlist[i].url)
        val resumable = saved?.takeIf {
            !it.completed && it.positionMs > 20_000 && (it.durationMs == 0L || it.positionMs < it.durationMs * 0.95)
        }?.positionMs
        val go: () -> Unit = {
            when {
                mode == PlayerActivity.MODE_START || resumable == null -> start(0)
                // no "Resume or start over?" question: a saved position always resumes
                else -> start(resumable)
            }
        }
        // Which server? Look for the other copies first; ask when there is a choice.
        engine?.pause()
        buffering = true
        val p = playlist[i]
        val found = lookupAlternatives(p)
        if (current.url != p.url) return
        val pref = preferredServer
        when {
            found.isEmpty() -> go()
            // next episodes keep the server picked for this session
            pref != null -> {
                altPlaying = if (pref == com.israk.dhakaflix.data.AltServers.serverOf(p.url)) null else found.firstOrNull { it.server == pref }
                go()
            }
            // no question: the best server plays (DhakaFlix whenever it answers, else the fastest that does);
            // another one can still be picked from the Server button on the controls
            else -> {
                val best = serverChoices().firstOrNull()
                altPlaying = best
                preferredServer = best?.server ?: com.israk.dhakaflix.data.AltServers.serverOf(p.url)
                go()
            }
        }
    }

    /** Label of the copy the title opened with (server + quality). */
    val originLabel: String
        get() {
            val server = com.israk.dhakaflix.data.AltServers.serverOf(current.url)
            val q = if (server == "DhakaFlix") meta?.quality else com.israk.dhakaflix.data.AltServers.labels[current.url]
            return listOfNotNull(server, q).joinToString("  ·  ")
        }

    /**
     * The choices, best server first: the ones answering now, DhakaFlix before the others, then the fastest (speeds within ~0.4 s count
     * as the same, then the better quality wins); servers that didn't answer go last. null = the original copy.
     */
    fun serverChoices(): List<com.israk.dhakaflix.data.AltServers.Alt?> =
        (listOf<com.israk.dhakaflix.data.AltServers.Alt?>(null) + altCopies).sortedWith(
            compareBy<com.israk.dhakaflix.data.AltServers.Alt?>(
                { a -> if (answers(a)) 0 else 1 },
                // DhakaFlix first whenever it answers
                { a -> if ((a?.url ?: current.url).contains("172.16.50.")) 0 else 1 },
                { a -> serverSpeed[a?.url ?: current.url]?.let { it / 400 } ?: Long.MAX_VALUE },
                { a -> com.israk.dhakaflix.data.AltServers.qualityRank(a?.label ?: originLabel) },
            )
        )

    /** "Choose a server" screen before playback starts. */
    var serverAsk by mutableStateOf(false)
        private set
    private var afterServer: (() -> Unit)? = null
    /** Server picked in this player session (kept for the following episodes). */
    private var preferredServer: String? = null

    fun pickServer(alt: com.israk.dhakaflix.data.AltServers.Alt?) {
        if (!serverAsk) return
        serverAsk = false
        altPlaying = alt
        preferredServer = alt?.server ?: com.israk.dhakaflix.data.AltServers.serverOf(current.url)
        buffering = true
        afterServer?.invoke()
        afterServer = null
    }

    private fun loadMeta(p: PlayItem) {
        scope.launch {
            val m = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.db.items().get(p.itemId) }
            meta = m
            episodeInfo = null
            val tmdb = m?.tmdbId
            if (m?.isSeries == true && tmdb != null && p.season != null && p.episode != null) {
                episodeInfo = repo.tmdbSeason(tmdb, p.season)[p.episode]
            }
        }
    }

    /** When the last loaded episode starts, append the next season so "Next" keeps working. */
    private fun prefetchNextSeason() {
        val cur = current
        val season = cur.season ?: return
        if (index != playlist.lastIndex || fetchedNextSeasonFor == season) return
        fetchedNextSeasonFor = season
        scope.launch {
            val more = repo.nextSeasonPlaylist(cur.itemId, season)
            if (more.isNotEmpty() && playlist.none { it.url == more.first().url }) playlist.addAll(more)
        }
    }

    fun answerResume(resume: Boolean) {
        val p = resumeAsk ?: 0L
        resumeAsk = null
        start(if (resume) p else 0L)
    }

    /** Where the loading cover says playback starts (0 = from the beginning). */
    var startingAt by mutableLongStateOf(0L)
        private set

    private fun start(pos: Long) {
        pendingStart = pos
        startingAt = pos
        rememberEngine()
        val e = engine
        if (e == null || e.kind != kind) recreateEngine() else loadInto(e)
    }

    private fun recreateEngine() {
        engine?.release()
        engine = createEngine()
        viewGeneration++
    }

    var subSize by mutableIntStateOf(settings.subSize.value)
        private set
    var subColor by mutableIntStateOf(settings.subColor.value)
        private set
    val subScale: Float get() = com.israk.dhakaflix.data.AppSettings.SUB_SCALES[subSize.coerceIn(0, 3)]
    val subColorArgb: Int get() = com.israk.dhakaflix.data.AppSettings.SUB_COLORS[subColor.coerceIn(0, 3)].first

    private fun createEngine(): VideoEngine =
        (if (kind == EngineKind.EXO) ExoEngine(activity, settings.subsDefault.value)
        else VlcEngine(activity, settings.subsDefault.value, subScale, subColorArgb, settings.volumeBoost.value))
            .also { it.listener = this; it.setAudioDelay(audioDelay); it.setSubtitleStyle(subScale, subColorArgb); it.setNightMode(nightMode); it.setVolumeBoost(settings.volumeBoost.value) }

    fun setSubtitleSize(i: Int) {
        subSize = i; settings.setSubSize(i)
        engine?.setSubtitleStyle(subScale, subColorArgb)
        if (kind == EngineKind.VLC) toast = tr("VLC: from the next video", "VLC: পরের ভিডিও থেইকা")
        panel = Panel.SUBS
    }

    fun setSubtitleColor(i: Int) {
        subColor = i; settings.setSubColor(i)
        engine?.setSubtitleStyle(subScale, subColorArgb)
        if (kind == EngineKind.VLC) toast = tr("VLC: from the next video", "VLC: পরের ভিডিও থেইকা")
        panel = Panel.SUBS
    }

    /** Called by the AndroidView factory whenever [viewGeneration] changes. */
    fun viewFor(ctx: Context): View {
        val e = engine ?: createEngine().also { engine = it }
        val v = e.createView(ctx)
        loadInto(e)
        return v
    }

    private fun loadInto(e: VideoEngine) {
        val startAt = pendingStart ?: return
        pendingStart = null
        val item = current
        val alt = altPlaying
        // a copy from another server: the DhakaFlix .srt files belong to a different release, so leave them out
        val fileSubs = if (alt != null) emptyList() else item.subs
        val engineSubs = if (e.kind == EngineKind.VLC) fileSubs else fileSubs.filterNot { SubtitleParser.isOwnRendered(it) }
        val mem = TrackMemory.forFile(item.url) ?: TrackMemory.forTitle(item.itemId)
        // picture size: what was picked for this title, else the default from Settings (zoom unless changed)
        scaleMode = mem?.aspect ?: settings.defaultAspect.value
        e.load(alt?.url ?: item.url, startAt, engineSubs)
        buffering = true
        // the controls stay hidden while the title opens (poster + breathing logo); a key press or a
        // touch brings them up
        controlsVisible = false
        scope.launch {
            delay(1500)
            engine?.let {
                if (speed != 1f) it.setSpeed(speed)
                it.setScale(scaleMode)
                if (it.supportsSubtitleDelay && subDelay != 0L) it.setSubtitleDelay(subDelay)
                if (audioDelay != 0L) it.setAudioDelay(audioDelay)
            }
        }
        val memSub = mem?.sub
        if (alt != null) {
            // embedded tracks only on another server's copy
        } else if (e.kind == EngineKind.EXO && memSub != null && memSub.startsWith("ext:")) {
            // remembered external subtitle: this file's own, or (next episode) its first external one
            val url = memSub.removePrefix("ext:").takeIf { it in item.subs } ?: item.subs.firstOrNull { SubtitleParser.isOwnRendered(it) }
            if (url != null) { subsChecked = true; selectOwnSub(url) }
        } else if (memSub == null && e.kind == EngineKind.EXO && settings.subsDefault.value) {
            // external .srt next to the video is usually the better match: load it right away
            item.subs.firstOrNull { SubtitleParser.isOwnRendered(it) }?.let { subsChecked = true; selectOwnSub(it) }
        }
    }

    // ------------------------------------------------------------ periodic

    private var subsChecked = false

    /** "Subtitles on by default": if nothing got picked automatically, turn the first one on. */
    private fun ensureDefaultSubs(e: VideoEngine) {
        if (subsChecked || !settings.subsDefault.value) return
        subsChecked = true
        if (ownSubUrl != null) return
        val tracks = e.textTracks()
        if (tracks.any { it.selected }) return
        val own = current.subs.firstOrNull { SubtitleParser.isOwnRendered(it) }
        when {
            e.kind == EngineKind.EXO && own != null -> selectOwnSub(own)
            tracks.isNotEmpty() -> e.selectText(tracks.first().id)
        }
    }

    private var audioChecked = false

    /**
     * Audio language from Settings (Hindi unless changed): when a file has more than one audio track and none
     * was picked for this title before, switch to that language if the file has it. Both players.
     */
    private fun ensureDefaultAudio(e: VideoEngine) {
        audioChecked = true
        val lang = settings.audioLang.value
        if (lang.isEmpty()) return
        val mem = TrackMemory.forFile(current.url) ?: TrackMemory.forTitle(current.itemId)
        if (mem?.audioId != null) return
        val tracks = e.audioTracks()
        if (tracks.size < 2) return
        val names = when (lang) {
            "hi" -> listOf("hindi", "hin", "हिन्दी", "हिंदी")
            "en" -> listOf("english", "eng")
            "bn" -> listOf("bangla", "bengali", "ben", "বাংলা")
            else -> listOf(lang)
        }
        val want = tracks.firstOrNull { t ->
            val l = t.label.lowercase()
            names.any { n -> Regex("(^|[^a-z])" + Regex.escape(n) + "([^a-z]|$)").containsMatchIn(l) }
        } ?: return
        if (!want.selected) e.selectAudio(want.id)
    }

    /** Re-apply the audio / subtitle remembered for this file (or title). */
    private fun restoreTracks(e: VideoEngine) {
        tracksRestored = true
        val item = current
        val mem = TrackMemory.forFile(item.url) ?: TrackMemory.forTitle(item.itemId) ?: return
        fun pick(list: List<TrackOption>, id: String?, label: String?): TrackOption? =
            list.firstOrNull { it.id == id && it.label == label } ?: list.firstOrNull { label != null && it.label == label }
                ?: list.firstOrNull { it.id == id }
        if (mem.audioId != null || mem.audioLabel != null) {
            val a = pick(e.audioTracks(), mem.audioId, mem.audioLabel)
            if (a != null && !a.selected) e.selectAudio(a.id)
        }
        when (val sub = mem.sub) {
            null -> Unit
            "off" -> { subsChecked = true; clearOwnSubs(); e.selectText(null) }
            else -> if (!sub.startsWith("ext:")) {
                val t = pick(e.textTracks(), sub, mem.subLabel)
                if (t != null) { subsChecked = true; clearOwnSubs(); if (!t.selected) e.selectText(t.id) }
            }
        }
    }

    fun tick() {
        val e = engine ?: return
        if (seekJob?.isActive != true && SystemClock.elapsedRealtime() - seekAt > 900) position = e.position
        duration = e.duration
        if (!tracksRestored && duration > 0 && position > 1000) restoreTracks(e)
        if (!subsChecked && duration > 0 && position > 1500) ensureDefaultSubs(e)
        if (!audioChecked && duration > 0 && position > 1200) ensureDefaultAudio(e)
        isPlaying = e.isPlaying
        buffering = e.isBuffering
        buffered = e.bufferedPosition.coerceAtLeast(position)
        if (!firstFrame && isPlaying && !buffering && e.position > 0) firstFrame = true
        // fill the seek-preview strip slowly while the film plays smoothly
        // Filling the thumbnail strip decodes frames from a second copy of the stream. On a TV stick that
        // competes with the video decoder and makes playback stutter, so there it's done only while paused
        // (during playback a thumbnail is still fetched for the spot you seek to).
        thumbs.prefetch(
            playingUrl, duration,
            if (com.israk.dhakaflix.DhakaFlixApp.instance.lowEnd) !isPlaying && !buffering && !scrubbing
            else isPlaying && !buffering && seekJob?.isActive != true && !scrubbing,
        )
        if (ownSubUrl != null) subtitleText = SubtitleParser.at(cues, position, subDelay)
        // auto skip: only while actually playing (not while the user is scrubbing) and once per episode
        if (settings.autoSkipIntro.value && isPlaying && seekJob?.isActive != true && showSkipIntro &&
            position >= (introWindow?.first ?: 0) - 1500) { skipIntro(); toast = tr("⏭ Intro skipped", "⏭ ইন্ট্রো বাদ দিলাম") }
        if (sleepAt > 0 && SystemClock.elapsedRealtime() >= sleepAt) {
            sleepAt = 0
            e.pause(); isPlaying = false
            save()
            toast = sleepMessage
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastSave > 10_000 && duration > 0 && position > 0) {
            lastSave = now
            save(false)
        }
    }

    /** Set by the screen (localised). */
    var sleepMessage = "Sleep timer"

    fun save(forceCompleted: Boolean = false) {
        val e = engine ?: return
        val pos = e.position
        val dur = e.duration
        if (dur <= 0) return
        val done = forceCompleted || pos > dur * 0.92
        val item = current
        app.appScope.launch { repo.saveProgress(item, if (done) dur else pos, dur, done) }
    }

    // ------------------------------------------------------------ actions

    fun showControls() { controlsVisible = true; interaction++ }

    fun toggleControls() { if (pauseInfo) { pauseInfo = false; showControls() } else if (controlsVisible) controlsVisible = false else showControls() }

    fun togglePlay() {
        val e = engine ?: return
        if (e.isPlaying) { e.pause(); save(); flushSync() } else e.play()
        isPlaying = !isPlaying
        showControls()
    }

    /** Where the current run of seeking started (for the "+2:30" offset). */
    var seekFrom by mutableLongStateOf(-1L)
        private set

    // ---- remote LEFT/RIGHT: progressive seeking (10 s → 30 s → 1 min → 3 min the longer you keep going)
    private var runDir = 0
    private var runStart = 0L
    private var lastPress = 0L
    private var lastStep = 0L

    /**
     * One LEFT/RIGHT press (or key-repeat while held). Taps in quick succession and holding both speed up:
     * 10 s steps for the first 1.5 s, then 30 s, then 1 min after 3.5 s, 3 min after 6 s. Changing direction
     * or pausing over ~1 s starts again at 10 s. [reveal] = false keeps the control overlay closed (only the
     * small seek bar at the bottom shows).
     */
    fun seekKey(dir: Int, repeat: Int, reveal: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (dir != runDir || now - lastPress > 1100) { runDir = dir; runStart = now; lastStep = 0L }
        lastPress = now
        // a held key repeats ~20 times a second: take a step at most every 130 ms so it stays controllable
        if (repeat > 0 && now - lastStep < 130) return
        lastStep = now
        val held = now - runStart
        // speeds up sooner than before, and the top speed fits the film: about a 3% jump per step
        // (a 2-hour film crosses ~30 minutes a second), never less than 2 minutes, never more than 4
        val top = (duration * 3 / 100).coerceIn(120_000L, 240_000L)
        val step = when {
            held < 700 -> 10_000L
            held < 1_700 -> 30_000L
            held < 3_000 -> 60_000L
            held < 4_500 -> 120_000L
            else -> top
        }
        seekBy(dir * step, reveal)
    }

    fun seekBy(delta: Long, reveal: Boolean = true) {
        val e = engine ?: return
        val now = SystemClock.elapsedRealtime()
        val fresh = !(seekTarget >= 0 && now - seekAt < 1200)
        if (fresh) { seekOrigin = e.position; seekFrom = e.position }
        val base = if (!fresh) seekTarget else e.position
        val max = if (duration > 0) duration - 1000 else Long.MAX_VALUE
        val t = (base + delta).coerceIn(0, max)
        seekTarget = t; seekAt = now
        position = t
        previewAt = now
        thumbs.request(playingUrl, t)
        // coalesce rapid presses into one real seek (each seek restarts buffering)
        seekJob?.cancel()
        seekJob = scope.launch {
            delay(350)
            val target = seekTarget
            val e2 = engine ?: return@launch
            // ExoPlayer can't jump inside some MKVs (no usable index yet / at all): then it restarts the
            // film from the beginning. Play that film in LibVLC from the wanted spot instead.
            if (kind == EngineKind.EXO && !e2.seekable && target > 0) { exoCantSeek(target); return@launch }
            e2.seekTo(target)
            learnIntro(seekOrigin, target)
            if (kind == EngineKind.EXO && target > 60_000L) watchSeek(target)
        }
        if (!controlsVisible) {
            seekFlashDelta = if (now - seekFlashAt < 1500) seekFlashDelta + delta else delta
            seekFlashAt = now
        }
        // with the overlay open, keep it open while seeking; from the remote with it closed, only the small
        // bottom seek bar shows
        if (reveal || controlsVisible) showControls()
    }

    /**
     * After a long jump in ExoPlayer: if playback ended up back near the start, give the file's index a
     * moment and try once more; if it lands at the start again, switch this film to LibVLC at that spot.
     */
    private suspend fun watchSeek(target: Long) {
        fun backAtStart(): Boolean {
            val p = engine?.position ?: return false
            return p < minOf(45_000L, target / 3) && target - p > 30_000L
        }
        delay(2_500)
        if (kind != EngineKind.EXO || seekTarget != target || !backAtStart()) return
        // wait (up to 4 s) for buffering to settle — the index at the end of the file is read by now
        var waited = 0
        while (engine?.isBuffering == true && waited < 4_000) { delay(200); waited += 200 }
        if (kind != EngineKind.EXO || seekTarget != target) return
        engine?.seekTo(target)
        delay(2_500)
        if (kind != EngineKind.EXO || seekTarget != target || !backAtStart()) return
        exoCantSeek(target)
    }

    private fun exoCantSeek(target: Long) {
        save()
        kind = EngineKind.VLC
        error = null
        toast = tr("ExoPlayer couldn't jump in this file — playing it in LibVLC", "এই ফাইলে ExoPlayer লাফাইতে পারে না — LibVLC দিয়া চালাইতাছি")
        clearOwnSubs()
        start(target)
    }

    /** A 30 s – 3 min jump forward in the first 10 minutes of an episode is almost always "skip the intro". */
    private fun learnIntro(from: Long, to: Long) {
        if (!isEpisode || from < 0 || from > 12 * 60_000L) return
        val d = to - from
        if (d !in 20_000L..240_000L) return
        val first = introWindow == null
        introWindow = from to to
        introSkipped = true
        introStore.edit().putString(current.itemId, "$from,$to").apply()
        if (first) toast = tr("⏭ Intro saved for this series", "⏭ এই সিরিজের ইন্ট্রো মনে রাখলাম")
    }

    fun toggleAutoSkipIntro() {
        val v = !settings.autoSkipIntro.value
        settings.setAutoSkipIntro(v)
        toast = tr("⏭ Auto skip intro: " + if (v) "On" else "Off", "⏭ নিজে নিজে ইন্ট্রো বাদ: " + if (v) "চালু" else "বন্ধ")
    }

    // ---- phone gestures on the picture: swipe sideways = seek, left side up/down = brightness, right side = volume
    /** On-screen readout while a gesture runs: kind ("seek" / "bright" / "vol"), text, level 0..1 (or -1). */
    var gestureHud by mutableStateOf<Triple<String, String, Float>?>(null)
        private set
    private var gestureStart = 0L
    private var brightStart = 0.5f
    private var volStart = 0f

    fun gestureBegin(kind: String) {
        when (kind) {
            "seek" -> gestureStart = position
            "bright" -> {
                val cur = activity.window.attributes.screenBrightness
                brightStart = if (cur >= 0f) cur else runCatching {
                    android.provider.Settings.System.getInt(activity.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
                }.getOrDefault(.5f)
            }
            "vol" -> {
                val am = activity.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                volStart = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat() / am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            }
        }
    }

    /** [dx] / [dy]: finger movement as a fraction of the screen width / height (up = positive dy). */
    fun gestureMove(kind: String, dx: Float, dy: Float) {
        when (kind) {
            "seek" -> {
                if (duration <= 0) return
                // one screen width = 2 minutes
                val t = (gestureStart + (dx * 120_000).toLong()).coerceIn(0, duration - 1000)
                showControls()
                scrubTo(t.toFloat() / duration)
                val d = (t - gestureStart) / 1000
                gestureHud = Triple("seek", (if (d >= 0) "+" else "−") + fmtShort(kotlin.math.abs(d)) + "   " + fmtShort(t / 1000), -1f)
            }
            "bright" -> {
                val v = (brightStart + dy).coerceIn(0f, 1f)
                val lp = activity.window.attributes
                // all the way down = Auto (the phone's own brightness)
                lp.screenBrightness = if (v <= 0.02f) android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else v
                activity.window.attributes = lp
                gestureHud = Triple("bright", if (v <= 0.02f) tr("Auto", "অটো") else "${(v * 100).toInt()}%", v)
            }
            "vol" -> {
                val am = activity.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                val v = (volStart + dy).coerceIn(0f, 1f)
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(v * max), 0)
                gestureHud = Triple("vol", "${(v * 100).toInt()}%", v)
            }
        }
        interaction++
    }

    fun gestureEnd(kind: String) {
        if (kind == "seek") endScrub()
        scope.launch { delay(700); gestureHud = null }
    }

    private fun fmtShort(sec: Long): String {
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    // ---- phone: dragging along the seek bar (live preview, one real seek on release)
    var scrubbing by mutableStateOf(false)
        private set

    fun scrubTo(f: Float) {
        if (duration <= 0) return
        scrubbing = true
        val now = SystemClock.elapsedRealtime()
        val t = (duration * f.coerceIn(0f, 1f)).toLong().coerceAtMost(duration - 1000).coerceAtLeast(0)
        seekTarget = t; seekAt = now
        position = t
        previewAt = now
        thumbs.request(playingUrl, t)
        interaction++
    }

    fun endScrub() {
        if (!scrubbing) return
        scrubbing = false
        seekAt = SystemClock.elapsedRealtime()
        engine?.seekTo(seekTarget)
        showControls()
    }

    fun seekToFraction(f: Float) {
        if (duration <= 0) return
        engine?.seekTo((duration * f).toLong())
        showControls()
    }

    fun next(auto: Boolean = false) {
        if (!hasNext) { save(auto); activity.finish(); return }
        if (auto && !settings.autoNext.value) { activity.finish(); return }
        if (!auto) save()
        scope.launch { prepare(index + 1, PlayerActivity.MODE_RESUME) }
    }

    fun switchEngine() {
        val pos = engine?.position ?: 0L
        save()
        kind = if (kind == EngineKind.EXO) EngineKind.VLC else EngineKind.EXO
        error = null
        toast = if (kind == EngineKind.VLC) "LibVLC" else "ExoPlayer"
        clearOwnSubs()
        start(pos)
    }

    fun retry() {
        val pos = engine?.position ?: 0L
        error = null
        clearOwnSubs()
        pendingStart = pos
        startingAt = pos
        recreateEngine() // the new view's factory loads pendingStart
    }

    fun openInVlc() {
        engine?.pause()
        save()
        ExternalPlayer.openInVlc(activity, altPlaying?.let { current.copy(url = it.url, subs = emptyList()) } ?: current, engine?.position ?: 0L)
    }

    fun audioOptions(): List<TrackOption> = engine?.audioTracks() ?: emptyList()

    fun selectAudio(id: String) {
        val label = audioOptions().firstOrNull { it.id == id }?.label
        engine?.selectAudio(id); panel = null; showControls()
        TrackMemory.update(current.url, current.itemId) { it.copy(audioId = id, audioLabel = label) }
    }

    /** Embedded/engine tracks plus our own sync-able external files (ExoPlayer only). */
    fun subtitleOptions(): List<TrackOption> {
        val e = engine ?: return emptyList()
        val engineTracks = e.textTracks().map { if (ownSubUrl != null) it.copy(selected = false) else it }
        val own = if (e.kind == EngineKind.EXO) current.subs.filter { SubtitleParser.isOwnRendered(it) }.map {
            TrackOption("ext:$it", "⧉ " + android.net.Uri.decode(it.substringAfterLast('/')), it == ownSubUrl)
        } else emptyList()
        return engineTracks + own
    }

    fun selectSubtitle(id: String?) {
        val e = engine ?: return
        val label = id?.let { i -> subtitleOptions().firstOrNull { it.id == i }?.label }
        TrackMemory.update(current.url, current.itemId) { it.copy(sub = id ?: "off", subLabel = label) }
        when {
            id == null -> { clearOwnSubs(); e.selectText(null) }
            id.startsWith("ext:") -> selectOwnSub(id.removePrefix("ext:"))
            else -> { clearOwnSubs(); e.selectText(id) }
        }
        panel = null
        showControls()
    }

    private fun selectOwnSub(url: String) {
        scope.launch {
            val list = runCatching { SubtitleParser.load(app.http, url) }.getOrDefault(emptyList())
            if (list.isNotEmpty()) {
                cues = list
                ownSubUrl = url
                engine?.setEngineSubtitlesVisible(false)
            } else toast = tr("Subtitle could not be loaded", "সাবটাইটেল খুলা গেলো না")
        }
    }

    private fun clearOwnSubs() { ownSubUrl = null; cues = emptyList(); subtitleText = null }

    val subtitleDelayAvailable: Boolean get() = ownSubUrl != null || engine?.supportsSubtitleDelay == true

    fun shiftSubtitles(deltaMs: Long?) {
        subDelay = if (deltaMs == null) 0L else (subDelay + deltaMs).coerceIn(-60_000, 60_000)
        settings.setSubDelay(subDelay)
        if (ownSubUrl == null) engine?.takeIf { it.supportsSubtitleDelay }?.setSubtitleDelay(subDelay)
        interaction++
    }

    /** Set the delay outright (typed in the sync panel). */
    fun setSubtitleDelayMs(ms: Long) { shiftSubtitles(null); shiftSubtitles(ms) }
    fun setAudioDelayMs(ms: Long) {
        audioDelay = ms.coerceIn(-3_000, 3_000)
        engine?.setAudioDelay(audioDelay)
        settings.setAudioDelay(audioDelay)
        interaction++
    }

    var volumeBoost by mutableIntStateOf(settings.volumeBoost.value)
        private set
    fun setBoost(db: Int) {
        volumeBoost = db; settings.setVolumeBoost(db)
        engine?.setVolumeBoost(db)
        panel = Panel.OPTIONS
    }

    fun shiftAudio(deltaMs: Long?) {
        audioDelay = if (deltaMs == null) com.israk.dhakaflix.data.AppSettings.DEFAULT_AUDIO_DELAY else (audioDelay + deltaMs).coerceIn(-3_000, 3_000)
        engine?.setAudioDelay(audioDelay)
        settings.setAudioDelay(audioDelay)
        interaction++
    }

    fun setPlaybackSpeed(v: Float) { speed = v; engine?.setSpeed(v); panel = null; showControls() }

    fun setScale(mode: Int) {
        scaleMode = mode; engine?.setScale(mode); panel = null; showControls()
        TrackMemory.update(current.url, current.itemId) { it.copy(aspect = mode) }
    }

    // ------------------------------------------------------------ keys

    fun handleKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { if (!down) onBack(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SPACE -> { if (down && e.repeatCount == 0) togglePlay(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (down) { engine?.play(); showControls() }; return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (down) { engine?.pause(); showControls() }; return true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down) seekKey(1, e.repeatCount, reveal = false); return true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down) seekKey(-1, e.repeatCount, reveal = false); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { if (down && hasNext) next(); return true }
        }
        if (pauseInfo) {
            // OK resumes straight away; any other key just wakes the player up again
            if (down && e.repeatCount == 0) {
                pauseInfo = false
                when (e.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { if (!isPlaying) togglePlay() else showControls() }
                    else -> showControls()
                }
            }
            return true
        }
        if (serverAsk || resumeAsk != null || error != null || panel != null || exitAsk) { if (down) interaction++; return false }
        if (controlsVisible) { if (down) interaction++; return false }
        // Controls hidden: the remote drives playback directly
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && e.repeatCount == 0) { if (showSkipIntro) skipIntro() else if (showUpNext) next() else togglePlay() }
                return true
            }
            // seek straight away, without opening the control overlay
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) seekKey(-1, e.repeatCount, reveal = false); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) seekKey(1, e.repeatCount, reveal = false); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> {
                if (down) showControls(); return true
            }
        }
        return false
    }


    private fun onBack() {
        when {
            serverAsk -> activity.finish()
            pauseInfo -> { pauseInfo = false; showControls() }
            exitAsk -> exitAsk = false
            panel != null -> panel = when (panel) {
                Panel.SYNC, Panel.SUB_SIZE, Panel.SUB_COLOR -> Panel.SUBS
                Panel.AUDIO_SYNC, Panel.BOOST -> Panel.OPTIONS
                else -> null
            }
            resumeAsk != null -> activity.finish()
            error != null -> { save(); activity.finish() }
            // no "exit?" question: BACK twice within 2 s leaves (the first one says so and hides the controls)
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBack < 2_000) exit()
                else {
                    lastBack = now
                    controlsVisible = false
                    toast = tr("Press BACK again to exit", "বাইর হইতে আবার BACK চাপ")
                }
            }
        }
    }
    private var lastBack = 0L

    // ------------------------------------------------------------ engine callbacks

    override fun onEnded() {
        activity.runOnUiThread {
            if (endedHandled) return@runOnUiThread
            endedHandled = true
            save(true)
            if (sleepEndOfEpisode) { sleepEndOfEpisode = false; toast = sleepMessage; activity.finish(); return@runOnUiThread }
            next(auto = true)
        }
    }

    override fun onError(message: String) {
        activity.runOnUiThread {
            if (kind == EngineKind.EXO && settings.engine.value == "auto" && !triedFallback) {
                triedFallback = true
                val pos = maxOf(engine?.position ?: 0L, 0L)
                toast = tr("ExoPlayer → LibVLC", "ExoPlayer → LibVLC এ চালাইতাছি")
                kind = EngineKind.VLC
                clearOwnSubs()
                start(pos)
            } else if (altPlaying == null && altCopies.isNotEmpty()) {
                // the DhakaFlix file won't play: carry on from another server instead of stopping
                triedFallback = false
                selectServer(serverChoices().firstOrNull { it != null && answers(it) } ?: altCopies.first())
            } else {
                error = message
                controlsVisible = false
                com.israk.dhakaflix.data.DiagLog.add("Player", "${kind.name}: $message · ${com.israk.dhakaflix.data.LibraryRepository.fileName(current.url)}")
            }
        }
    }

    override fun onStateChanged() {}

    override fun onSubtitleText(text: String?) { if (ownSubUrl == null) subtitleText = text }

    fun onStop() { save(); flushSync(); engine?.pause() }

    /** Tell Simkl where we stopped, so another device can resume from here. */
    private fun flushSync() {
        val e = engine ?: return
        repo.simkl.onProgress(current, e.position, e.duration, force = true)
    }

    private var released = false

    fun exit() { save(); activity.finish() }

    fun release() {
        if (released) return
        released = true
        save()
        flushSync()
        repo.discovery.refreshBecause()
        engine?.pause()
        engine?.release()
        engine = null
        thumbs.release()
    }
}
