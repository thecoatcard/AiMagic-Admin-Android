package com.aimagic.admin

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.Call

internal data class InstallHistory(val current: String, val previous: String?, val updatedAt: Long)

internal enum class UpdatePhase { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, VERIFYING, READY, FAILED }

internal data class UpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: AppRelease? = null,
    val checkedAt: Long = 0,
    val received: Long = 0,
    val file: File? = null,
    val error: String? = null
) {
    val busy get() = phase == UpdatePhase.CHECKING || phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.VERIFYING
}

internal class AppUpdates private constructor(
    private val context: Context,
    private val github: GitHubReleases
) {
    private val preferences = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private val platform = context.packageManager
    @Suppress("DEPRECATION")
    private val installed = platform.getPackageInfo(context.packageName, 0)
    val history = readInstallHistory()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val observers = linkedSetOf<(UpdateState) -> Unit>()
    private var download: Call? = null
    private var operation = 0
    private var automaticCheckAt = 0L
    var state = UpdateState(checkedAt = preferences.getLong("checked_at", 0))
        private set

    fun observe(observer: (UpdateState) -> Unit): () -> Unit {
        observers.add(observer)
        observer(state)
        return { observers.remove(observer) }
    }

    fun checkAutomatically() {
        val now = System.currentTimeMillis()
        if (state.phase == UpdatePhase.READY || state.busy) return
        val hasCachedApk = automaticCheckAt == 0L &&
            context.cacheDir.resolve("updates").listFiles()?.any { it.isFile && it.name.endsWith(".apk") } == true
        if ((!hasCachedApk && now - state.checkedAt < CHECK_INTERVAL) || now - automaticCheckAt < RETRY_INTERVAL) return
        automaticCheckAt = now
        check()
    }

    fun check() {
        if (state.busy) return
        val current = AppVersion.parse(history.current) ?: return publish(UpdateState(
            phase = UpdatePhase.FAILED, checkedAt = state.checkedAt, error = "This build has an unsupported version number."
        ))
        val checkedAt = state.checkedAt
        publish(state.copy(phase = UpdatePhase.CHECKING, error = null))
        worker.execute {
            val result = runCatching {
                val release = github.latest(current)
                val readyFile = release?.let { expected ->
                    val file = File(context.cacheDir, "updates/${expected.apkName}")
                    runCatching verify@{
                        if (!matchesReleaseBytes(file, expected)) return@verify null
                        validateApk(file, expected.version)
                        file
                    }.getOrNull()
                }
                release to readyFile
            }
            main.post {
                result.fold({ (release, readyFile) ->
                    val finished = System.currentTimeMillis()
                    preferences.edit().putLong("checked_at", finished).apply()

                    val phase = when {
                        release == null -> UpdatePhase.CURRENT
                        readyFile != null -> UpdatePhase.READY
                        else -> UpdatePhase.AVAILABLE
                    }
                    publish(UpdateState(phase, release, finished, file = readyFile))
                }, { error ->
                    val previous = state
                    publish(previous.copy(phase = UpdatePhase.FAILED, checkedAt = checkedAt, error = checkError(error)))
                })
            }
        }
    }

    fun startDownload() {
        val release = state.release ?: return
        if (state.busy || state.phase == UpdatePhase.READY) return
        val id = ++operation
        val call = github.downloadCall(release)
        download = call
        publish(state.copy(phase = UpdatePhase.DOWNLOADING, received = 0, file = null, error = null))
        worker.execute {
            val result = runCatching {
                val folder = File(context.cacheDir, "updates")
                if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Could not prepare storage for the update.")
                folder.listFiles()?.forEach { if (it.isFile && (it.name.endsWith(".apk") || it.name.endsWith(".part"))) it.delete() }
                val part = File(folder, "${release.apkName}.part")
                val apk = File(folder, release.apkName)
                try {
                    var lastReport = 0L
                    github.download(release, call, part) { received ->
                        val now = SystemClock.elapsedRealtime()
                        if (received == release.size || now - lastReport >= 120) {
                            lastReport = now
                            main.post {
                                if (id == operation && state.phase == UpdatePhase.DOWNLOADING) publish(state.copy(received = received))
                            }
                        }
                    }
                    if (!part.renameTo(apk)) throw IOException("Could not save the verified download.")
                    main.post {
                        if (id == operation) publish(state.copy(phase = UpdatePhase.VERIFYING, received = release.size))
                    }
                    if (call.isCanceled()) throw IOException("Download cancelled.")
                    validateApk(apk, release.version)
                    apk
                } catch (error: Exception) {
                    part.delete()
                    apk.delete()
                    throw error
                }
            }
            main.post {
                if (id == operation) {
                    download = null
                    result.fold({ apk -> publish(state.copy(phase = UpdatePhase.READY, file = apk)) },
                        { error -> publish(state.copy(phase = UpdatePhase.FAILED, error = checkError(error))) })
                }
            }
        }
    }

    fun cancelDownload() {
        if (state.phase != UpdatePhase.DOWNLOADING) return
        ++operation
        download?.cancel()
        download = null
        publish(state.copy(phase = UpdatePhase.AVAILABLE, received = 0, error = null))
    }

    fun install(activity: Activity): String? {
        val file = state.file?.takeIf(File::isFile) ?: run {
            publish(state.copy(phase = UpdatePhase.AVAILABLE, file = null))
            return "The installer is no longer on this phone. Download it again."
        }
        return runCatching {
            if (!platform.canRequestPackageInstalls()) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                return "Allow installs for AiMagic Admin, then return and tap Install update."
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newUri(context.contentResolver, "AiMagic Admin update", uri)
            })
            null
        }.getOrElse { "Android could not open the installer. Download the APK from GitHub to install it." }
    }

    private fun readInstallHistory(): InstallHistory {
        val current = installed.versionName.orEmpty()
        val previous = preferences.getString("installed_version", null)
        if (previous != current) {
            preferences.edit().putString("installed_version", current).apply {
                if (previous != null) putString("previous_version", previous)
            }.apply()
        }
        return InstallHistory(current, preferences.getString("previous_version", null), installed.lastUpdateTime)
    }

    @Suppress("DEPRECATION")
    private fun validateApk(file: File, expected: AppVersion) {
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val candidate = platform.getPackageArchiveInfo(file.absolutePath, flag)
        val current = platform.getPackageInfo(context.packageName, flag)
        if (candidate == null || candidate.packageName != current.packageName ||
            candidate.versionName != expected.toString() || versionCode(candidate) <= versionCode(current) ||
            signers(candidate).isEmpty() || signers(candidate) != signers(current)) {
            throw IOException("This APK does not match the app, version, or signing key installed on this phone.")
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo) =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo) =
        (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures)
            ?.map { it.toCharsString() }?.toSet().orEmpty()

    private fun checkError(error: Throwable): String =
        if (error is java.net.SocketTimeoutException || error is java.net.UnknownHostException || error is java.net.ConnectException) {
            "Could not reach GitHub. Check your connection and try again."
        } else if (error is IOException) {
            error.message?.take(180) ?: "The update could not be processed. Try again."
        } else {
            "The update could not be processed. Try again."
        }

    private fun publish(value: UpdateState) {
        state = value
        observers.toList().forEach { it(value) }
    }

    companion object {
        private val CHECK_INTERVAL = TimeUnit.HOURS.toMillis(12)
        private val RETRY_INTERVAL = TimeUnit.MINUTES.toMillis(10)
        private var instance: AppUpdates? = null

        fun get(context: Context): AppUpdates =
            instance ?: AppUpdates(context.applicationContext, GitHubReleases()).also { instance = it }
    }
}
