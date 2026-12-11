package com.bananacomp.hash3robotclicker

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppsWorkspaceActivity : AppCompatActivity() {
    private lateinit var repository: Hash3Repository
    private lateinit var root: View
    private lateinit var cards: LinearLayout
    private var shortcuts = emptyList<AppShortcutEntity>()
    private var observation: Job? = null
    private var saving = false
    private var pickerOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_apps_workspace)
        repository = Hash3Repository.get(this)
        root = findViewById(R.id.apps_root)
        cards = findViewById(R.id.apps_cards)
        WorkspaceUi.insets(root)
        findViewById<MaterialToolbar>(R.id.apps_toolbar).setNavigationOnClickListener { finish() }
        findViewById<View>(R.id.apps_add).setOnClickListener { chooseApp() }
        findViewById<View>(R.id.apps_retry).setOnClickListener { observe() }
        observe()
    }

    private fun observe() {
        observation?.cancel()
        findViewById<View>(R.id.apps_loading).isVisible = true
        findViewById<View>(R.id.apps_error).isVisible = false
        observation = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    repository.shortcuts.collect {
                        shortcuts = it
                        findViewById<View>(R.id.apps_loading).isVisible = false
                        render()
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    findViewById<View>(R.id.apps_loading).isVisible = false
                    findViewById<View>(R.id.apps_error).isVisible = true
                }
            }
        }
    }

    private fun render() {
        findViewById<TextView>(R.id.apps_count).text = getString(R.string.apps_count_format, shortcuts.size, Hash3Repository.MAX_SHORTCUTS)
        findViewById<View>(R.id.apps_empty).isVisible = shortcuts.isEmpty()
        findViewById<View>(R.id.apps_add).isEnabled = shortcuts.size < Hash3Repository.MAX_SHORTCUTS && !saving
        cards.removeAllViews()
        shortcuts.forEach { shortcut ->
            val card = WorkspaceUi.card(this, cards, shortcut.label, shortcut.packageName, getString(R.string.workspace_shortcut_status), R.drawable.ic_apps, getString(R.string.browser_open)) {
                WorkspaceUi.launch(this, root, shortcut)
            }
            runCatching { packageManager.getActivityIcon(android.content.ComponentName(shortcut.packageName, shortcut.activityName)) }.getOrNull()?.let {
                card.findViewById<android.widget.ImageView>(R.id.workspace_card_icon).apply { imageTintList = null; setImageDrawable(it) }
            }
            card.findViewById<MaterialButton>(R.id.workspace_card_secondary).apply {
                isVisible = true
                setText(R.string.shortcut_remove)
                contentDescription = getString(R.string.shortcut_remove_description, shortcut.label)
                setOnClickListener { remove(shortcut) }
            }
        }
    }

    private fun remove(shortcut: AppShortcutEntity) {
        if (saving) return
        MaterialAlertDialogBuilder(this).setTitle(R.string.shortcut_remove_title)
            .setMessage(getString(R.string.shortcut_remove_body, shortcut.label))
            .setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.shortcut_remove) { _, _ ->
                lifecycleScope.launch {
                    saving = true
                    render()
                    try {
                        repository.deleteUnreferencedShortcut(shortcut.id)
                        WorkspaceUi.message(root, getString(R.string.shortcut_removed))
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        WorkspaceUi.message(root, if (error is IllegalArgumentException) error.message ?: getString(R.string.workspace_operation_error) else getString(R.string.workspace_operation_error))
                    } finally {
                        saving = false
                        render()
                    }
                }
            }.show()
    }

    private data class InstalledApp(val label: String, val packageName: String, val activityName: String)

    @Suppress("DEPRECATION")
    private fun chooseApp() {
        if (pickerOpen || saving) return
        pickerOpen = true
        val form = layoutInflater.inflate(R.layout.dialog_app_picker, null)
        val list = form.findViewById<LinearLayout>(R.id.picker_results)
        val search = form.findViewById<TextInputEditText>(R.id.picker_search)
        val state = form.findViewById<TextView>(R.id.picker_state)
        val progress = form.findViewById<View>(R.id.picker_loading)
        var available = emptyList<InstalledApp>()
        var ready = false
        var selecting = false
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.apps_picker_title).setView(form).setNegativeButton(R.string.browser_cancel, null).create()
        var loadingJob: Job? = null
        dialog.setOnDismissListener { pickerOpen = false; loadingJob?.cancel() }

        fun filter() {
            if (!ready) return
            list.removeAllViews()
            val query = search.text?.toString()?.trim().orEmpty()
            val results = available.filter { it.label.contains(query, true) || it.packageName.contains(query, true) }
            state.isVisible = results.isEmpty()
            state.setText(if (available.isEmpty()) R.string.apps_picker_empty else R.string.apps_picker_no_results)
            results.forEach { app ->
                val row = layoutInflater.inflate(R.layout.item_app_choice, list, false)
                row.findViewById<TextView>(R.id.choice_label).text = app.label
                row.findViewById<TextView>(R.id.choice_package).text = app.packageName
                val button = row.findViewById<MaterialButton>(R.id.choice_add)
                button.contentDescription = getString(R.string.shortcut_add_description, app.label)
                button.isEnabled = !selecting
                button.setOnClickListener {
                    if (!selecting) {
                        selecting = true
                        saving = true
                        dialog.setCancelable(false)
                        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).isEnabled = false
                        filter()
                        lifecycleScope.launch {
                            try {
                                repository.saveShortcut(app.label, app.packageName, app.activityName)
                                dialog.dismiss()
                                WorkspaceUi.message(root, getString(R.string.shortcut_added))
                            } catch (error: Exception) {
                                if (error is CancellationException) throw error
                                WorkspaceUi.message(root, getString(R.string.workspace_operation_error))
                                selecting = false
                                dialog.setCancelable(true)
                                dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                                filter()
                            } finally {
                                saving = false
                                render()
                            }
                        }
                    }
                }
                list.addView(row)
            }
        }
        search.doAfterTextChanged { filter() }
        dialog.show()
        loadingJob = lifecycleScope.launch {
            try {
                available = withContext(Dispatchers.IO) {
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    packageManager.queryIntentActivities(intent, 0).mapNotNull { result ->
                        val info = result.activityInfo
                        if (!info.exported || !info.enabled || !info.applicationInfo.enabled || info.packageName == packageName) null
                        else InstalledApp(result.loadLabel(packageManager).toString().take(120).ifBlank { info.packageName }, info.packageName, info.name)
                    }.distinctBy { it.packageName to it.activityName }.sortedBy { it.label.lowercase() }
                }
                ready = true
                progress.isVisible = false
                filter()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                progress.isVisible = false
                state.isVisible = true
                state.setText(R.string.apps_picker_error)
            }
        }
    }
}
