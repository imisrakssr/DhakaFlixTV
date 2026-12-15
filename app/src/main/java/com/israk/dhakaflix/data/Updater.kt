package com.israk.dhakaflix.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.israk.dhakaflix.BuildConfig
import com.israk.dhakaflix.DhakaFlixApp
import com.israk.dhakaflix.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * In-app updates from the GitHub releases: check → show the notes → download → install, all inside the app.
 * TV always takes the armv7 APK (Mi TV Stick), phones the arm64 one (armv7 on old 32-bit phones).
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/imisrakssr/DhakaFlixTV/releases/latest"

    data class Release(val version: String, val code: Int, val notes: String, val apkUrl: String, val size: Long)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data class Installing(val release: Release) : State
        /** Android won't let the app install updates yet ("Unknown sources" is off for it — common on TV). */
        data class NeedsPermission(val release: Release) : State
        data class Failed(val message: String, val release: Release? = null) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    /** A newer release than the installed one: drives the dot on the Settings tab / About me. */
    private val _available = MutableStateFlow<Release?>(null)
    val available: StateFlow<Release?> = _available
    @Volatile private var lastCheck = 0L

    /** Automatic check: on app open and every few hours while it's open; silent when it fails. */
    fun checkIfStale(maxAgeMs: Long = 6 * 3600_000L) {
        if (System.currentTimeMillis() - lastCheck > maxAgeMs) check(quiet = true)
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val app get() = DhakaFlixApp.instance

    private fun abiSuffix(ctx: Context): String {
        if (MainActivity.isTvDevice(ctx)) return "-armv7.apk"
        return if (Build.SUPPORTED_64_BIT_ABIS.any { it.startsWith("arm64") }) "-arm64.apk" else "-armv7.apk"
    }

    fun check(quiet: Boolean = false) {
        val before = _state.value
        if (before is State.Checking || before is State.Downloading || before is State.Installing) return
        lastCheck = System.currentTimeMillis()
        if (!quiet) _state.value = State.Checking
        app.appScope.launch(Dispatchers.IO) {
            val result = runCatching { fetchNewest() }.getOrElse { State.Failed(it.message ?: it.toString()) }
            when (result) {
                is State.Available -> _available.value = result.release
                State.UpToDate -> _available.value = null
                else -> Unit
            }
            // a silent check only changes what's shown when it found something
            if (!quiet || result is State.Available) _state.value = result
        }
    }

    /**
     * The newest release for this device (TV armv7 / phone arm64), always the newest full APK — never an
     * in-between version, however many versions behind the installed one is. Releases are compared by version
     * number, not by GitHub's list order.
     */
    private fun fetchNewest(): State =
        try { fetchNewestApi() } catch (e: java.io.IOException) {
            // GitHub's API allows only 60 questions an hour per internet address, and Bangladeshi ISPs share one
            // address among many homes (403 / 429). The plain releases feed and download links have no such limit.
            if (e.message?.let { "403" in it || "429" in it } == true) fetchNewestFeed() else throw e
        }

    private const val REPO = "https://github.com/imisrakssr/DhakaFlixTV"

    /** The releases feed (github.com, not the API): tags + notes, then a HEAD on this device's APK link. */
    private fun fetchNewestFeed(): State {
        val ua = "DhakaFlixTV/${BuildConfig.VERSION_NAME}"
        val feed = app.http.newCall(Request.Builder().url("$REPO/releases.atom").header("User-Agent", ua).build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("GitHub HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
        val entries = feed.split("<entry>").drop(1).mapNotNull { e ->
            val v = Regex("/releases/tag/v([0-9.]+)").find(e)?.groupValues?.get(1) ?: return@mapNotNull null
            val html = Regex("<content[^>]*>([\\s\\S]*?)</content>").find(e)?.groupValues?.get(1).orEmpty()
            v to htmlToText(html)
        }.distinctBy { it.first }.sortedWith { a, b -> compareVersions(b.first, a.first) }
        if (entries.isEmpty()) throw java.io.IOException("No release found")
        val newer = entries.filter { compareVersions(it.first, BuildConfig.VERSION_NAME) > 0 }
        if (newer.isEmpty()) return State.UpToDate
        val suffix = abiSuffix(app)
        val head = app.http.newBuilder().followRedirects(false).followSslRedirects(false).build()
        fun apkOf(v: String): String? {
            val url = "$REPO/releases/download/v$v/DhakaFlixTV-v$v$suffix"
            val ok = runCatching {
                head.newCall(Request.Builder().url(url).head().header("User-Agent", ua).build()).execute().use { it.code in 200..399 }
            }.getOrDefault(false)
            return url.takeIf { ok }
        }
        // newest first: the first one that has this device's APK (other-device-only releases are skipped)
        var pick: Pair<String, String>? = null
        for ((v, _) in newer) { val u = apkOf(v); if (u != null) { pick = v to u; break } }
        val (version, url) = pick ?: return State.UpToDate
        val notes = newer.filter { compareVersions(it.first, version) <= 0 }.joinToString("\n") { cleanNotes(it.second) }
        return State.Available(Release(version = version, code = 0, notes = notes, apkUrl = url, size = 0L))
    }

    /** The feed's escaped HTML notes → plain lines, list items as "• ". */
    private fun htmlToText(escaped: String): String {
        val h = escaped.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        return h.replace(Regex("<li[^>]*>"), "\n• ").replace(Regex("<(br|/p|/h\\d|/li|/ul)[^>]*>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .lines().map { it.trimEnd() }.filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun fetchNewestApi(): State {
            // a build can be for phones only or TV only, so take the newest release that has this device's APK
            val req = Request.Builder().url(LATEST.substringBeforeLast("/latest") + "?per_page=15")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DhakaFlixTV/${BuildConfig.VERSION_NAME}")
                .build()
            val body = app.http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw java.io.IOException("GitHub HTTP ${r.code}")
                r.body?.string().orEmpty()
            }
            val suffix = abiSuffix(app)
            fun assetOf(o: JsonObject) = (o["assets"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(suffix) == true }
            val releases = (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .filter { it["draft"]?.jsonPrimitive?.contentOrNull != "true" && it["prerelease"]?.jsonPrimitive?.contentOrNull != "true" }
            val o = releases.filter { assetOf(it) != null }
                .maxWithOrNull { a, b -> compareVersions(a["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty().removePrefix("v"), b["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty().removePrefix("v")) }
                ?: throw java.io.IOException("No release found")
            val tag = o["tag_name"]?.jsonPrimitive?.contentOrNull ?: throw java.io.IOException("No release found")
            val code = 0
            if (compareVersions(tag.removePrefix("v"), BuildConfig.VERSION_NAME) <= 0) return State.UpToDate
            val asset = assetOf(o)!!
            // notes: everything for this device since the installed version (skipped other-device releases too)
            val notes = releases.filter { r ->
                compareVersions(r["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty().removePrefix("v"), BuildConfig.VERSION_NAME) > 0
            }.filter { assetOf(it) != null }
                .joinToString("\n") { cleanNotes(it["body"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
            return State.Available(
                Release(
                    version = tag.removePrefix("v"), code = code,
                    notes = notes,
                    apkUrl = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: throw java.io.IOException("No download link"),
                    size = asset["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            )
    }

    /** Notes of the installed version's release (the "Release notes" button); null until loaded. */
    private val _installedNotes = MutableStateFlow<String?>(null)
    val installedNotes: StateFlow<String?> = _installedNotes
    private val _notesLoading = MutableStateFlow(false)
    val notesLoading: StateFlow<Boolean> = _notesLoading

    fun loadInstalledNotes() {
        if (_installedNotes.value != null || _notesLoading.value) return
        _notesLoading.value = true
        app.appScope.launch(Dispatchers.IO) {
            _installedNotes.value = runCatching {
                val url = LATEST.substringBeforeLast("/latest") + "/tags/v" + BuildConfig.VERSION_NAME
                val req = Request.Builder().url(url).header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "DhakaFlixTV/${BuildConfig.VERSION_NAME}").build()
                val body = app.http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("GitHub HTTP ${r.code}")
                    r.body?.string().orEmpty()
                }
                val o = json.parseToJsonElement(body) as JsonObject
                cleanNotes(o["body"]?.jsonPrimitive?.contentOrNull.orEmpty()).ifBlank { "—" }
            }.recoverCatching { e ->
                // API limit reached: the same notes from the releases feed
                if (e.message?.let { "403" in it || "429" in it } != true) throw e
                val feed = app.http.newCall(Request.Builder().url("$REPO/releases.atom")
                    .header("User-Agent", "DhakaFlixTV/${BuildConfig.VERSION_NAME}").build()).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("GitHub HTTP ${r.code}")
                    r.body?.string().orEmpty()
                }
                val e2 = feed.split("<entry>").drop(1).firstOrNull { "/releases/tag/v${BuildConfig.VERSION_NAME}\"" in it }
                    ?: throw java.io.IOException("No notes")
                cleanNotes(htmlToText(Regex("<content[^>]*>([\\s\\S]*?)</content>").find(e2)?.groupValues?.get(1).orEmpty())).ifBlank { "—" }
            }.getOrElse { "⚠ " + (it.message ?: it.toString()) }
            _notesLoading.value = false
        }
    }

    /** "2.0.3" vs "1.0.41" → positive when [a] is newer. */
    private fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return 0
    }

    /** The release body minus the "which APK" lines (the app picks the right one by itself). */
    private fun cleanNotes(body: String): String = body.lines()
        .filterNot { it.contains("APK", ignoreCase = false) && it.contains("→") }
        .joinToString("\n").replace("**", "").trim()

    /** Whether Android lets this app install APKs (Settings → Unknown sources / Install unknown apps). */
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls()

    /**
     * Opens the screen where "Unknown sources" is turned on for this app. Android TV (Mi TV Stick) has no
     * per-app "Install unknown apps" page — asking for it is what gave "you don't have an app that can do this" —
     * so fall back to the security page, then to Settings itself.
     */
    fun openInstallPermission(ctx: Context): Boolean {
        val pm = ctx.packageManager
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                add(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${ctx.packageName}")))
            add(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
            add(Intent(android.provider.Settings.ACTION_SETTINGS))
        }
        for (i in candidates) {
            if (i.resolveActivity(pm) == null) continue
            if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return true
        }
        return false
    }

    fun downloadAndInstall(given: Release) {
        if (_state.value is State.Downloading) return
        if (!canInstall()) { _state.value = State.NeedsPermission(given); return }
        _state.value = State.Downloading(given, 0f)
        app.appScope.launch(Dispatchers.IO) {
            // a newer version may have come out since the last check: always install the newest one
            val release = (runCatching { fetchNewest() }.getOrNull() as? State.Available)?.release
                ?.takeIf { compareVersions(it.version, given.version) > 0 } ?: given
            if (release !== given) { _available.value = release; _state.value = State.Downloading(release, 0f) }
            runCatching {
                val file = File(app.cacheDir, "update.apk")
                val client = app.http.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
                val req = Request.Builder().url(release.apkUrl).header("User-Agent", "DhakaFlixTV/${BuildConfig.VERSION_NAME}").build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("Download HTTP ${r.code}")
                    val b = r.body ?: throw java.io.IOException("Empty download")
                    val total = b.contentLength().takeIf { it > 0 } ?: release.size
                    b.byteStream().use { input ->
                        file.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastPct = -1
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val pct = (done * 100 / total).toInt()
                                    if (pct != lastPct) { lastPct = pct; _state.value = State.Downloading(release, pct / 100f) }
                                }
                            }
                        }
                    }
                }
                _state.value = State.Installing(release)
                install(file)
            }.onFailure { _state.value = State.Failed(it.message ?: it.toString(), release) }
        }
    }

    /** Hands the APK to Android's package installer; Android shows its own "Update this app?" screen. */
    private fun install(file: File) {
        val ctx = app
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { session ->
            file.inputStream().use { input ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    input.copyTo(out, 64 * 1024)
                    session.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val intent = Intent(ctx, InstallReceiver::class.java)
            session.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
    }

    internal fun onConfirmMissing() {
        val rel = (_state.value as? State.Installing)?.release
        _state.value = if (rel != null && !canInstall()) State.NeedsPermission(rel)
        else State.Failed("This device couldn't show the install screen", rel)
    }

    internal fun onInstallResult(status: Int, message: String?) {
        val rel = (_state.value as? State.Installing)?.release
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Unit // the confirm screen is being shown
            PackageInstaller.STATUS_SUCCESS -> _state.value = State.Idle // the app restarts as the new version
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.value = rel?.let { State.Available(it) } ?: State.Idle
            else -> _state.value = State.Failed(message ?: "Install failed ($status)", rel)
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = confirm != null && confirm.resolveActivity(context.packageManager) != null &&
                runCatching { context.startActivity(confirm) }.isSuccess
            if (!ok) {
                // no confirm screen on this device: most likely "Unknown sources" is off for the app
                Updater.onConfirmMissing()
                return
            }
        }
        Updater.onInstallResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
