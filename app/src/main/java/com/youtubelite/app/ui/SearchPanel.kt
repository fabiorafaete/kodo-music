package com.youtubelite.app.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.youtubelite.app.R
import com.youtubelite.app.data.SearchHistory
import com.youtubelite.app.databinding.ActivityMainBinding
import com.youtubelite.app.databinding.ItemSearchSuggestionBinding

/** As últimas pesquisas e as mais feitas, mostradas no lugar da lista ao abrir a busca. */
class SearchPanel(
    private val binding: ActivityMainBinding,
    private val history: SearchHistory,
    private val onPick: (String) -> Unit
) {
    private val context = binding.root.context
    private var filter = ""

    var isOpen: Boolean
        get() = binding.panelSearch.isVisible
        private set(value) {
            binding.panelSearch.isVisible = value
            binding.rvTracks.isVisible = !value
        }

    init {
        binding.btnClearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(context)
                .setMessage(R.string.clear_history_question)
                .setPositiveButton(R.string.clear_history_confirm) { _, _ ->
                    history.clear()
                    render()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    fun open(typed: String) {
        filter = typed
        render()
        isOpen = true
    }

    fun close() {
        isOpen = false
    }

    private fun render() {
        val recent = history.recent(filter)
        val top = history.mostSearched(filter)
        fill(binding.listRecent, recent)
        fill(binding.listTop, top)
        binding.groupRecent.isVisible = recent.isNotEmpty()
        binding.groupTop.isVisible = top.isNotEmpty()
        binding.btnClearHistory.isVisible = recent.isNotEmpty() && filter.isBlank()
        binding.tvNoSearches.isVisible = recent.isEmpty() && filter.isBlank()
    }

    private fun fill(list: LinearLayout, queries: List<String>) {
        list.removeAllViews()
        for (query in queries) {
            val row = ItemSearchSuggestionBinding.inflate(LayoutInflater.from(context), list, true)
            row.tvQuery.text = query
            row.tvQuery.contentDescription = context.getString(R.string.search_for, query)
            row.tvQuery.setOnClickListener { onPick(query) }
            row.btnRemoveQuery.contentDescription = context.getString(R.string.remove_from_history, query)
            row.btnRemoveQuery.setOnClickListener { remove(it, query) }
            ViewCompat.addAccessibilityAction(
                row.tvQuery, context.getString(R.string.action_remove_history)
            ) { view, _ ->
                remove(view, query)
                true
            }
        }
    }

    private fun remove(anchor: View, query: String) {
        history.remove(query)
        Toast.makeText(
            anchor.context, R.string.removed_from_history, Toast.LENGTH_SHORT
        ).show()
        render()
    }
}
