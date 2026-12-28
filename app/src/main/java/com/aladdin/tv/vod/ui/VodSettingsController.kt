package com.aladdin.tv.vod.ui

import com.aladdin.tv.vod.model.VodCacheProfile
import com.aladdin.tv.vod.model.VodCacheTtlMode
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
 * - 來源線路管理（啟用開關與連線／HTML 改版檢測）
 * - 磁碟快取用量（MB）顯示與清除
 * - 收藏與觀看紀錄 JSON 剪貼簿備份／合併還原
 */
class VodSettingsController(
    private val activity: AppCompatActivity,
    private val repository: VodRepository,
    private val updateController: VodUpdateController,
    private val isTvUiProvider: () -> Boolean,
    private val cacheSizeBytesProvider: () -> Long,
    private val showManagedDialog: (AlertDialog) -> Unit,
    private val onApplyThemeMode: (VodThemeMode) -> Unit,
    private val onCachePolicyChanged: () -> Unit,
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
            activity.getString(R.string.vod_settings_item_health, buildSourcesSummaryText()),
            updateLabel,
            activity.getString(R.string.vod_settings_item_backup),
            "快取空間：${repository.getCacheProfile().label}",
            "片單快取有效期：${repository.getCacheTtlMode().label}",
            activity.getString(R.string.vod_settings_item_clear_cache_sized, "計算中…"),
            activity.getString(R.string.vod_settings_item_clear_records),
        )
        val adapter = ArrayAdapter(activity, R.layout.item_vod_settings_row, items)

        val settingsDialog = AlertDialog.Builder(activity)
            .setTitle(R.string.vod_settings_title)
            .setAdapter(adapter) { _, which ->
                when (which) {
                    0 -> showThemeModeDialog()
                    1 -> showUiModeDialog()
                    2 -> showSourcesManagerDialog()
                    3 -> updateController.onUpdateButtonClicked()
                    4 -> showBackupRestoreDialog()
                    5 -> showCacheProfileDialog()
                    6 -> showCacheTtlDialog()
                    7 -> onClearAllCache()

                    8 -> {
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
                items[7] = activity.getString(R.string.vod_settings_item_clear_cache_sized, formatCacheSize(sizeBytes))
                adapter.notifyDataSetChanged()
            }
        }
    }

    fun onDestroy() {
        healthProbeJob?.cancel()
        cacheSizeJob?.cancel()
    }

    private fun buildSourcesSummaryText(): String {
        val enabledCount = repository.enabledSites().size
        val (healthy, abnormal, unknown) = repository.healthMonitor.countSummary()
        val total = VodSite.entries.size
        val healthPart = when {
            unknown == total -> activity.getString(R.string.vod_health_summary_unknown)
            abnormal > 0 -> activity.getString(R.string.vod_health_summary_warn, healthy, total, abnormal)
            else -> activity.getString(R.string.vod_health_summary_ok, healthy, total)
        }
        return "$enabledCount/$total 啟用 · $healthPart"
    }

    private fun formatSourceRowLabel(site: VodSite, record: VodSiteHealthRecord, nowMs: Long): String {
        val statusLabel = when (record.status) {
            VodSiteHealthStatus.HEALTHY -> activity.getString(R.string.vod_health_status_ok)
            VodSiteHealthStatus.HTML_CHANGED -> activity.getString(R.string.vod_health_status_html_changed)
            VodSiteHealthStatus.CLOUDFLARE_BLOCKED -> activity.getString(R.string.vod_health_status_cloudflare)
            VodSiteHealthStatus.HTTP_ERROR -> activity.getString(R.string.vod_health_status_http_error)
            VodSiteHealthStatus.NETWORK_ERROR -> activity.getString(R.string.vod_health_status_network_error)
            VodSiteHealthStatus.UNKNOWN -> activity.getString(R.string.vod_health_status_unknown)
        }
        val extra = when {
            record.status == VodSiteHealthStatus.HEALTHY && record.latencyMs > 0L -> " · ${record.latencyMs}ms"
            record.isInCooldown(nowMs) -> {
                val remainMin = ((record.cooldownUntilMs - nowMs) / 60_000L + 1L).coerceAtLeast(1L)
                " · 冷卻 ${remainMin} 分"
            }
            else -> ""
        }
        return "${site.displayName}（$statusLabel$extra）"
    }

    private fun showSourcesManagerDialog() {
        val allSites = VodSite.entries
        val enabled = repository.enabledSites().toSet()
        val checked = BooleanArray(allSites.size) { allSites[it] in enabled }
        val now = System.currentTimeMillis()
        val labels = Array(allSites.size) { idx ->
            val site = allSites[idx]
            formatSourceRowLabel(site, repository.healthMonitor.getRecord(site), now)
        }

        val listAdapter = ArrayAdapter(activity, android.R.layout.simple_list_item_multiple_choice, labels)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.vod_health_dialog_title)
            .setAdapter(listAdapter, null)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.vod_health_probe_now, null)
            .setNegativeButton(R.string.vod_sources_enable_all, null)
            .create()

        fun refreshLabels(records: List<VodSiteHealthRecord>) {
            val map = records.associateBy { it.site }
            val ts = System.currentTimeMillis()
            for (i in allSites.indices) {
                val site = allSites[i]
                labels[i] = formatSourceRowLabel(site, map[site] ?: repository.healthMonitor.getRecord(site), ts)
            }
            listAdapter.notifyDataSetChanged()
        }

        fun syncCheckedToList() {
            val lv = dialog.listView ?: return
            for (i in allSites.indices) {
                lv.setItemChecked(i, checked[i])
            }
        }

        dialog.setOnShowListener {
            dialog.listView?.let { lv ->
                lv.choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
                lv.dividerHeight = 0
                lv.selector = ContextCompat.getDrawable(activity, R.drawable.bg_vod_nav_item)
                syncCheckedToList()
                lv.setOnItemClickListener { _, _, position, _ ->
                    checked[position] = lv.isItemChecked(position)
                }
            }

            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val selected = allSites.filterIndexed { i, _ -> checked[i] }
                if (selected.isEmpty()) {
                    Toast.makeText(activity, R.string.vod_sources_min_one, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                repository.setEnabledSites(selected)
                dialog.dismiss()
                onCatalogChanged()
            }

            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                for (i in checked.indices) checked[i] = true
                syncCheckedToList()
                repository.healthMonitor.clearCooldowns()
                refreshLabels(repository.healthMonitor.getAllRecords())
                Toast.makeText(activity, R.string.vod_sources_all_enabled_toast, Toast.LENGTH_SHORT).show()
            }

            val probeBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            probeBtn?.setOnClickListener {
                healthProbeJob?.cancel()
                probeBtn.isEnabled = false
                val probeStartedAt = System.currentTimeMillis()
                val total = allSites.size
                val probingPrefix = activity.getString(R.string.vod_health_probing)
                dialog.setTitle("$probingPrefix（0/$total）")
                healthProbeJob = activity.lifecycleScope.launch {
                    try {
                        val finalRecords = repository.runFullSiteHealthCheck {
                            if (dialog.isShowing) {
                                val allRecords = repository.healthMonitor.getAllRecords()
                                val done = allRecords.count { it.lastCheckedAt >= probeStartedAt }
                                dialog.setTitle("$probingPrefix（$done/$total）")
                                refreshLabels(allRecords)
                            }
                        }
                        if (dialog.isShowing) {
                            refreshLabels(finalRecords)
                        }
                    } finally {
                        if (dialog.isShowing) {
                            dialog.setTitle(R.string.vod_health_dialog_title)
                            probeBtn.isEnabled = true
                        }
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.post {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.requestFocus()
            }
        }
        dialog.setOnDismissListener {
            healthProbeJob?.cancel()
        }
        showManagedDialog(dialog)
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

    private fun showCacheProfileDialog() {
        val profiles = VodCacheProfile.entries
        val labels = profiles.map { it.summary }.toTypedArray()
        val current = repository.getCacheProfile()
        val checkedIdx = profiles.indexOf(current).coerceAtLeast(0)

        showManagedDialog(
            AlertDialog.Builder(activity)
                .setTitle("快取空間上限")
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = profiles.getOrNull(which) ?: VodCacheProfile.STANDARD
                    dialog.dismiss()
                    if (chosen != current) {
                        repository.setCacheProfile(chosen)
                        onCachePolicyChanged()
                        Toast.makeText(activity, "已切換為：${chosen.label}", Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.vod_close, null)
                .create()
        )
    }

    private fun showCacheTtlDialog() {
        val modes = VodCacheTtlMode.entries
        val labels = modes.map { it.summary }.toTypedArray()
        val current = repository.getCacheTtlMode()
        val checkedIdx = modes.indexOf(current).coerceAtLeast(0)

        showManagedDialog(
            AlertDialog.Builder(activity)
                .setTitle("片單快取有效期")
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val chosen = modes.getOrNull(which) ?: VodCacheTtlMode.STANDARD
                    dialog.dismiss()
                    if (chosen != current) {
                        repository.setCacheTtlMode(chosen)
                        onCachePolicyChanged()
                        Toast.makeText(activity, "已切換為：${chosen.label}", Toast.LENGTH_SHORT).show()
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
