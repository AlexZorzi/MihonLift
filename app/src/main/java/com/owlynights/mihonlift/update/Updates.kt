package com.owlynights.mihonlift.update

import com.owlynights.mihonlift.R
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.owlynights.mihonlift.BuildConfig
import com.owlynights.mihonlift.Links
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** A published release with its APK (as attached by .github/workflows/release.yml). */
data class AppRelease(
    val version: String,
    val notes: String,
    val pageUrl: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    /** "<sha256>  <file>" text attached next to the APK; null on releases without one. */
    val sha256Url: String?,
)

/** Version strings "1.2.3" / "v1.2.3" and GitHub release JSON. Pure, so it is unit-tested. */
object ReleaseInfo {
    /** [major, minor, patch], or null when not MAJOR[.MINOR[.PATCH]] (a "-beta" suffix is ignored). */
    fun parseVersion(v: String): List<Int>? {
        val parts = v.trim().removePrefix("v").substringBefore('-').split('.')
        if (parts.isEmpty() || parts.size > 3) return null
        val nums = parts.map { it.toIntOrNull() ?: return null }
        return nums + List(3 - nums.size) { 0 }
    }

    fun isNewer(candidate: String, current: String): Boolean {
        val a = parseVersion(candidate) ?: return false
        val b = parseVersion(current) ?: return true
        for (i in 0..2) if (a[i] != b[i]) return a[i] > b[i]
        return false
    }

    /** From GitHub's "latest release" JSON; null when the release has no APK. */
    fun parseRelease(json: String): AppRelease? {
        val o = JSONObject(json)
        val assets = o.optJSONArray("assets") ?: return null
        val list = (0 until assets.length()).map { assets.getJSONObject(it) }
        val apk = list.firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        val sha = list.firstOrNull { it.optString("name") == apk.optString("name") + ".sha256" }
        return AppRelease(
            version = o.optString("tag_name").removePrefix("v"),
            notes = o.optString("body").trim(),
            pageUrl = o.optString("html_url"),
            apkName = apk.getString("name"),
            apkUrl = apk.getString("browser_download_url"),
            apkSize = apk.optLong("size"),
            sha256Url = sha?.optString("browser_download_url"),
        )
    }
}

/** GitHub has no published release to read (none yet, or the repository isn't public). */
class NoReleasesException : IOException("No published release found")

/** What the update UI shows. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease, val done: Long, val total: Long) : UpdateState
    data class ReadyToInstall(val release: AppRelease, val apk: File) : UpdateState
    data class Installing(val release: AppRelease) : UpdateState
    /** [reason] is a string resource; [detail] (technical, untranslated) fills its %1${'$'}s if any. */
    data class Failed(@androidx.annotation.StringRes val reason: Int, val detail: String = "") : UpdateState
}

/**
 * Checks GitHub for a newer release, downloads its APK (checked against the release's SHA-256) and
 * hands it to Android's PackageInstaller. Android asks the user to confirm and only accepts an APK
 * signed with the same key as the installed app, so nothing else can replace MihonLift.
 */
object Updates {
    private const val TAG = "Updates"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = mutableState.asStateFlow()
    private var job: Job? = null

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    /** Latest release when it is newer than this app; throws on network / server errors. */
    suspend fun fetchNewer(): AppRelease? = withContext(Dispatchers.IO) {
        if (BuildConfig.COMMIT_BUILD) return@withContext null
        val conn = (URL(Links.LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MihonLift/${BuildConfig.VERSION_NAME}")
        }
        try {
            when (conn.responseCode) {
                200 -> ReleaseInfo.parseRelease(conn.inputStream.bufferedReader().use { it.readText() })
                    ?.takeIf { ReleaseInfo.isNewer(it.version, currentVersion) }
                // No published release yet, or the repository isn't public: not the same as "up to date".
                404 -> throw NoReleasesException()
                else -> throw IOException("GitHub answered HTTP ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }

    fun check() {
        if (job?.isActive == true) return
        job = scope.launch {
            mutableState.value = UpdateState.Checking
            mutableState.value = runCatching { fetchNewer() }.fold(
                onSuccess = { r -> r?.let { UpdateState.Available(it) } ?: UpdateState.UpToDate },
                onFailure = {
                    if (it is NoReleasesException) UpdateState.Failed(R.string.update_no_release)
                    else UpdateState.Failed(R.string.update_check_failed, it.message ?: it.javaClass.simpleName)
                },
            )
        }
    }

    fun download(context: Context, release: AppRelease) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            mutableState.value = UpdateState.Downloading(release, 0, release.apkSize)
            mutableState.value = runCatching { downloadVerified(app, release) }.fold(
                onSuccess = { UpdateState.ReadyToInstall(release, it) },
                onFailure = { e ->
                    if (e is kotlinx.coroutines.CancellationException) UpdateState.Available(release)
                    else UpdateState.Failed(R.string.update_download_failed, e.message ?: e.javaClass.simpleName)
                },
            )
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun dismiss() {
        if (job?.isActive != true) mutableState.value = UpdateState.Idle
    }

    private suspend fun downloadVerified(context: Context, release: AppRelease): File {
        val dir = File(context.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
        val apk = File(dir, release.apkName)
        val expected = release.sha256Url?.let { url -> fetchText(url).trim().substringBefore(' ').lowercase() }
        val md = MessageDigest.getInstance("SHA-256")
        val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "MihonLift/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            var done = 0L
            var lastReport = 0L
            conn.inputStream.use { input ->
                apk.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (done - lastReport > 512 * 1024) {
                            lastReport = done
                            mutableState.value = UpdateState.Downloading(release, done, total)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            apk.delete()
            throw e
        } finally {
            conn.disconnect()
        }
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        if (expected != null && expected != actual) {
            apk.delete()
            throw IOException("the file doesn't match the release's SHA-256")
        }
        return apk
    }

    private fun fetchText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", "MihonLift/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} for the checksum")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** Android requires the user to allow MihonLift to install apps ("Install unknown apps"). */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun allowInstallIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** Starts the install; Android shows its confirmation, then replaces and restarts the app. */
    fun install(context: Context, release: AppRelease, apk: File) {
        val app = context.applicationContext
        mutableState.value = UpdateState.Installing(release)
        runCatching {
            val installer = app.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                setSize(apk.length())
                // Skips the extra prompt when Android allows it (MihonLift installed itself before).
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val callback = PendingIntent.getBroadcast(
                    app,
                    id,
                    Intent(app, InstallResultReceiver::class.java).setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(callback.intentSender)
            }
        }.onFailure {
            Log.e(TAG, "Install failed", it)
            mutableState.value = UpdateState.Failed(R.string.update_install_start_failed, it.message ?: it.javaClass.simpleName)
        }
    }

    internal fun onInstallResult(status: Int, message: String?) {
        if (status == PackageInstaller.STATUS_SUCCESS) return // The app is being replaced and restarted.
        mutableState.value = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateState.Failed(R.string.update_install_cancelled)
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                UpdateState.Failed(R.string.update_install_conflict)
            PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateState.Failed(R.string.update_install_storage)
            else -> UpdateState.Failed(R.string.update_install_failed, message ?: "")
        }
    }
}

/** PackageInstaller's answer: shows Android's confirmation when needed, reports failures. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
            return
        }
        Updates.onInstallResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
