package com.aladdin.tv.vod.update

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aladdin.tv.R
import com.aladdin.tv.databinding.DialogVodUpdateProgressBinding
import com.aladdin.tv.databinding.DialogVodUpdateSettingsBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class VodUpdateController(
    private val activity: AppCompatActivity,
    private val showManagedDialog: ((AlertDialog) -> Unit)? = null,
    private val onUpdateAvailableChanged: (VodAppVersionInfo?) -> Unit,
) {
    private val updateManager = VodUpdateManager(activity)

    private var latestRemoteUpdate: VodAppVersionInfo? = null
    private var pendingInstallApk: File? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var activeDialog: AlertDialog? = null

    fun onCreate() {
        updateManager.cleanupOldApks()
        checkSilentlyOnStartup()
    }

    fun onResume() {
        val pending = pendingInstallApk ?: return
        if (!pending.isFile) {
            pendingInstallApk = null
            return
        }
        if (updateManager.canInstallPackages()) {
            pendingInstallApk = null
            launchApkInstaller(pending)
        }
    }

    fun onUpdateButtonClicked() {
        val cached = latestRemoteUpdate
        if (cached != null) {
            showUpdateAvailableDialog(
                currentCode = updateManager.getCurrentVersionCode(),
                currentName = updateManager.getCurrentVersionName(),
                remote = cached,
                fromAutoCheck = false,
            )
        } else {
            showSettingsDialog()
        }
    }

    fun getVersionSummaryText(): String =
        "v${updateManager.getCurrentVersionName()} (Build ${updateManager.getCurrentVersionCode()})"

    fun getLatestRemoteUpdate(): VodAppVersionInfo? = latestRemoteUpdate

    fun onDestroy() {
        checkJob?.cancel()
        downloadJob?.cancel()
        dismissActiveDialog()
        updateManager.shutdown()
    }

    private fun checkSilentlyOnStartup() {
        if (updateManager.getManifestUrl().isBlank()) return
        checkJob?.cancel()
        checkJob = activity.lifecycleScope.launch {
            val result = updateManager.checkForUpdate()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (result is VodUpdateCheckResult.UpdateAvailable) {
                latestRemoteUpdate = result.remote
                onUpdateAvailableChanged(result.remote)
                val skipped = updateManager.getSkippedVersionCode()
                if (result.remote.forceUpdate || result.remote.versionCode != skipped) {
                    showUpdateAvailableDialog(
                        currentCode = result.currentVersionCode,
                        currentName = result.currentVersionName,
                        remote = result.remote,
                        fromAutoCheck = true,
                    )
                }
            } else if (result is VodUpdateCheckResult.UpToDate) {
                latestRemoteUpdate = null
                onUpdateAvailableChanged(null)
            }
        }
    }

    fun showSettingsDialog() {
        if (activity.isFinishing || activity.isDestroyed) return
        dismissActiveDialog()

        val dialogBinding = DialogVodUpdateSettingsBinding.inflate(activity.layoutInflater)
        dialogBinding.tvCurrentVersion.text = activity.getString(
            R.string.vod_update_current_version,
            updateManager.getCurrentVersionName(),
            updateManager.getCurrentVersionCode(),
        )
        dialogBinding.etManifestUrl.setText(updateManager.getManifestUrl())

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.vod_update_dialog_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.vod_update_check_now, null)
            .setNeutralButton(R.string.vod_update_copy_template, null)
            .setNegativeButton(R.string.vod_close, null)
            .create()

        dialog.setOnShowListener {
            val btnCheck = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val btnCopy = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            btnCheck.setTextColor(ContextCompat.getColor(activity, R.color.vod_accent))
            // TV Box 優先聚焦「立即檢查更新」，避免一打開視窗就跳出虛擬鍵盤擋住按鈕
            btnCheck.post { btnCheck.requestFocus() }

            btnCopy.setOnClickListener {
                copyTemplateToClipboard()
            }

            btnCheck.setOnClickListener {
                val inputUrl = dialogBinding.etManifestUrl.text?.toString()?.trim().orEmpty()
                updateManager.saveManifestUrl(inputUrl)

                dialogBinding.tvCheckStatus.visibility = View.VISIBLE
                dialogBinding.tvCheckStatus.setTextColor(Color.parseColor("#E5A93C"))
                dialogBinding.tvCheckStatus.setText(R.string.vod_update_checking)
                btnCheck.isEnabled = false

                checkJob?.cancel()
                checkJob = activity.lifecycleScope.launch {
                    val result = updateManager.checkForUpdate(inputUrl)
                    if (activity.isFinishing || activity.isDestroyed) return@launch
                    btnCheck.isEnabled = true

                    when (result) {
                        is VodUpdateCheckResult.UpdateAvailable -> {
                            latestRemoteUpdate = result.remote
                            onUpdateAvailableChanged(result.remote)
                            dialog.dismiss()
                            showUpdateAvailableDialog(
                                currentCode = result.currentVersionCode,
                                currentName = result.currentVersionName,
                                remote = result.remote,
                                fromAutoCheck = false,
                            )
                        }

                        is VodUpdateCheckResult.UpToDate -> {
                            latestRemoteUpdate = null
                            onUpdateAvailableChanged(null)
                            dialogBinding.tvCheckStatus.setTextColor(Color.parseColor("#4ADE80"))
                            dialogBinding.tvCheckStatus.text = activity.getString(
                                R.string.vod_update_up_to_date,
                                result.currentVersionName,
                                result.currentVersionCode,
                            )
                        }

                        is VodUpdateCheckResult.Error -> {
                            dialogBinding.tvCheckStatus.setTextColor(Color.parseColor("#F87171"))
                            dialogBinding.tvCheckStatus.text = result.message
                        }
                    }
                }
            }
        }

        presentDialog(dialog)
    }

    private fun showUpdateAvailableDialog(
        currentCode: Long,
        currentName: String,
        remote: VodAppVersionInfo,
        fromAutoCheck: Boolean,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        dismissActiveDialog()

        val notes = remote.releaseNotes.ifBlank { activity.getString(R.string.vod_update_no_notes) }
        val message = buildString {
            append(
                activity.getString(
                    R.string.vod_update_new_summary,
                    currentName,
                    currentCode,
                    remote.versionName,
                    remote.versionCode,
                )
            )
            append("\n\n")
            append(activity.getString(R.string.vod_update_release_notes_header))
            append("\n")
            append(notes)
        }

        val builder = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.vod_update_new_title, remote.versionName))
            .setMessage(message)
            .setCancelable(!remote.forceUpdate)
            .setPositiveButton(R.string.vod_update_download_now) { _, _ ->
                startDownloadAndInstall(remote)
            }

        if (!remote.forceUpdate) {
            builder.setNegativeButton(R.string.vod_update_later, null)
            if (fromAutoCheck) {
                builder.setNeutralButton(R.string.vod_update_skip_version) { _, _ ->
                    updateManager.setSkippedVersionCode(remote.versionCode)
                }
            } else {
                builder.setNeutralButton(R.string.vod_update_dialog_title) { _, _ ->
                    showSettingsDialog()
                }
            }
        }

        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Color.parseColor("#E5A93C"))
        }
        presentDialog(dialog)
    }

    private fun startDownloadAndInstall(remote: VodAppVersionInfo) {
        if (activity.isFinishing || activity.isDestroyed) return
        dismissActiveDialog()

        val progressBinding = DialogVodUpdateProgressBinding.inflate(activity.layoutInflater)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.vod_update_downloading_title, remote.versionName))
            .setView(progressBinding.root)
            .setCancelable(false)
            .setNegativeButton(R.string.vod_update_cancel) { _, _ ->
                downloadJob?.cancel()
                Toast.makeText(activity, R.string.vod_update_cancelled, Toast.LENGTH_SHORT).show()
            }
            .create()

        presentDialog(dialog)

        downloadJob?.cancel()
        downloadJob = activity.lifecycleScope.launch {
            try {
                val apkFile = updateManager.downloadApk(remote) { progress ->
                    activity.runOnUiThread {
                        if (!dialog.isShowing) return@runOnUiThread
                        if (progress.totalBytes > 0L) {
                            progressBinding.pbUpdateDownload.isIndeterminate = false
                            progressBinding.pbUpdateDownload.progress = progress.percent
                            progressBinding.tvDownloadProgress.text = activity.getString(
                                R.string.vod_update_downloading_progress,
                                formatBytes(progress.bytesDownloaded),
                                formatBytes(progress.totalBytes),
                                progress.percent,
                            )
                        } else {
                            progressBinding.pbUpdateDownload.isIndeterminate = true
                            progressBinding.tvDownloadProgress.text = activity.getString(
                                R.string.vod_update_downloading_unknown,
                                formatBytes(progress.bytesDownloaded),
                            )
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (dialog.isShowing) dialog.dismiss()
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    proceedToInstall(apkFile)
                }
            } catch (_: CancellationException) {
                if (dialog.isShowing) dialog.dismiss()
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (dialog.isShowing) dialog.dismiss()
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.vod_update_download_failed, e.message ?: ""),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun proceedToInstall(apkFile: File) {
        if (!updateManager.canInstallPackages()) {
            pendingInstallApk = apkFile
            showUnknownSourcesPermissionDialog()
            return
        }
        pendingInstallApk = null
        launchApkInstaller(apkFile)
    }

    private fun showUnknownSourcesPermissionDialog() {
        if (activity.isFinishing || activity.isDestroyed) return
        dismissActiveDialog()

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.vod_update_permission_title)
            .setMessage(R.string.vod_update_permission_msg)
            .setPositiveButton(R.string.vod_update_open_settings) { _, _ ->
                runCatching {
                    activity.startActivity(updateManager.buildUnknownSourcesSettingsIntent())
                }.onFailure { err ->
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.vod_update_installer_failed, err.message ?: ""),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            .setNegativeButton(R.string.vod_update_cancel) { _, _ ->
                pendingInstallApk = null
            }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Color.parseColor("#E5A93C"))
        }
        presentDialog(dialog)
    }

    private fun presentDialog(dialog: AlertDialog) {
        activeDialog = dialog
        val manager = showManagedDialog
        if (manager != null) {
            manager(dialog)
        } else {
            dialog.show()
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        runCatching {
            activity.startActivity(updateManager.buildInstallApkIntent(apkFile))
        }.onFailure { err ->
            Toast.makeText(
                activity,
                activity.getString(R.string.vod_update_installer_failed, err.message ?: ""),
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun copyTemplateToClipboard() {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("version.json", VodUpdateManager.SAMPLE_VERSION_JSON))
        Toast.makeText(activity, R.string.vod_update_template_copied, Toast.LENGTH_SHORT).show()
    }

    private fun dismissActiveDialog() {
        activeDialog?.let {
            if (it.isShowing) runCatching { it.dismiss() }
        }
        activeDialog = null
    }

    private fun formatBytes(bytes: Long): String {
        val kb = 1024.0
        val mb = kb * 1024.0
        return when {
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }
}
