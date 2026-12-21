package com.aladdin.tv.vod.ui

import com.aladdin.tv.vod.model.VodSort
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.aladdin.tv.R
import com.aladdin.tv.vod.data.VodRepository
import com.aladdin.tv.vod.data.VodSiteHealthRecord
import com.aladdin.tv.vod.data.VodSiteHealthStatus
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.model.VodThemeMode
import com.aladdin.tv.vod.model.VodUiMode
import com.aladdin.tv.vod.update.VodUpdateController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 專責管理「系統設定」相關對話框：
 * - 外觀主題切換（深色／淺色／跟隨系統）
 * - 雙 UI 介面模式切換（自動／電視盒／手機）
 * - 8 站連線與 HTML 改版檢測面板
 * - 背景快取預抓狀態與目前磁碟用量（MB）顯示
 * - 收藏與觀看紀錄 JSON 剪貼簿備份／合併還原
 */
class VodSettingsController(
    private val activity: AppCompatActivity,
    private val repository: VodRepository,
    private val updateController: VodUpdateController,
    private val isTvUiProvider: () -> Boolean,
    private val warmupSummaryProvider: () -> String,
    private val cacheSizeBytesProvider: () -> Long,
    private val showManagedDialog: (AlertDialog) -> Unit,
    private val onApplyThemeMode: (VodThemeMode) -> Unit,
    private val onRestartWarmup: () -> Unit,
    private val onClearAllCache: () -> Unit,
    private val onCatalogChanged: () -> Unit,
    private val onRecordsChanged: () -> Unit,
) {
    private var healthProbeJob: Job? = null
    private var cacheSizeJob: Job? = null

    fun showSortDialog() = showManagedDialog(AlertDialog.Builder(activity)
        .setTitle("影片排序（缺少資料的影片排在後面）")
        .setSingleChoiceItems(VodSort.entries.map { it.label }.toTypedArray(), repository.sortMode.ordinal) { dialog, index ->
            repository.sortMode = VodSort.entries[index]
            dialog.dismiss()
            onCatalogChanged()
        }.create())

    fun showSettingsMenu() {
        val themeLabel = when (repository.getThemeMode()) {
            VodThemeMode.DARK -> activity.getString(R.string.vod_theme_dark)
            VodThemeMode.LIGHT -> activity.getString(R.string.vod_theme_light)
            VodThemeMode.SYSTEM -> activity.getString(R.string.vod_theme_system)
        }
        val uiLabel = when (repository.getUiMode()) {
            VodUiMode.AUTO -> {
                val active = activity.getString(
                    if (isTvUiProvider()) R.string.vod_ui_mode_tv_short else R.string.vod_ui_mode_phone_short
                )
                "${activity.getString(R.string.vod_ui_mode_auto_short)}（$active）"
            }

            VodUiMode.TV -> activity.getString(R.string.vod_ui_mode_tv_short)
            VodUiMode.PHONE -> activity.getString(R.string.vod_ui_mode_phone_short)
        }
        val remoteUpdate = updateController.getLatestRemoteUpdate()
        val updateLabel = if (remoteUpdate != null) {
            activity.getString(R.string.vod_settings_item_update_new, remoteUpdate.versionName)
        } else {
            activity.getString(R.string.vod_settings_item_update, updateController.getVersionSummaryText())
        }

        val items = mutableListOf(
            activity.getString(R.string.vod_settings_item_theme, themeLabel),
            activity.getString(R.string.vod_settings_item_ui_mode, uiLabel),
            activity.getString(R.string.vod_settings_item_health, buildHealthSummaryText()),
            activity.getString(R.string.vod_settings_item_warmup, warmupSummaryProvider()),
            updateLabel,
            activity.getString(R.string.vod_settings_item_backup),
            activity.getString(R.string.vod_settings_item_clear_cache_sized, "計算中…"),
            activity.getString(R.string.vod_settings_item_clear_records),
            "瀏覽與搜尋來源 · " + repository.enabledSites().size + " 站",
        )
        val adapter = ArrayAdapter(activity, R.layout.item_vod_settings_row, items)

        val settingsDialog = AlertDialog.Builder(activity)
            .setTitle(R.string.vod_settings_title)
            .setAdapter(adapter) { _, which ->
                when (which) {
                    0 -> showThemeModeDialog()
                    1 -> showUiModeDialog()
                    2 -> showSiteHealthDialog(autoStartProbe = false)
                    3 -> {
                        onRestartWarmup()
                        Toast.makeText(activity, R.string.vod_warmup_started_toast, Toast.LENGTH_SHORT).show()
                    }

                    4 -> updateController.onUpdateButtonClicked()
                    5 -> showBackupRestoreDialog()
                    6 -> {
                        onClearAllCache()
                        Toast.makeText(activity, R.string.vod_cache_cleared, Toast.LENGTH_SHORT).show()
                    }

                    8 -> {
                        val enabled = repository.enabledSites()
                        val checked = BooleanArray(VodSite.entries.size) { VodSite.entries[it] in enabled }
                        showManagedDialog(AlertDialog.Builder(activity)
                            .setTitle("瀏覽與搜尋來源（至少保留一站）")
                            .setMultiChoiceItems(VodSite.entries.map { it.displayName }.toTypedArray(), checked) { _, index, value ->
                                checked[index] = value
                            }
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                val sites = VodSite.entries.filterIndexed { i, _ -> checked[i] }
                                if (sites.isNotEmpty()) {
                                    repository.setEnabledSites(sites)
                                    onCatalogChanged()
                                } else Toast.makeText(activity, "未變更，至少須保留一站", Toast.LENGTH_SHORT).show()
                            }.setNegativeButton(android.R.string.cancel, null).create())
                    }
                    7 -> {
                        showManagedDialog(
                            AlertDialog.Builder(activity)
                                .setMessage(R.string.vod_clear_records_confirm)
                                .setPositiveButton(R.string.vod_clear_history) { _, _ ->
                                    repository.clearWatchHistory()
                                    repository.clearSearchHistory()
                                    onRecordsChanged()
                                    Toast.makeText(activity, R.string.vod_records_cleared, Toast.LENGTH_SHORT).show()
                                }
                                .setNegativeButton(R.string.vod_close, null)
                                .create()
                        )
                    }
                }
            }
            .setNegativeButton(R.string.vod_close, null)
            .create()

        settingsDialog.setOnShowListener {
            val d = activity.resources.displayMetrics.density
            settingsDialog.listView?.let { lv ->
                lv.dividerHeight = 0
                lv.selector = ContextCompat.getDrawable(activity, R.drawable.bg_vod_nav_item)
                lv.setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
                lv.post {
                    lv.setSelection(0)
                    lv.requestFocus()
                }
            }
            settingsDialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                setBackgroundResource(R.drawable.bg_vod_chip)
                setTextColor(ContextCompat.getColor(activity, R.color.vod_text_chip))
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
            }
        }

        settingsDialog.setOnDismissListener {
            cacheSizeJob?.cancel()
        }
        showManagedDialog(settingsDialog)

        cacheSizeJob?.cancel()
        cacheSizeJob = activity.lifecycleScope.launch {
            val sizeBytes = withContext(Dispatchers.IO) { cacheSizeBytesProvider() }
            if (settingsDialog.isShowing) {
                items[6] = activity.getString(R.string.vod_settings_item_clear_cache_sized, formatCacheSize(sizeBytes))
                adapter.notifyDataSetChanged()
            }
        }
    }

    fun onDestroy() {
        healthProbeJob?.cancel()
        cacheSizeJob?.cancel()
    }

    private fun buildHealthSummaryText(): String {
        val (healthy, abnormal, unknown) = repository.healthMonitor.countSummary()
        val total = VodSite.entries.size
        return when {
            unknown == total -> activity.getString(R.string.vod_health_summary_unknown)
            abnormal > 0 -> activity.getString(R.string.vod_health_summary_warn, healthy, total, abnormal)
            else -> activity.getString(R.string.vod_health_summary_ok, healthy, total)
        }
    }

    private fun showSiteHealthDialog(autoStartProbe: Boolean) {
        val messageView = TextView(activity).apply {
            val padH = (22 * activity.resources.displayMetrics.density).toInt()
            val padV = (12 * activity.resources.displayMetrics.density).toInt()
            setPadding(padH, padV, padH, padV)
            setTextColor(ContextCompat.getColor(activity, R.color.vod_text_primary))
            textSize = 13f
            setLineSpacing(0f, 1.3f)
            text = formatSiteHealthReport(repository.healthMonitor.getAllRecords(), probing = autoStartProbe)
        }
        val scroll = ScrollView(activity).apply {
            isFocusable = true
            addView(messageView)
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.vod_health_dialog_title)
            .setView(scroll)
            .setPositiveButton(R.string.vod_health_probe_now, null)
            .setNegativeButton(R.string.vod_close, null)
            .create()

        fun triggerProbe() {
            healthProbeJob?.cancel()
            val probeBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            probeBtn?.isEnabled = false
            messageView.text = formatSiteHealthReport(repository.healthMonitor.getAllRecords(), probing = true)
            healthProbeJob = activity.lifecycleScope.launch {
                try {
                    val checked = repository.runFullSiteHealthCheck {
                        if (dialog.isShowing) {
                            messageView.text = formatSiteHealthReport(
                                repository.healthMonitor.getAllRecords(),
                                probing = true,
                            )
                        }
                    }
                    if (dialog.isShowing) {
                        messageView.text = formatSiteHealthReport(checked, probing = false)
                    }
                } finally {
                    if (dialog.isShowing) {
                        probeBtn?.isEnabled = true
                    }
                }
            }
        }

        dialog.setOnShowListener {
            val probeBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            probeBtn?.setOnClickListener {
                triggerProbe()
            }
            probeBtn?.post { probeBtn.requestFocus() }
            if (autoStartProbe) {
                triggerProbe()
            }
        }
        dialog.setOnDismissListener {
            healthProbeJob?.cancel()
        }
        showManagedDialog(dialog)
    }

    private fun formatSiteHealthReport(records: List<VodSiteHealthRecord>, probing: Boolean): String {
        val sb = StringBuilder()
        if (probing) {
            sb.append(activity.getString(R.string.vod_health_probing)).append("\n\n")
        }
        val now = System.currentTimeMillis()
        for (r in records) {
            val statusLabel = when (r.status) {
                VodSiteHealthStatus.HEALTHY -> activity.getString(R.string.vod_health_status_ok)
                VodSiteHealthStatus.HTML_CHANGED -> activity.getString(R.string.vod_health_status_html_changed)
                VodSiteHealthStatus.CLOUDFLARE_BLOCKED -> activity.getString(R.string.vod_health_status_cloudflare)
                VodSiteHealthStatus.HTTP_ERROR -> activity.getString(R.string.vod_health_status_http_error)
                VodSiteHealthStatus.NETWORK_ERROR -> activity.getString(R.string.vod_health_status_network_error)
                VodSiteHealthStatus.UNKNOWN -> activity.getString(R.string.vod_health_status_unknown)
            }
            sb.append("[").append(statusLabel).append("] ")
                .append(r.site.displayName)
                .append(" (").append(r.site.primaryHost).append(")\n")
            if (r.detailMessage.isNotBlank()) {
                sb.append("  ").append(r.detailMessage)
                if (r.isInCooldown(now)) {
                    val remainMin = ((r.cooldownUntilMs - now) / 60_000L + 1L).coerceAtLeast(1L)
                    sb.append(" · 自動跳過中（約 ${remainMin} 分鐘）")
                }
                sb.append("\n")
            }
        }
        return sb.toString().trimEnd()
    }

    private fun showBackupRestoreDialog() {
        val favCount = repository.getFavorites().size
        val histCount = repository.getWatchHistory().size
        val msg = activity.getString(R.string.vod_backup_dialog_msg, favCount, histCount)

        showManagedDialog(
            AlertDialog.Builder(activity)
                .setTitle(R.string.vod_backup_dialog_title)
                .setMessage(msg)
                .setPositiveButton(R.string.vod_backup_export_btn) { _, _ ->
                    val json = repository.exportUserDataJson()
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("aladdin_vod_backup", json))
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.vod_backup_exported_toast, favCount, histCount),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                .setNeutralButton(R.string.vod_backup_import_btn) { _, _ ->
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
                    val imported = repository.importUserDataJson(clipText)
                    if (imported != null) {
                        onRecordsChanged()
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.vod_backup_imported_toast, imported.first, imported.second),
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        Toast.makeText(activity, R.string.vod_backup_import_invalid, Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton(R.string.vod_close, null)
                .create()
        )
    }

    private fun showThemeModeDialog() {
        val modes = listOf(VodThemeMode.DARK, VodThemeMode.LIGHT, VodThemeMode.SYSTEM)
        val labels = arrayOf(
            activity.getString(R.string.vod_theme_dark),
            activity.getString(R.string.vod_theme_light),
            activity.getString(R.string.vod_theme_system),
        )
        val current = repository.getThemeMode()
        val checkedIdx = modes.indexOf(current).coerceAtLeast(0)

        showManagedDialog(
            AlertDialog.Builder(activity)
                .setTitle(R.string.vod_theme_dialog_title)
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = modes.getOrNull(which) ?: VodThemeMode.DARK
                    dialog.dismiss()
                    if (chosen != current) {
                        repository.setThemeMode(chosen)
                        onApplyThemeMode(chosen)
                    }
                }
                .setNegativeButton(R.string.vod_close, null)
                .create()
        )
    }

    private fun showUiModeDialog() {
        val modes = listOf(VodUiMode.AUTO, VodUiMode.TV, VodUiMode.PHONE)
        val labels = arrayOf(
            activity.getString(R.string.vod_ui_mode_auto),
            activity.getString(R.string.vod_ui_mode_tv),
            activity.getString(R.string.vod_ui_mode_phone),
        )
        val current = repository.getUiMode()
        val checkedIdx = modes.indexOf(current).coerceAtLeast(0)

        showManagedDialog(
            AlertDialog.Builder(activity)
                .setTitle(R.string.vod_ui_mode_dialog_title)
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = modes.getOrNull(which) ?: VodUiMode.AUTO
                    dialog.dismiss()
                    if (chosen != current) {
                        repository.setUiMode(chosen)
                        activity.recreate()
                    }
                }
                .setNegativeButton(R.string.vod_close, null)
                .create()
        )
    }

    private fun formatCacheSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            bytes >= 1024L -> "${bytes / 1024L} KB"
            else -> "0 KB"
        }
    }
}
