package com.israk.dhakaflix.player

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.israk.dhakaflix.ui.components.AppIcons
import com.israk.dhakaflix.ui.components.FocusFrame
import com.israk.dhakaflix.ui.components.PillButton
import com.israk.dhakaflix.ui.components.fmtTime
import com.israk.dhakaflix.ui.components.glass
import com.israk.dhakaflix.ui.theme.LocalAccent
import com.israk.dhakaflix.ui.theme.LocalIsTv
import com.israk.dhakaflix.ui.theme.LocalStrings
import com.israk.dhakaflix.ui.theme.TextDim
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun PlayerScreen(c: PlayerController) {
    LaunchedEffect(Unit) {
        while (true) {
            c.tick()
            delay(if (c.ownSubUrl != null) 100 else 300)
        }
    }
    val settings = com.israk.dhakaflix.DhakaFlixApp.instance.settings
    c.sleepMessage = LocalStrings.current.sleepDone
    val hideAfter by settings.controlsTimeout.collectAsState()
    val pauseAfter by settings.pauseOverlay.collectAsState()
    LaunchedEffect(c.controlsVisible, c.interaction, c.isPlaying, c.panel, hideAfter) {
        if (c.controlsVisible && c.isPlaying && c.panel == null) {
            delay(hideAfter.coerceIn(2, 30) * 1000L)
            c.controlsVisible = false
        }
    }
    // Nuvio-style: after a while in pause, swap the controls for a "You're watching" info screen
    LaunchedEffect(c.isPlaying, c.buffering, c.interaction, c.panel, c.resumeAsk, c.error, c.exitAsk, pauseAfter) {
        if (c.isPlaying) c.pauseInfo = false
        if (pauseAfter > 0 && !c.isPlaying && !c.buffering && c.panel == null && c.resumeAsk == null &&
            c.error == null && !c.exitAsk && c.duration > 0 && !c.pauseInfo
        ) {
            delay(pauseAfter * 1000L)
            c.controlsVisible = false
            c.pauseInfo = true
        }
    }
    LaunchedEffect(c.toast) { if (c.toast != null) { delay(2500); c.toast = null } }
    val tvUi = LocalIsTv.current

    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            detectTapGestures(
                onTap = { c.toggleControls() },
                onDoubleTap = { o -> if (o.x < size.width / 2) c.seekBy(-10_000) else c.seekBy(10_000) },
            )
        }.then(if (LocalIsTv.current) Modifier else Modifier.playerGestures(c))
    ) {
        if (c.engine != null) {
            key(c.viewGeneration) {
                AndroidView(factory = { ctx -> c.viewFor(ctx) }, modifier = Modifier.fillMaxSize())
            }
        }

        c.subtitleText?.let { SubtitleOverlay(it, raised = c.controlsVisible, scale = c.subScale, color = Color(c.subColorArgb)) }

        // opening a title: its picture, dimmed, with the logo gently "breathing" until the first frame
        val loading = !c.firstFrame && c.error == null && c.resumeAsk == null
        AnimatedVisibility(loading, enter = fadeIn(tween(1)), exit = fadeOut(tween(350))) { LoadingCover(c) }
        // later re-buffering: a small spinner, plus the loaded part of the seek bar (like YouTube)
        if (!loading && c.buffering && c.resumeAsk == null && c.error == null && !c.serverAsk) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(54.dp), color = LocalAccent.current, strokeWidth = 4.dp)
        }

        SeekFlash(c)
        c.gestureHud?.let { GestureHud(it) }

        Controls(c, visible = c.controlsVisible && !c.pauseInfo && c.resumeAsk == null && c.error == null && !c.exitAsk && c.panel == null && !c.serverAsk)

        // (a full-screen shade: kept short so the fade is over quickly)
        AnimatedVisibility(c.pauseInfo, enter = fadeIn(tween(if (tvUi) 220 else 600)), exit = fadeOut(tween(if (tvUi) 120 else 250))) {
            PauseInfo(c)
        }

        AnimatedVisibility(
            visible = c.showSkipIntro && c.panel == null && !c.pauseInfo && c.resumeAsk == null,
            enter = fadeIn() + slideInHorizontally { it / 3 }, exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd),
        ) {
            Row(
                Modifier.padding(end = 40.dp, bottom = if (c.controlsVisible) 190.dp else 56.dp)
                    .glass(RoundedCornerShape(50), tint = .16f)
                    .clickable { c.skipIntro() }
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.SkipNext, null, tint = Color.White, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(LocalStrings.current.skipIntro, color = Color.White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (!c.controlsVisible) {
                    Spacer(Modifier.width(10.dp))
                    Text("OK", color = TextDim, style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        AnimatedVisibility(
            visible = c.showUpNext && !c.controlsVisible && c.panel == null,
            enter = fadeIn() + slideInHorizontally { it / 3 }, exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd),
        ) { UpNextCard(c) }

        // phone: a tap anywhere outside the side panel closes it
        if (c.panel != null && !LocalIsTv.current) {
            Box(
                Modifier.fillMaxSize().clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                ) { c.panel = null },
            )
        }

        AnimatedVisibility(
            visible = c.panel != null,
            enter = if (tvUi) fadeIn(tween(OVERLAY_IN)) + slideInHorizontally(tween(OVERLAY_IN)) { it / 8 } else slideInHorizontally { it } + fadeIn(),
            exit = if (tvUi) fadeOut(tween(OVERLAY_OUT)) else slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomEnd),
        ) { SidePanel(c) }

        if (c.serverAsk) ServerPrompt(c)
        c.resumeAsk?.let { ResumePrompt(c, it) }
        if (c.exitAsk) ExitPrompt(c)
        c.error?.let { ErrorOverlay(c, it) }
        c.toast?.let {
            Text(
                it, Modifier.align(Alignment.TopCenter).padding(top = 28.dp)
                    .glass(RoundedCornerShape(50), tint = .12f)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                color = Color.White, style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** "You're watching" screen while paused: title, details and plot over a dark left-side shade. */
@Composable
private fun PauseInfo(c: PlayerController) {
    val s = LocalStrings.current
    val accent = LocalAccent.current
    val m = c.meta
    val ep = c.episodeInfo
    val bn = com.israk.dhakaflix.ui.components.isDhakaiya()
    val B = com.israk.dhakaflix.ui.components.Bangla
    var clock by remember { mutableStateOf("") }
    var date by remember { mutableStateOf("") }
    LaunchedEffect(bn) {
        while (true) {
            val now = java.util.Date()
            clock = B.clock(now, bn)
            date = B.date(now, bn)
            delay(15_000)
        }
    }
    Box(
        Modifier.fillMaxSize().background(
            Brush.horizontalGradient(0f to Color.Black.copy(alpha = .88f), 0.55f to Color.Black.copy(alpha = .55f), 1f to Color.Black.copy(alpha = .15f))
        )
    ) {
        // big clock with the day and date
        Column(Modifier.align(Alignment.TopEnd).padding(top = 28.dp, end = 44.dp), horizontalAlignment = Alignment.End) {
            Text(clock, color = Color.White, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Light)
            Text(date, color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.align(Alignment.CenterStart).padding(start = 56.dp, end = 56.dp).widthIn(max = 560.dp)) {
            Text(s.youAreWatching, color = TextDim, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            // the title's logo, like the Home hero (plain bold text when there is no logo)
            if (m != null) com.israk.dhakaflix.ui.components.TitleOrLogo(
                m, maxHeight = 110.dp,
                style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
            ) else Text(
                c.current.title, color = Color.White, style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                (if (bn) "সার্ভার: " else "Server: ") + (c.altPlaying?.let { "${it.server} · ${it.label}" } ?: c.originLabel),
                color = TextDim, style = MaterialTheme.typography.labelMedium, maxLines = 1,
            )
            val facts = listOfNotNull(
                m?.displayYear?.toString()?.let { if (bn) B.digits(it) else it },
                m?.rating?.takeIf { it > 0 }?.let { "★ " + com.israk.dhakaflix.ui.components.fmtRating(it).let { r -> if (bn) B.digits(r) else r } },
                (ep?.runtime ?: m?.runtime)?.takeIf { it > 0 }?.let { if (bn) B.runtime(it) else "${it / 60}h ${it % 60}m".removePrefix("0h ") },
                m?.genreList?.take(3)?.map { if (bn) B.genre(it) else it }?.joinToString(", ")?.takeIf { it.isNotBlank() },
            )
            if (facts.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(facts.joinToString("   ·   "), color = Color.White.copy(alpha = .85f), style = MaterialTheme.typography.bodyLarge)
            }
            // IMDb / Rotten Tomatoes etc. (same chips as the movie page; needs the MDBList key)
            if (m != null) com.israk.dhakaflix.ui.detail.ExternalRatings(m)
            c.current.subtitle?.let { sub ->
                Spacer(Modifier.height(14.dp))
                Text(
                    sub + (ep?.name?.let { "  ·  $it" } ?: ""), color = accent,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val plot = ep?.overview?.takeIf { it.isNotBlank() } ?: m?.let { com.israk.dhakaflix.ui.components.localOverview(it) }
            if (!plot.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(plot, color = Color.White.copy(alpha = .78f), style = MaterialTheme.typography.bodyLarge, maxLines = 5, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start = 56.dp, bottom = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Pause, null, tint = Color.White, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Text(s.paused, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(16.dp))
            Text((fmtTime(c.position) + " / " + fmtTime(c.duration)).let { if (bn) B.digits(it) else it }, color = TextDim, style = MaterialTheme.typography.titleMedium)

        }
        // after a while the overlay dims down (easier on the eyes and the panel); any key brings it back
        val dim = remember { androidx.compose.animation.core.Animatable(0f) }
        LaunchedEffect(Unit) {
            delay(45_000)
            dim.animateTo(0.65f, androidx.compose.animation.core.tween(4_000))
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim.value)))
    }
}

@Composable
private fun SubtitleOverlay(text: String, raised: Boolean, scale: Float, color: Color) {
    val bottom by animateDpAsState(if (raised) 170.dp else 42.dp, label = "subPos")
    Box(Modifier.fillMaxSize().padding(bottom = bottom, start = 60.dp, end = 60.dp), contentAlignment = Alignment.BottomCenter) {
        Text(
            text,
            style = TextStyle(
                color = color, fontSize = 26.sp * scale, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                shadow = Shadow(Color.Black, blurRadius = 8f),
            ),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
        )
    }
}

/** Shown while a title opens: its picture under a dark shade, the title logo slowly pulsing in the middle. */
@Composable
private fun LoadingCover(c: PlayerController) {
    val m = c.meta
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var logo by remember(m?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(m?.id) {
        if (m != null) logo = runCatching { com.israk.dhakaflix.DhakaFlixApp.instance.library.discovery.logoUrl(m) }.getOrNull()
    }
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "breathe")
    val k by pulse.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(tween(1400, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            androidx.compose.animation.core.RepeatMode.Reverse),
        label = "k",
    )
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val pic = com.israk.dhakaflix.data.tmdb.TmdbImages.url(m?.backdropPath, "w1280")
            ?: com.israk.dhakaflix.data.tmdb.TmdbImages.url(m?.posterPath, "w780") ?: m?.localPoster
        if (pic != null) coil.compose.AsyncImage(
            coil.request.ImageRequest.Builder(ctx).data(pic).build(), null,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize(),
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .68f)))
        val dhk = com.israk.dhakaflix.ui.components.isDhakaiya()
        val at = c.startingAt
        // under the logo: where it starts — "Resuming from 1:02:15…" or "Starting…"
        val line = if (at > 5_000) {
            val tm = fmtTime(at).let { if (dhk) com.israk.dhakaflix.ui.components.Bangla.digits(it) else it }
            if (dhk) "$tm থেইকা চালু হইতাছে…" else "Resuming from $tm…"
        } else if (dhk) "শুরু হইতাছে…" else "Starting…"
        Text(
            line, color = Color.White.copy(alpha = .8f), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.align(Alignment.Center).padding(top = 190.dp),
        )
        Box(
            Modifier.align(Alignment.Center).graphicsLayer {
                val s = .95f + .07f * k
                scaleX = s; scaleY = s; alpha = .6f + .4f * k
            },
            contentAlignment = Alignment.Center,
        ) {
            if (logo != null) coil.compose.AsyncImage(
                logo, m?.displayTitle, contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                modifier = Modifier.height(120.dp).widthIn(max = 460.dp),
            ) else Text(
                m?.displayTitle ?: c.current.title, color = Color.White, style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 48.dp),
            )
        }
    }
}

/** TV overlay fade times (short: the video keeps every frame while they run). */
private const val OVERLAY_IN = 140
private const val OVERLAY_OUT = 110

/**
 * Seeking from the remote with the overlay closed: only a slim bar at the bottom — the target time, the
 * total, and how far you've moved (+2:30) — gone a moment after you let go.
 */
@Composable
private fun SeekFlash(c: PlayerController) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(c.seekFlashAt) {
        now = SystemClock.elapsedRealtime()
        delay(1300)
        now = SystemClock.elapsedRealtime()
    }
    val visible = !c.controlsVisible && c.seekFlashAt > 0 && now - c.seekFlashAt < 1200
    AnimatedVisibility(visible, enter = fadeIn(tween(120)), exit = fadeOut(tween(300))) {
        Box(Modifier.fillMaxSize()) {
            val accent = LocalAccent.current
            val frac = if (c.duration > 0) (c.position.toFloat() / c.duration).coerceIn(0f, 1f) else 0f
            val off = if (c.seekFrom >= 0) c.position - c.seekFrom else 0L
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .65f))))
                    .padding(start = 48.dp, end = 48.dp, top = 28.dp, bottom = 26.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(fmtTime(c.position), color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        (if (off >= 0) "+" else "−") + fmtTime(kotlin.math.abs(off)),
                        color = accent, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.background(Color.White.copy(alpha = .10f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 2.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    if (c.duration > 0) Text(fmtTime(c.duration), color = Color.White.copy(alpha = .7f), style = MaterialTheme.typography.titleSmall)
                }
                Spacer(Modifier.height(10.dp))
                BoxWithConstraints(Modifier.fillMaxWidth().height(12.dp), contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = .22f))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(accent))
                    }
                    Box(Modifier.offset(x = maxWidth * frac - 6.dp).size(12.dp).clip(CircleShape).background(Color.White))
                }
            }
        }
    }
}

@Composable
private fun Controls(c: PlayerController, visible: Boolean) {
    val s = LocalStrings.current
    val isTv = LocalIsTv.current
    val playFr = remember { FocusRequester() }
    // the bar button a panel was opened from: focus goes back to it when the panel closes
    val barFrs = remember { HashMap<String, FocusRequester>() }
    var opener by remember { mutableStateOf<String?>(null) }
    // controls opened fresh (OK / a key while they were hidden): always start on play/pause;
    // the opener is only for coming back from a panel
    LaunchedEffect(c.controlsVisible) { if (!c.controlsVisible) opener = null }

    @Composable
    fun BarButton(key: String, icon: ImageVector, label: String, onClick: () -> Unit) {
        val fr = barFrs.getOrPut(key) { FocusRequester() }
        ControlButton(icon, label, fr) { opener = key; onClick() }
    }
    val item = c.current
    val fm = androidx.compose.ui.platform.LocalFocusManager.current

    Box(
        Modifier.fillMaxSize().onKeyEvent { e ->
            // pressing UP at the top row or DOWN at the bottom row closes the overlay
            if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
            val dir = when (e.key) {
                Key.DirectionUp -> androidx.compose.ui.focus.FocusDirection.Up
                Key.DirectionDown -> androidx.compose.ui.focus.FocusDirection.Down
                else -> return@onKeyEvent false
            }
            if (!fm.moveFocus(dir)) c.controlsVisible = false
            true
        }
    ) {
        // ---- top: title slides down from the top edge with its own short shade
        // TV: a short fade only. Sliding the shaded bars re-drew a big translucent area over the video on
        // every animation frame, which on the TV stick's GPU stole time from the video and made it stutter.
        AnimatedVisibility(
            visible = visible, modifier = Modifier.align(Alignment.TopCenter),
            enter = if (isTv) fadeIn(tween(OVERLAY_IN)) else slideInVertically { -it } + fadeIn(),
            exit = if (isTv) fadeOut(tween(OVERLAY_OUT)) else slideOutVertically { -it } + fadeOut(),
        ) {
        Box(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .7f), Color.Transparent)))
        ) {
        Row(Modifier.padding(start = 40.dp, end = 40.dp, top = 26.dp, bottom = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!isTv) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(28.dp).clickable { c.exit() })
                Spacer(Modifier.width(16.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                item.subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = TextDim, maxLines = 1) }
                // which server this is playing from (small, under the title)
                Text(
                    (if (com.israk.dhakaflix.ui.components.isDhakaiya()) "সার্ভার: " else "Server: ") +
                        (c.altPlaying?.let { "${it.server} · ${it.label}" } ?: c.originLabel),
                    style = MaterialTheme.typography.labelSmall, color = TextDim.copy(alpha = .85f), maxLines = 1,
                )
            }
            // top right: the time now, and when this will end
            val bn = com.israk.dhakaflix.ui.components.isDhakaiya()
            val B = com.israk.dhakaflix.ui.components.Bangla
            var now by remember { mutableStateOf(java.util.Date()) }
            LaunchedEffect(Unit) { while (true) { now = java.util.Date(); delay(5_000) } }
            Spacer(Modifier.width(20.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(B.clock(now, bn), style = MaterialTheme.typography.titleLarge, color = Color.White, fontWeight = FontWeight.SemiBold)
                if (c.duration > 0) {
                    val end = B.clock(java.util.Date(now.time + (c.duration - c.position).coerceAtLeast(0)), bn)
                    Text(if (bn) "শেষ হইবো $end" else "Ends at $end", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                }
            }
        }
        }
        }

        // ---- bottom: transport slides up from the bottom edge with its own shade
        AnimatedVisibility(
            visible = visible, modifier = Modifier.align(Alignment.BottomCenter),
            enter = if (isTv) fadeIn(tween(OVERLAY_IN)) else slideInVertically { it } + fadeIn(),
            exit = if (isTv) fadeOut(tween(OVERLAY_OUT)) else slideOutVertically { it } + fadeOut(),
        ) {
        // (re)focus play/pause whenever the bottom bar appears or a side panel closes
        LaunchedEffect(c.panel) {
            if (c.panel == null) {
                delay(60)
                val back = opener?.let { barFrs[it] }
                if (back == null || !runCatching { back.requestFocus() }.getOrDefault(false)) runCatching { playFr.requestFocus() }
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .8f))))
                .padding(start = 40.dp, end = 40.dp, top = 56.dp, bottom = 24.dp)
        ) {
            SeekPreview(c)
            SeekBar(c)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text(fmtTime(c.position), color = Color.White, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.weight(1f))
                Text("-" + fmtTime((c.duration - c.position).coerceAtLeast(0)), color = TextDim, style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(14.dp))
            // one balanced bar: what you watch with on the left (tracks, speed, picture), play in the middle,
            // where / how it plays on the right (server, player, sleep, more)
            Box(Modifier.fillMaxWidth()) {
                Row(Modifier.align(Alignment.CenterStart), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BarButton("subs", AppIcons.Subtitles, s.subtitles) { c.panel = PlayerController.Panel.SUBS }
                    BarButton("audio", AppIcons.Audio, s.audio) { c.panel = PlayerController.Panel.AUDIO }
                    BarButton("speed", AppIcons.Speed, s.speed + " · ${c.speed}x") { c.panel = PlayerController.Panel.SPEED }
                    BarButton("aspect", AppIcons.Aspect, s.aspect) { c.panel = PlayerController.Panel.ASPECT }
                }
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    ControlButton(AppIcons.Rewind, null) { c.seekBy(-10_000) }
                    PillButton(
                        "", icon = if (c.isPlaying) AppIcons.Pause else Icons.Filled.PlayArrow,
                        primary = true, focusRequester = playFr, onClick = { c.togglePlay() },
                    )
                    ControlButton(AppIcons.Forward, null) { c.seekBy(10_000) }
                }
                Row(Modifier.align(Alignment.CenterEnd), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (c.hasNext) {
                        PillButton(
                            c.nextItem?.subtitle?.let { "${s.nextEpisode} · $it" } ?: s.nextEpisode,
                            icon = AppIcons.SkipNext, compact = true, onClick = { c.next() },
                        )
                    }
                    if (c.altCopies.isNotEmpty() || c.altPlaying != null) {
                        BarButton("server", AppIcons.Server, serverLabel()) { c.panel = PlayerController.Panel.SERVER }
                    }
                    BarButton("engine", AppIcons.SwitchPlayer, if (c.kind == EngineKind.EXO) "ExoPlayer → LibVLC" else "LibVLC → ExoPlayer") { c.switchEngine() }
                    BarButton("sleep", AppIcons.Timer, s.sleepTimer) { c.panel = PlayerController.Panel.SLEEP }
                    BarButton("more", Icons.Filled.MoreVert, s.options) { c.panel = PlayerController.Panel.OPTIONS }
                }
            }
        }
        }
    }
}

/** Icon button that reveals its label while focused (keeps the bar clean on TV). */
@Composable
private fun ControlButton(icon: ImageVector, label: String?, fr: FocusRequester? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.onFocusChanged { focused = it.hasFocus }) {
        PillButton(if (focused && label != null) label else "", icon = icon, compact = true, focusRequester = fr, onClick = onClick)
    }
}

@Composable
private fun UpNextCard(c: PlayerController) {
    val s = LocalStrings.current
    val next = c.nextItem ?: return
    val left = ((c.duration - c.position) / 1000).coerceAtLeast(0)
    Column(
        Modifier.padding(end = 40.dp, bottom = 48.dp).widthIn(max = 340.dp)
            .glass(RoundedCornerShape(18.dp), tint = .12f).padding(16.dp)
    ) {
        Text(s.upNext.uppercase() + " · ${left}s", color = LocalAccent.current, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(next.subtitle ?: next.title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PillButton(s.playNow, icon = AppIcons.SkipNext, primary = true, compact = true, onClick = { c.next() })
            Spacer(Modifier.width(10.dp))
            Text(s.okForNext, color = TextDim, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SeekBar(c: PlayerController) {
    var focused by remember { mutableStateOf(false) }
    val accent = LocalAccent.current
    val frac = if (c.duration > 0) (c.position.toFloat() / c.duration).coerceIn(0f, 1f) else 0f
    val tv = LocalIsTv.current
    val h by animateDpAsState(if (c.scrubbing) 10.dp else if (focused) 8.dp else 5.dp, label = "seekH")
    val knob by animateDpAsState(if (c.scrubbing) 24.dp else if (focused) 18.dp else 14.dp, label = "seekKnob")
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(if (tv) 26.dp else 36.dp)
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (ev.key) {
                    Key.DirectionLeft -> { c.seekKey(-1, ev.nativeKeyEvent.repeatCount, reveal = true); true }
                    Key.DirectionRight -> { c.seekKey(1, ev.nativeKeyEvent.repeatCount, reveal = true); true }
                    Key.DirectionCenter, Key.Enter -> { c.togglePlay(); true }
                    else -> false
                }
            }
            .focusable()
            .pointerInput(c.duration) {
                detectTapGestures { o -> c.seekToFraction(o.x / size.width) }
            }
            // phone: drag along the bar to scrub, with the preview following the finger
            .pointerInput(c.duration) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> c.scrubTo(o.x / size.width) },
                    onDragEnd = { c.endScrub() },
                    onDragCancel = { c.endScrub() },
                ) { change, _ -> change.consume(); c.scrubTo(change.position.x / size.width) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val w = maxWidth
        val loaded = if (c.duration > 0) (c.buffered.toFloat() / c.duration).coerceIn(frac, 1f) else frac
        Box(Modifier.fillMaxWidth().height(h).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = .22f))) {
            // already loaded ahead of the playhead (lighter grey), then what's been played
            Box(Modifier.fillMaxHeight().fillMaxWidth(loaded).background(Color.White.copy(alpha = .45f)))
            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(if (focused) Color.White else accent))
        }
        if (focused || !tv) {
            Box(Modifier.offset(x = w * frac - knob / 2).size(knob).clip(CircleShape).background(if (c.scrubbing) accent else Color.White))
        }
    }
}

@Composable
private fun SidePanel(c: PlayerController) {
    val s = LocalStrings.current
    val panel = c.panel ?: return
    val title = when (panel) {
        PlayerController.Panel.AUDIO -> s.audio
        PlayerController.Panel.SUBS -> s.subtitles
        PlayerController.Panel.SYNC -> s.subtitleSync
        PlayerController.Panel.AUDIO_SYNC -> s.audioSync
        PlayerController.Panel.SPEED -> s.speed
        PlayerController.Panel.ASPECT -> s.aspect
        PlayerController.Panel.OPTIONS -> s.options
        PlayerController.Panel.SUB_SIZE -> s.subtitleSize
        PlayerController.Panel.SUB_COLOR -> s.subtitleColor
        PlayerController.Panel.SLEEP -> s.sleepTimer
        PlayerController.Panel.SERVER -> serverLabel()
        PlayerController.Panel.BOOST -> if (com.israk.dhakaflix.ui.components.isDhakaiya()) "আওয়াজ বাড়া" else "Volume boost"
    }
    val tvPanel = LocalIsTv.current
    val maxH = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * .78f).dp
    // only as tall as its options, sitting at the bottom right (above nothing, never stretched to the top)
    Column(
        Modifier.padding(16.dp).width(360.dp).heightIn(max = maxH)
            // taps on the panel's own background stay inside (only taps outside it close it)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .then(
                if (tvPanel) Modifier.glass(RoundedCornerShape(24.dp), tint = .10f).background(Color.Black.copy(alpha = .55f))
                // phone: clearer glass — a lighter tint, a bright top rim, the film shows through
                else Modifier.clip(RoundedCornerShape(26.dp))
                    .background(Brush.verticalGradient(listOf(Color(0x5A1C1F26), Color(0x701C1F26))))
                    .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = .45f), Color.White.copy(alpha = .08f))), RoundedCornerShape(26.dp))
            )
            .padding(24.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        when (panel) {
            PlayerController.Panel.AUDIO -> OptionList(
                remember(panel) { c.audioOptions().map { Opt(it.id, it.label, it.selected) } }
            ) { id -> if (id != null) c.selectAudio(id) }
            PlayerController.Panel.SUBS -> {
                val opts = remember(panel) {
                    val list = c.subtitleOptions()
                    listOf(Opt(null, s.off, list.none { it.selected })) + list.map { Opt(it.id, it.label, it.selected) }
                }
                // under the tracks: this subtitle's timing, size and colour
                val extras = listOf(
                    Opt("__sync", s.subtitleSync + "  (" + String.format(Locale.US, "%+.1fs", c.subDelay / 1000.0) + ")", false, chevron = true),
                    Opt("__size", s.subtitleSize + "  (" + listOf(s.sizeSmall, s.sizeMedium, s.sizeLarge, "XL")[c.subSize.coerceIn(0, 3)] + ")", false, chevron = true),
                    Opt("__color", s.subtitleColor + "  (" + com.israk.dhakaflix.data.AppSettings.SUB_COLORS[c.subColor.coerceIn(0, 3)].second + ")", false, chevron = true),
                )
                OptionList(opts + extras) { id ->
                    when (id) {
                        "__sync" -> c.panel = PlayerController.Panel.SYNC
                        "__size" -> c.panel = PlayerController.Panel.SUB_SIZE
                        "__color" -> c.panel = PlayerController.Panel.SUB_COLOR
                        else -> c.selectSubtitle(id)
                    }
                }
            }
            PlayerController.Panel.SPEED -> {
                val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
                OptionList(speeds.map { Opt(it.toString(), "${it}x", it == c.speed) }) { id ->
                    id?.toFloatOrNull()?.let { c.setPlaybackSpeed(it) }
                }
            }
            PlayerController.Panel.ASPECT -> OptionList(
                listOf(s.fit, s.zoom, s.stretch).mapIndexed { i, l -> Opt(i.toString(), l, i == c.scaleMode) }
            ) { id -> id?.toIntOrNull()?.let { c.setScale(it) } }
            PlayerController.Panel.SYNC -> SyncPanel(c.subDelay, 100, { c.shiftSubtitles(it) }, { c.setSubtitleDelayMs(it) }, if (c.subtitleDelayAvailable) null else s.syncOnlyExternal)
            PlayerController.Panel.AUDIO_SYNC -> SyncPanel(c.audioDelay, 50, { c.shiftAudio(it) }, { c.setAudioDelayMs(it) }, null)
            PlayerController.Panel.BOOST -> OptionList(
                listOf(0, 3, 6, 9).map { Opt("$it", if (it == 0) s.off else "+$it dB", it == c.volumeBoost) }
            ) { id -> id?.toIntOrNull()?.let { c.setBoost(it) } }
            PlayerController.Panel.SLEEP -> OptionList(
                listOf(
                    Opt("0", s.off, c.sleepAt == 0L && !c.sleepEndOfEpisode),
                ) + listOf(15, 30, 45, 60, 90).map { Opt("$it", s.minutesShort.format(it), false) } +
                    listOf(Opt("eoe", s.endOfEpisode, c.sleepEndOfEpisode))
            ) { id -> c.setSleep(if (id == "eoe") null else id?.toIntOrNull() ?: 0) }
            PlayerController.Panel.SERVER -> {
                val dhk = com.israk.dhakaflix.ui.components.isDhakaiya()
                val choices = c.serverChoices()
                val opts = choices.mapIndexed { i, a ->
                    Opt("$i", a?.let { "${it.server}  ·  ${it.label}" } ?: c.originLabel, a?.url == c.altPlaying?.url)
                }
                if (c.altSearching) Text(if (dhk) "অন্য সার্ভারে খুঁজতাছি…" else "Looking on other servers…", color = TextDim, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp))
                OptionList(opts) { id -> id?.toIntOrNull()?.let { c.selectServer(choices.getOrNull(it)) } }
            }
            PlayerController.Panel.SUB_SIZE -> OptionList(
                listOf(s.sizeSmall, s.sizeMedium, s.sizeLarge, "XL").mapIndexed { i, l -> Opt(i.toString(), l, i == c.subSize) }
            ) { id -> id?.toIntOrNull()?.let { c.setSubtitleSize(it) } }
            PlayerController.Panel.SUB_COLOR -> OptionList(
                com.israk.dhakaflix.data.AppSettings.SUB_COLORS.mapIndexed { i, (_, name) -> Opt(i.toString(), "●  $name", i == c.subColor) }
            ) { id -> id?.toIntOrNull()?.let { c.setSubtitleColor(it) } }
            PlayerController.Panel.OPTIONS -> {
                val autoSkip by com.israk.dhakaflix.DhakaFlixApp.instance.settings.autoSkipIntro.collectAsState()
                OptionList(
                listOf(
                    Opt("async", s.audioSync + "  (" + String.format(Locale.US, "%+.2fs", c.audioDelay / 1000.0) + ")", false, chevron = true),
                    Opt("boost", (if (com.israk.dhakaflix.ui.components.isDhakaiya()) "আওয়াজ বাড়া" else "Volume boost") + "  (" + (if (c.volumeBoost == 0) s.off else "+${c.volumeBoost} dB") + ")", false, chevron = true),
                    Opt("night", s.nightMode + "  ·  " + s.nightModeHint, c.nightMode),
                    Opt("autoskip", s.autoSkipIntro, autoSkip),
                    Opt("vlc", s.openInVlc, false),
                ), focusFirst = true,
            ) { id ->
                when (id) {
                    "boost" -> c.panel = PlayerController.Panel.BOOST
                    "sync" -> c.panel = PlayerController.Panel.SYNC
                    "async" -> c.panel = PlayerController.Panel.AUDIO_SYNC
                    "subsize" -> c.panel = PlayerController.Panel.SUB_SIZE
                    "subcolor" -> c.panel = PlayerController.Panel.SUB_COLOR
                    "speed" -> c.panel = PlayerController.Panel.SPEED
                    "aspect" -> c.panel = PlayerController.Panel.ASPECT
                    "server" -> c.panel = PlayerController.Panel.SERVER
                    "engine" -> { c.panel = null; c.switchEngine() }
                    "vlc" -> { c.panel = null; c.openInVlc() }
                    "night" -> c.toggleNightMode()
                    "autoskip" -> c.toggleAutoSkipIntro()
                    "sleep" -> c.panel = PlayerController.Panel.SLEEP
                }
            }
            }
        }
    }
}

private data class Opt(val id: String?, val label: String, val selected: Boolean, val chevron: Boolean = false)

@Composable
private fun OptionList(options: List<Opt>, focusFirst: Boolean = false, onPick: (String?) -> Unit) {
    val first = remember { FocusRequester() }
    // a choice list starts on the current choice; a menu (Options) always starts at its top
    val focusIdx = if (focusFirst) 0 else options.indexOfFirst { it.selected }.takeIf { it >= 0 } ?: 0
    LaunchedEffect(options.size) { delay(80); runCatching { first.requestFocus() } }
    if (options.isEmpty()) {
        Text("—", color = TextDim)
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(options) { i, o ->
            FocusFrame(
                onClick = { onPick(o.id) }, focusedScale = 1.03f, shape = RoundedCornerShape(14.dp),
                focusRequester = if (i == focusIdx) first else null, modifier = Modifier.fillMaxWidth(),
            ) { focused ->
                Row(
                    Modifier.fillMaxWidth().background(if (focused) Color.White else Color.White.copy(alpha = .07f)).padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(o.label, Modifier.weight(1f), color = if (focused) Color.Black else Color.White, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (o.selected) Icon(Icons.Filled.Check, null, tint = if (focused) Color.Black else LocalAccent.current)
                    if (o.chevron) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = if (focused) Color.Black else TextDim)
                }
            }
        }
    }
}

@Composable
private fun SyncPanel(valueMs: Long, stepMs: Long, shift: (Long?) -> Unit, set: (Long) -> Unit, note: String?) {
    val dhk = com.israk.dhakaflix.ui.components.isDhakaiya()
    var typing by remember { mutableStateOf(false) }
    if (typing) {
        SyncKeypad(valueMs) { ms -> if (ms != null) set(ms); typing = false }
        return
    }
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    Text(if (dhk) "+ = পরে   ·   − = আগে" else "+ = later   ·   − = earlier", color = TextDim, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(12.dp))
    // [ + ] [ value ] [ − ]: the value in the middle, OK on it puts it back to 0
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PadKey("+", Modifier.weight(1f)) { shift(stepMs) }
        PadKey(String.format(Locale.US, "%+.2f s", valueMs / 1000.0), Modifier.weight(1.7f), fr) { shift(null) }
        PadKey("−", Modifier.weight(1f)) { shift(-stepMs) }
    }
    Spacer(Modifier.height(6.dp))
    Text(if (dhk) "মাঝেরটায় OK = আবার ০" else "OK on the middle = back to 0", color = TextDim, style = MaterialTheme.typography.labelSmall)
    Spacer(Modifier.height(12.dp))
    PadKey(if (dhk) "নিজে লিখো…" else "Type a value…", Modifier.fillMaxWidth()) { typing = true }
    if (note != null) {
        Spacer(Modifier.height(12.dp))
        Text(note, color = TextDim, style = MaterialTheme.typography.bodySmall)
    }
}

/** Numbers only, with ± and a dot: seconds, e.g. −1.5. ⌫ on an empty value goes back without changing it. */
@Composable
private fun SyncKeypad(startMs: Long, onDone: (Long?) -> Unit) {
    val dhk = com.israk.dhakaflix.ui.components.isDhakaiya()
    var text by remember { mutableStateOf("") }
    var neg by remember { mutableStateOf(startMs < 0) }
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    Text(
        (if (neg) "−" else "+") + text.ifEmpty { "0" } + " s",
        style = MaterialTheme.typography.headlineMedium, color = Color.White, fontWeight = FontWeight.Bold,
    )
    Text(if (dhk) "সেকেন্ডে, যেমন 1.5" else "In seconds, e.g. 1.5", color = TextDim, style = MaterialTheme.typography.labelSmall)
    Spacer(Modifier.height(10.dp))
    val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("±", "0", "."), listOf("⌫", "OK"))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.forEach { k ->
                    PadKey(k, Modifier.weight(1f), if (k == "OK") fr else null, keyH = 40) {
                        when (k) {
                            "±" -> neg = !neg
                            "." -> if ('.' !in text && text.length < 5) text = text.ifEmpty { "0" } + "."
                            "⌫" -> if (text.isEmpty()) onDone(null) else text = text.dropLast(1)
                            "OK" -> onDone(text.toDoubleOrNull()?.let { Math.round((if (neg) -it else it) * 1000) } ?: 0L)
                            else -> if (text.length < 5) text += k
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PadKey(label: String, modifier: Modifier, fr: FocusRequester? = null, keyH: Int = 48, onClick: () -> Unit) {
    FocusFrame(onClick = onClick, focusedScale = 1.05f, shape = RoundedCornerShape(14.dp), focusRequester = fr, modifier = modifier) { focused ->
        Box(
            Modifier.fillMaxWidth().height(keyH.dp).background(if (focused) Color.White else Color.White.copy(alpha = .08f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = if (focused) Color.Black else Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun ExitPrompt(c: PlayerController) {
    val s = LocalStrings.current
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 520.dp).glass(RoundedCornerShape(26.dp), tint = .12f).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(s.stopTitle, style = MaterialTheme.typography.titleLarge, color = Color.White, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(listOfNotNull(c.current.title, c.current.subtitle).joinToString(" · ") + "  ·  " + fmtTime(c.position),
                color = TextDim, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PillButton(s.keepWatching, icon = Icons.Filled.PlayArrow, primary = true, focusRequester = fr, onClick = { c.exitAsk = false })
                PillButton(s.stopWatching, icon = Icons.AutoMirrored.Filled.ArrowBack, onClick = { c.exit() })
            }
        }
    }
}

@Composable
private fun ResumePrompt(c: PlayerController, pos: Long) {
    val s = LocalStrings.current
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 540.dp).glass(RoundedCornerShape(26.dp), tint = .12f).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(c.current.title, style = MaterialTheme.typography.titleLarge, color = Color.White, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            c.current.subtitle?.let { Text(it, color = TextDim, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PillButton(s.resumeFrom.format(fmtTime(pos)), icon = Icons.Filled.PlayArrow, primary = true, focusRequester = fr, onClick = { c.answerResume(true) })
                PillButton(s.startOver, icon = AppIcons.Rewind, onClick = { c.answerResume(false) })
            }
        }
    }
}

/** Before playback: pick which server to play from (shown only when the title is on more than one). */
@Composable
private fun ServerPrompt(c: PlayerController) {
    val dhk = com.israk.dhakaflix.ui.components.isDhakaiya()
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .7f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 560.dp).heightIn(max = 520.dp).glass(RoundedCornerShape(26.dp), tint = .12f).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(c.current.title, style = MaterialTheme.typography.titleLarge, color = Color.White, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            c.current.subtitle?.let { Text(it, color = TextDim, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(6.dp))
            Text(if (dhk) "কোন সার্ভার থেইকা চালামু?" else "Play from which server?", color = TextDim, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(18.dp))
            val choices = remember(c.altCopies, c.meta, c.serverSpeed) { c.serverChoices() }
            // the best server is first and has the focus; ones that didn't answer are marked
            OptionList(choices.mapIndexed { i, a ->
                val name = a?.let { "${it.server}  ·  ${it.label}" } ?: c.originLabel
                val tag = when {
                    !c.answers(a) -> if (dhk) "  ·  সাড়া দিতাছে না" else "  ·  not responding"
                    i == 0 && c.serverSpeed.isNotEmpty() -> if (dhk) "  ·  ★ সেরা" else "  ·  ★ Best"
                    else -> ""
                }
                Opt("$i", name + tag, false)
            }) { id ->
                id?.toIntOrNull()?.let { c.pickServer(choices.getOrNull(it)) }
            }
        }
    }
}

@Composable
private fun ErrorOverlay(c: PlayerController, message: String) {
    val s = LocalStrings.current
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { fr.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .75f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 640.dp).glass(RoundedCornerShape(26.dp), tint = .12f).padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(s.playbackError, style = MaterialTheme.typography.titleLarge, color = Color.White, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(message, color = TextDim, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, maxLines = 4)
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(s.retry, icon = Icons.Filled.Refresh, primary = true, focusRequester = fr, onClick = { c.retry() })
                PillButton(s.switchEngine, icon = AppIcons.Engine, onClick = { c.switchEngine() })
                PillButton(s.openInVlc, icon = AppIcons.OpenExternal, onClick = { c.openInVlc() })
            }
        }
    }
}

/** Small frame of the seek target (if the device could grab one). */
@Composable
private fun ThumbImage(c: PlayerController) {
    // nearest frame known so far (the exact one replaces it as soon as it's read)
    val img = c.thumbs.image ?: return
    androidx.compose.foundation.Image(
        img, null,
        Modifier.size(width = 224.dp, height = 126.dp).clip(RoundedCornerShape(12.dp))
            .border(2.dp, Color.White.copy(alpha = .8f), RoundedCornerShape(12.dp)),
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
    )
}

/** Thumbnail + time that floats above the seek bar while you're seeking. */
@Composable
private fun SeekPreview(c: PlayerController) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(c.previewAt) {
        now = SystemClock.elapsedRealtime(); delay(1600); now = SystemClock.elapsedRealtime()
    }
    val visible = c.scrubbing || (c.previewAt > 0 && now - c.previewAt < 1500)
    if (!visible) return
    // zero-height anchor: the preview floats above the seek bar without pushing the controls around
    Box(Modifier.fillMaxWidth().height(0.dp)) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().requiredHeight(176.dp).offset(y = (-96).dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        val frac = if (c.duration > 0) (c.position.toFloat() / c.duration).coerceIn(0f, 1f) else 0f
        val w = 224.dp
        val x = (maxWidth * frac - w / 2).coerceIn(0.dp, maxWidth - w)
        Column(Modifier.offset(x = x).width(w), horizontalAlignment = Alignment.CenterHorizontally) {
            ThumbImage(c)
            Spacer(Modifier.height(6.dp))
            Text(
                fmtTime(c.position),
                Modifier.glass(RoundedCornerShape(50), tint = .14f).padding(horizontal = 12.dp, vertical = 4.dp),
                color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
            )
        }
    }
    }
}

@Composable
private fun serverLabel(): String = if (com.israk.dhakaflix.ui.components.isDhakaiya()) "সার্ভার" else "Server"

/**
 * Phone: swipe sideways anywhere to seek; up/down on the left half for brightness (bottom = Auto),
 * on the right half for volume. The direction is decided by the first movement past the touch slop.
 */
private fun Modifier.playerGestures(c: PlayerController): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // leave the very edges to the system's back gesture / status bar
        if (down.position.y < 48.dp.toPx() || down.position.x < 24.dp.toPx() || down.position.x > size.width - 24.dp.toPx()) return@awaitEachGesture
        if (c.panel != null || c.serverAsk || c.resumeAsk != null) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop
        var kind: String? = null
        var total = androidx.compose.ui.geometry.Offset.Zero
        while (true) {
            val ev = awaitPointerEvent()
            val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
            if (!ch.pressed) break
            if (ch.isConsumed) { if (kind == null) return@awaitEachGesture } // a child (the seek bar) took it
            total += ch.position - ch.previousPosition
            if (kind == null) {
                if (kotlin.math.abs(total.x) < slop && kotlin.math.abs(total.y) < slop) continue
                kind = if (kotlin.math.abs(total.x) > kotlin.math.abs(total.y)) "seek"
                else if (down.position.x < size.width / 2) "bright" else "vol"
                c.gestureBegin(kind)
            }
            ch.consume()
            c.gestureMove(kind, total.x / size.width, -total.y / (size.height * 0.8f))
        }
        kind?.let { c.gestureEnd(it) }
    }
}

/** Centre readout while a phone gesture runs (seek time, brightness, volume). */
@Composable
private fun GestureHud(h: Triple<String, String, Float>) {
    val (kind, text, level) = h
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.glass(RoundedCornerShape(20.dp), tint = .14f).background(Color.Black.copy(alpha = .45f))
                .padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                when (kind) { "bright" -> "☀"; "vol" -> "🔊"; else -> "⇆" },
                color = Color.White, style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
            Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (level >= 0f) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.width(120.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = .25f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(level).background(LocalAccent.current))
                }
            }
        }
    }
}
