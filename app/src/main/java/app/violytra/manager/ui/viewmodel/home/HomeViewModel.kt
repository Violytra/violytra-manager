package app.violytra.manager.ui.viewmodel.home

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File
import java.security.MessageDigest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import app.violytra.manager.BuildConfig
import app.violytra.manager.R
import app.violytra.manager.domain.manager.BundleManager
import app.violytra.manager.domain.manager.DownloadManager
import app.violytra.manager.domain.manager.DownloadResult
import app.violytra.manager.domain.manager.InstallManager
import app.violytra.manager.domain.manager.InstallMethod
import app.violytra.manager.domain.manager.PathManager
import app.violytra.manager.domain.manager.PhoenixFeedManager
import app.violytra.manager.domain.manager.PreferenceManager
import app.violytra.manager.domain.repository.RestRepository
import app.violytra.manager.installer.Installer
import app.violytra.manager.installer.session.SessionInstaller
import app.violytra.manager.installer.shizuku.ShizukuInstaller
import app.violytra.manager.installer.shizuku.ShizukuPermissions
import app.violytra.manager.network.dto.PhoenixChannel
import app.violytra.manager.network.dto.Release
import app.violytra.manager.network.utils.CommitsPagingSource
import app.violytra.manager.network.utils.dataOrNull
import app.violytra.manager.utils.DiscordVersion
import app.violytra.manager.utils.isMiui
import app.violytra.manager.utils.showToast
import cafe.adriel.voyager.core.model.ScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import kotlinx.coroutines.launch

class HomeViewModel(
    private val repo: RestRepository,
    val context: Context,
    val prefs: PreferenceManager,
    val installManager: InstallManager,
    val bundleManager: BundleManager,
    private val phoenixFeedManager: PhoenixFeedManager,
    private val downloadManager: DownloadManager,
    private val paths: PathManager
) : ScreenModel {

    var release by mutableStateOf<Release?>(null)
        private set

    private var updateDownloadUrl by mutableStateOf<String?>(null)
    var showUpdateDialog by mutableStateOf(false)
    var isUpdating by mutableStateOf(false)

    var phoenixChannel by mutableStateOf<PhoenixChannel?>(null)
        private set

    var isInstallingPhoenix by mutableStateOf(false)
        private set

    fun isPhoenixUpdateAvailable(): Boolean {
        val channel = phoenixChannel ?: return false
        val installed = installManager.phoenixCurrent ?: return false
        if (channel.code <= 0) return false
        val installedCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            installed.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            installed.versionCode.toLong()
        }
        return channel.code > installedCode
    }
    val commits = Pager(PagingConfig(pageSize = 30)) { CommitsPagingSource(repo) }.flow.cachedIn(
        screenModelScope
    )

    init {
        screenModelScope.launch {
            // A failure is kept in BundleManager.problem for the screen to show.
            if (runCatching { bundleManager.load(refresh = true) }.isSuccess && prefs.autoClearCache) autoClearCache()
        }
        checkForUpdate()
        checkPhoenixFeed()
    }

    private fun checkPhoenixFeed() {
        screenModelScope.launch {
            runCatching { phoenixFeedManager.load() }
                .onSuccess {
                    phoenixChannel = phoenixFeedManager.selectedChannel()
                    phoenixChannel?.packageName?.takeIf { it.isNotBlank() }?.let {
                        prefs.phoenixPackageName = it
                        installManager.getPhoenixInstalled(it)
                    }
                }
                .onFailure { Log.d("HomeViewModel", "Phoenix feed unavailable: ${it.message}") }
        }
    }

    fun launchMod() {
        installManager.current?.let {
            val intent = context.packageManager.getLaunchIntentForPackage(it.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun uninstallMod() {
        installManager.uninstall()
    }

    fun launchModInfo() {
        installManager.current?.let {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                data = Uri.parse("package:${it.packageName}")
                context.startActivity(this)
            }
        }
    }

    fun launchPhoenix() {
        installManager.phoenixCurrent?.let {
            val intent = context.packageManager.getLaunchIntentForPackage(it.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun uninstallPhoenix() {
        installManager.uninstallPhoenix()
    }

    fun launchPhoenixInfo() {
        installManager.phoenixCurrent?.let {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                data = Uri.parse("package:${it.packageName}")
                context.startActivity(this)
            }
        }
    }

    private fun autoClearCache() {
        val currentVersion =
            DiscordVersion.fromVersionCode(installManager.current?.versionCode.toString()) ?: return
        val targetVersion = bundleManager.discordVersion ?: return

        if (targetVersion > currentVersion) paths.discordDownloadsDir.deleteRecursively()
    }

    private fun checkForUpdate() {
        screenModelScope.launch {
            release = repo.getLatestRelease("Violytra/violytra-manager").dataOrNull
            release?.let {
                updateDownloadUrl = it.assets.firstOrNull { asset -> asset.name.endsWith(".apk") }?.browserDownloadUrl
                showUpdateDialog = it.tagName.removePrefix("v") != BuildConfig.VERSION_NAME
            }
        }
    }

    fun downloadAndInstallUpdate(onProgressUpdate: (Float?) -> Unit) {
        screenModelScope.launch {
            val update = paths.updateApk
            if (update.exists()) update.delete()
            isUpdating = true
            val downloadResult =
                downloadManager.downloadUpdate(updateDownloadUrl!!, update, onProgressUpdate)
            isUpdating = false

            if (downloadResult !is DownloadResult.Success) {
                if (downloadResult is DownloadResult.Error) {
                    Log.e("HomeViewModel", "Download failed: ${downloadResult.debugReason}")
                    context.showToast(R.string.msg_download_failed)
                }
                return@launch
            }

            val installMethod = if (prefs.installMethod == InstallMethod.SHIZUKU && !ShizukuPermissions.waitShizukuPermissions()) {
                // Temporarily use DEFAULT if SHIZUKU permissions are not granted
                    context.showToast(R.string.msg_shizuku_denied)
                    InstallMethod.DEFAULT
                } else {
                    prefs.installMethod
                }

            val installer: Installer = when (installMethod) {
                InstallMethod.DEFAULT -> SessionInstaller(context, BuildConfig.APPLICATION_ID)
                InstallMethod.SHIZUKU -> ShizukuInstaller(context)
            }

            installer.installApks(silent = !isMiui, update)
        }
    }

    fun downloadAndInstallPhoenix(onProgressUpdate: (Float?) -> Unit) {
        screenModelScope.launch {
            val channel = phoenixChannel ?: run {
                context.showToast(R.string.msg_phoenix_feed_unavailable)
                return@launch
            }
            val artifact = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
                channel.artifacts[abi] ?: channel.artifacts[abiToFeedKey(abi)]
            } ?: run {
                context.showToast(R.string.msg_phoenix_feed_unavailable)
                return@launch
            }

            val out = File(context.cacheDir, "phoenix-${channel.version}.apk")
            if (out.exists()) out.delete()
            isInstallingPhoenix = true
            val downloadResult = downloadManager.download(artifact.url, out, onProgressUpdate)
            isInstallingPhoenix = false

            if (downloadResult !is DownloadResult.Success) {
                if (downloadResult is DownloadResult.Error) {
                    Log.e("HomeViewModel", "Phoenix download failed: ${downloadResult.debugReason}")
                    context.showToast(R.string.msg_download_failed)
                }
                return@launch
            }

            if (artifact.sha256.isNotBlank()) {
                val actual = sha256(out)
                if (!actual.equals(artifact.sha256, ignoreCase = true)) {
                    out.delete()
                    Log.e("HomeViewModel", "Phoenix sha256 mismatch: expected ${artifact.sha256} got $actual")
                    context.showToast(R.string.msg_download_failed)
                    return@launch
                }
            }

            val installMethod = if (prefs.installMethod == InstallMethod.SHIZUKU && !ShizukuPermissions.waitShizukuPermissions()) {
                context.showToast(R.string.msg_shizuku_denied)
                InstallMethod.DEFAULT
            } else {
                prefs.installMethod
            }

            val installer: Installer = when (installMethod) {
                InstallMethod.DEFAULT -> SessionInstaller(context, BuildConfig.APPLICATION_ID)
                InstallMethod.SHIZUKU -> ShizukuInstaller(context)
            }

            installer.installApks(silent = !isMiui, out)
        }
    }

    private fun abiToFeedKey(abi: String): String = when (abi) {
        "arm64-v8a" -> "android-arm64"
        "armeabi-v7a" -> "android-armv7"
        "x86_64" -> "android-x86_64"
        else -> abi
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

}