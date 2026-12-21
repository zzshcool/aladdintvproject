package com.aladdin.tv.ui.vod

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import android.view.View
import com.aladdin.tv.R
import com.aladdin.tv.databinding.DialogVodSearchBinding
import com.aladdin.tv.vod.data.VodRepository
import com.aladdin.tv.vod.ui.VodChipAdapter
import com.aladdin.tv.vod.ui.VodChipItem

internal fun AppCompatActivity.createVodSearchDialog(
    repository: VodRepository,
    activeSearchKeyword: String,
    hideKeyboard: () -> Unit,
    runSearch: (String) -> Unit,
): AlertDialog {
    val dialogBinding = DialogVodSearchBinding.inflate(layoutInflater)
    dialogBinding.etDialogSearch.setText(activeSearchKeyword)

    val history = repository.getSearchHistory()
    var dialogRef: AlertDialog? = null

    if (history.isNotEmpty()) {
        dialogBinding.searchHistorySection.visibility = View.VISIBLE
        dialogBinding.etDialogSearch.nextFocusDownId = R.id.rvDialogSearchHistory
        val historyAdapter = VodChipAdapter { _, item ->
            dialogRef?.dismiss()
            runSearch(item.label)
        }
        dialogBinding.rvDialogSearchHistory.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        dialogBinding.rvDialogSearchHistory.adapter = historyAdapter
        historyAdapter.submit(history.mapIndexed { i, kw -> VodChipItem("sh_$i", kw) }, activeIndex = -1)
    } else {
        dialogBinding.searchHistorySection.visibility = View.GONE
    }

    val builder = AlertDialog.Builder(this)
        .setTitle(R.string.vod_search_dialog_title)
        .setView(dialogBinding.root)
        .setPositiveButton(R.string.vod_search_btn) { _, _ ->
            val kw = dialogBinding.etDialogSearch.text?.toString()?.trim().orEmpty()
            hideKeyboard()
            if (kw.isNotEmpty()) runSearch(kw)
        }
        .setNegativeButton(R.string.vod_close, null)

    if (history.isNotEmpty()) {
        builder.setNeutralButton(R.string.vod_search_history_clear) { _, _ ->
            repository.clearSearchHistory()
            Toast.makeText(this, R.string.vod_search_history_empty, Toast.LENGTH_SHORT).show()
        }
    }

    val dialog = builder.create()
    dialogRef = dialog
    dialogBinding.etDialogSearch.setOnEditorActionListener { _, actionId, event ->
        if (actionId == EditorInfo.IME_ACTION_SEARCH ||
            (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
        ) {
            val kw = dialogBinding.etDialogSearch.text?.toString()?.trim().orEmpty()
            hideKeyboard()
            dialog.dismiss()
            if (kw.isNotEmpty()) runSearch(kw)
            true
        } else {
            false
        }
    }
    dialog.setOnShowListener {
        val d = resources.displayMetrics.density
        val padH = (14 * d).toInt()
        val gap = (6 * d).toInt()
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL).forEach { which ->
            dialog.getButton(which)?.apply {
                setBackgroundResource(R.drawable.bg_vod_chip)
                setPadding(padH, 0, padH, 0)
                (layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.marginStart = gap
                setTextColor(
                    ContextCompat.getColor(
                        this@createVodSearchDialog,
                        if (which == AlertDialog.BUTTON_POSITIVE) R.color.vod_accent else R.color.vod_text_chip,
                    )
                )
            }
        }
        dialogBinding.etDialogSearch.post { dialogBinding.etDialogSearch.requestFocus() }
    }
    return dialog
}
