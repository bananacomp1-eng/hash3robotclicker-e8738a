package com.bananacomp.hash3robotclicker

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var repository: Hash3Repository
    private lateinit var root: View
    private lateinit var content: LinearLayout
    private var destination = R.id.navigation_home
    private var profiles = emptyList<BrowserProfileEntity>()
    private var shortcuts = emptyList<AppShortcutEntity>()
    private var tasks = emptyList<TaskWithDetails>()
    private var loaded = false
    private var loadFailed = false
    private var observation: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        repository = Hash3Repository.get(this)
        root = findViewById(R.id.root)
        content = findViewById(R.id.dashboard_content)
        WorkspaceUi.insets(root)
        findViewById<View>(R.id.dashboard_retry).setOnClickListener { observeDashboard() }
        val navigation = findViewById<BottomNavigationView>(R.id.bottom_navigation)
        navigation.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.navigation_browser -> {
                    startActivity(Intent(this, BrowserWorkspaceActivity::class.java))
                    false
                }
                R.id.navigation_apps -> {
                    startActivity(Intent(this, AppsWorkspaceActivity::class.java))
                    false
                }
                R.id.navigation_chat -> {
                    startActivity(Intent(this, ChatActivity::class.java))
                    false
                }
                else -> {
                    destination = item.itemId
                    render()
                    true
                }
            }
        }
        destination = R.id.navigation_home
        observeDashboard()
    }

    private fun observeDashboard() {
        observation?.cancel()
        loadFailed = false
        loaded = false
        render()
        observation = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    combine(repository.profiles, repository.shortcuts, repository.tasks) { p, a, t -> Triple(p, a, t) }.collect { data ->
                        profiles = data.first
                        shortcuts = data.second
                        tasks = data.third
                        loaded = true
                        loadFailed = false
                        render()
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    loadFailed = true
                    render()
                }
            }
        }
    }

    private fun heading(text: String) {
        content.addView(TextView(this).apply {
            this.text = text
            setTextAppearance(R.style.TextAppearance_Hash3_Title)
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            setPadding(0, dp(24), 0, 0)
        })
    }

    private fun note(text: String) {
        content.addView(TextView(this).apply {
            this.text = text
            setTextAppearance(R.style.TextAppearance_Hash3_Body)
            setPadding(0, dp(12), 0, dp(12))
        })
    }

    private fun quickActionButtons() {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val workerBtn = MaterialButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginEnd = dp(8) }
            setText(R.string.worker_open)
            setIconResource(R.drawable.ic_robot)
            setOnClickListener { openWorker(false) }
        }
        val chatBtn = MaterialButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginStart = dp(8) }
            setText(R.string.worker_open_chat)
            setIconResource(R.drawable.ic_chat)
            setOnClickListener { openWorker(true) }
        }
        row.addView(workerBtn)
        row.addView(chatBtn)
        content.addView(row)
    }

    private fun render() {
        if (!::content.isInitialized) return
        findViewById<TextView>(R.id.section_title).setText(R.string.home_title)
        findViewById<TextView>(R.id.section_subtitle).setText(R.string.dashboard_intro)
        findViewById<View>(R.id.dashboard_loading).isVisible = !loaded && !loadFailed
        findViewById<View>(R.id.dashboard_error).isVisible = loadFailed
        content.removeAllViews()
        if (!loaded || loadFailed) return

        quickActionButtons()
        note(getString(R.string.dashboard_summary, profiles.size, shortcuts.size, tasks.count { it.task.state == TaskState.RUNNING }))

        val pendingQuestions = tasks.flatMap { detail -> detail.unansweredQuestions.map { detail.task to it } }
        if (pendingQuestions.isNotEmpty()) {
            heading(getString(R.string.chat_title))
            pendingQuestions.forEach { (task, question) ->
                WorkspaceUi.card(
                    this,
                    content,
                    task.title,
                    question.prompt,
                    getString(R.string.workspace_needs_review),
                    R.drawable.ic_chat,
                    getString(R.string.worker_review)
                ) { openWorker(true, task.id) }
            }
        }

        heading(getString(R.string.dashboard_tasks))
        if (tasks.isEmpty()) note(getString(R.string.dashboard_tasks_empty))
        tasks.forEach { detail ->
            val task = detail.task
            val card = WorkspaceUi.card(
                this,
                content,
                task.title,
                getString(R.string.dashboard_task_body, task.targetLabel, detail.completedSteps, detail.steps.size),
                task.state.name.replace('_', ' '),
                R.drawable.ic_robot,
                getString(R.string.workspace_details)
            ) { openWorker(false, task.id) }
            val color = when (task.state) {
                TaskState.SUCCEEDED -> R.color.success
                TaskState.FAILED -> R.color.error
                TaskState.AWAITING_INPUT -> R.color.paused
                else -> R.color.primary
            }
            card.findViewById<TextView>(R.id.workspace_card_status).setTextColor(ContextCompat.getColor(this, color))
        }

        heading(getString(R.string.profile_library_title))
        if (profiles.isEmpty()) note(getString(R.string.dashboard_profiles_empty))
        profiles.forEach { profile ->
            WorkspaceUi.card(
                this,
                content,
                profile.name,
                profile.homeUrl,
                getString(R.string.workspace_saved_profile),
                R.drawable.ic_browser,
                getString(R.string.browser_open)
            ) {
                startActivity(Intent(this, BrowserWorkspaceActivity::class.java).putExtra(BrowserWorkspaceActivity.EXTRA_PROFILE_ID, profile.id))
            }
        }

        heading(getString(R.string.apps_title))
        if (shortcuts.isEmpty()) note(getString(R.string.dashboard_apps_empty))
        shortcuts.forEach { shortcut ->
            WorkspaceUi.card(
                this,
                content,
                shortcut.label,
                shortcut.packageName,
                getString(R.string.workspace_shortcut_status),
                R.drawable.ic_apps,
                getString(R.string.browser_open)
            ) { WorkspaceUi.launch(this, root, shortcut) }
        }

        heading(getString(R.string.safety_title))
        note(getString(R.string.workspace_scope_note))
    }

    private fun openWorker(chat: Boolean, taskId: String? = null) {
        if (chat) {
            startActivity(Intent(this, ChatActivity::class.java))
        } else {
            startActivity(Intent(this, WorkerActivity::class.java).putExtra(WorkerActivity.EXTRA_CHAT, false).putExtra(WorkerActivity.EXTRA_TASK_ID, taskId))
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("destination", destination)
        super.onSaveInstanceState(outState)
    }
}
