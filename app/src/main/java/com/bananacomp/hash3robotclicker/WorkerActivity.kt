package com.bananacomp.hash3robotclicker

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class WorkerActivity : AppCompatActivity() {
    private lateinit var repository: Hash3Repository
    private lateinit var root: View
    private lateinit var cards: LinearLayout
    private lateinit var target: Spinner
    private lateinit var action: Spinner
    private lateinit var stepList: LinearLayout
    private var profiles = emptyList<BrowserProfileEntity>()
    private var shortcuts = emptyList<AppShortcutEntity>()
    private var tasks = emptyList<TaskWithDetails>()
    private var targets = emptyList<LocalTaskTarget>()
    private val specifications = ArrayList<StepSpecification>()
    private var chat = false
    private var saving = false
    private var observation: Job? = null
    private var pendingDetail: String? = null
    private val notificationConsent = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        WorkspaceUi.message(root, getString(if (allowed) R.string.worker_notifications_allowed else R.string.worker_notifications_denied))
    }
    private val unlock = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) startWorker() else WorkspaceUi.message(root, getString(R.string.worker_unlock_cancelled))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_worker)
        repository = Hash3Repository.get(this)
        root = findViewById(R.id.worker_root)
        cards = findViewById(R.id.worker_cards)
        target = findViewById(R.id.task_target)
        action = findViewById(R.id.step_action)
        stepList = findViewById(R.id.task_steps_list)
        chat = intent.getBooleanExtra(EXTRA_CHAT, false)
        pendingDetail = intent.getStringExtra(EXTRA_TASK_ID)
        WorkspaceUi.insets(root)
        findViewById<MaterialToolbar>(R.id.worker_toolbar).apply {
            setTitle(if (chat) R.string.chat_title else R.string.worker_title)
            setNavigationOnClickListener { finish() }
        }
        findViewById<View>(R.id.worker_form).isVisible = !chat
        findViewById<TextView>(R.id.worker_intro).setText(if (chat) R.string.worker_chat_intro else R.string.worker_intro)
        action.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, resources.getStringArray(R.array.worker_actions))
        findViewById<View>(R.id.step_add).setOnClickListener { addStep() }
        findViewById<View>(R.id.step_clear).setOnClickListener { specifications.clear(); renderSteps() }
        findViewById<View>(R.id.task_save).setOnClickListener { saveDraft() }
        findViewById<View>(R.id.worker_setup).setOnClickListener { setup() }
        findViewById<View>(R.id.worker_run).setOnClickListener { requestStart() }
        findViewById<View>(R.id.worker_notifications).setOnClickListener { notificationSetup() }
        findViewById<View>(R.id.worker_retry).setOnClickListener { observe() }
        savedInstanceState?.getStringArrayList("steps")?.forEach { encoded ->
            runCatching {
                val parts = encoded.split('|', limit = 3)
                specifications.add(StepSpecification(StepAction.valueOf(parts[0]), parts[2], parts[1].toLong()))
            }
        }
        renderSteps()
        observe()
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) updateServiceStatus()
    }

    private fun updateServiceStatus() {
        findViewById<TextView>(R.id.worker_service_status).setText(if (Hash3WorkerService.instance != null) R.string.worker_connected else R.string.worker_disconnected)
    }

    private fun observe() {
        observation?.cancel()
        findViewById<View>(R.id.worker_loading).isVisible = true
        findViewById<View>(R.id.worker_error).isVisible = false
        observation = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    combine(repository.profiles, repository.shortcuts, repository.tasks) { p, a, t -> Triple(p, a, t) }.collect { data ->
                        val previous = targets.getOrNull(target.selectedItemPosition)
                        profiles = data.first
                        shortcuts = data.second
                        tasks = data.third
                        targets = profiles.map { LocalTaskTarget.BrowserProfile(it.id) } + shortcuts.map { LocalTaskTarget.AndroidApp(it.id) }
                        val names = profiles.map { getString(R.string.worker_profile_target, it.name) } + shortcuts.map { getString(R.string.worker_app_target, it.label) }
                        target.adapter = ArrayAdapter(this@WorkerActivity, android.R.layout.simple_spinner_dropdown_item, if (names.isEmpty()) listOf(getString(R.string.worker_no_targets)) else names)
                        val index = targets.indexOf(previous)
                        if (index >= 0) target.setSelection(index)
                        findViewById<View>(R.id.worker_loading).isVisible = false
                        render()
                        pendingDetail?.let { id ->
                            pendingDetail = null
                            tasks.firstOrNull { it.task.id == id }?.let { showTask(it) }
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    findViewById<View>(R.id.worker_loading).isVisible = false
                    findViewById<View>(R.id.worker_error).isVisible = true
                }
            }
        }
    }

    private fun addStep() {
        val selected = StepAction.values().getOrNull(action.selectedItemPosition) ?: return
        val label = findViewById<TextInputEditText>(R.id.step_label).text?.toString()?.trim().orEmpty()
        val millis = findViewById<TextInputEditText>(R.id.step_wait).text?.toString()?.toLongOrNull() ?: 1000L
        val valid = when (selected) {
            StepAction.CLICK_LABEL -> label.length in 1..200
            StepAction.MANUAL_INPUT -> label.length in 1..500
            StepAction.WAIT -> millis in 100..60000
            else -> true
        }
        if (!valid || specifications.size >= Hash3Repository.MAX_STEPS) {
            WorkspaceUi.message(root, getString(R.string.worker_invalid_step))
            return
        }
        specifications.add(StepSpecification(selected, if (selected == StepAction.CLICK_LABEL || selected == StepAction.MANUAL_INPUT) label else "", if (selected == StepAction.WAIT) millis else 0))
        findViewById<TextInputEditText>(R.id.step_label).setText("")
        renderSteps()
    }

    private fun renderSteps() {
        stepList.removeAllViews()
        if (specifications.isEmpty()) addText(stepList, getString(R.string.worker_steps_empty))
        specifications.forEachIndexed { index, spec ->
            val name = resources.getStringArray(R.array.worker_actions)[spec.action.ordinal]
            addText(stepList, "${index + 1}. $name${if (spec.label.isBlank()) "" else ": ${spec.label}"}${if (spec.waitMillis == 0L) "" else " · ${spec.waitMillis} ms"}")
        }
    }

    private fun saveDraft() {
        if (saving) return
        val selected = targets.getOrNull(target.selectedItemPosition)
        if (selected == null || specifications.isEmpty()) {
            WorkspaceUi.message(root, getString(R.string.worker_draft_missing))
            return
        }
        val title = findViewById<TextInputEditText>(R.id.task_title).text?.toString().orEmpty()
        val description = findViewById<TextInputEditText>(R.id.task_description).text?.toString().orEmpty()
        val steps = specifications.toList()
        mutate {
            val id = repository.createTask(title, description, selected, steps)
            specifications.clear()
            renderSteps()
            findViewById<TextInputEditText>(R.id.task_title).setText("")
            findViewById<TextInputEditText>(R.id.task_description).setText("")
            WorkspaceUi.message(root, getString(R.string.worker_draft_saved))
            repository.getTask(id)?.let { showTask(it) }
        }
    }

    private fun render() {
        cards.removeAllViews()
        findViewById<View>(R.id.task_save).isEnabled = !saving && targets.isNotEmpty()
        updateServiceStatus()
        if (chat) {
            val questions = tasks.flatMap { detail -> detail.unansweredQuestions.map { detail to it } }
            if (questions.isEmpty()) addText(cards, getString(R.string.dashboard_no_questions))
            questions.forEach { (detail, question) ->
                val card = WorkspaceUi.card(this, cards, detail.task.title, question.prompt, getString(R.string.workspace_needs_review), R.drawable.ic_chat, getString(R.string.worker_review)) { showQuestion(detail, question) }
                card.findViewById<MaterialButton>(R.id.workspace_card_secondary).apply {
                    isVisible = true
                    setText(R.string.worker_stop)
                    isEnabled = !saving
                    setOnClickListener { confirmStop(detail.task.id) }
                }
            }
            tasks.filter { it.task.state == TaskState.AWAITING_INPUT && it.unansweredQuestions.isEmpty() }.forEach { detail ->
                WorkspaceUi.card(this, cards, detail.task.title, getString(R.string.worker_ready_resume), getString(R.string.worker_paused_title), R.drawable.ic_robot, getString(R.string.worker_review)) { showTask(detail) }
            }
        } else {
            if (tasks.isEmpty()) addText(cards, getString(R.string.worker_tasks_empty))
            tasks.forEach { detail ->
                val card = WorkspaceUi.card(this, cards, detail.task.title, getString(R.string.dashboard_task_body, detail.task.targetLabel, detail.completedSteps, detail.steps.size), detail.task.state.name.replace('_', ' '), R.drawable.ic_robot, getString(R.string.worker_review)) { showTask(detail) }
                card.findViewById<MaterialButton>(R.id.workspace_card_secondary).apply {
                    isVisible = true
                    val active = detail.task.state in listOf(TaskState.QUEUED, TaskState.RUNNING, TaskState.AWAITING_INPUT)
                    setText(if (active) R.string.worker_stop else R.string.browser_delete)
                    isEnabled = !saving
                    setOnClickListener {
                        if (active) confirmStop(detail.task.id)
                        else MaterialAlertDialogBuilder(this@WorkerActivity).setTitle(R.string.worker_delete_title).setMessage(R.string.worker_delete_body).setNegativeButton(R.string.browser_cancel, null).setPositiveButton(R.string.browser_delete) { _, _ -> mutate { repository.deleteInactiveTask(detail.task.id) } }.show()
                    }
                }
            }
        }
    }

    private fun showTask(detail: TaskWithDetails) {
        lifecycleScope.launch {
            try {
                val fresh = repository.getTask(detail.task.id) ?: return@launch
                val history = repository.observeHistory(fresh.task.id).first()
                val formatter = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                val text = buildString {
                    append(fresh.task.targetLabel).append("\n\n")
                    append(fresh.task.state.name.replace('_', ' ')).append("\n").append(fresh.task.statusDetail)
                    if (fresh.task.description.isNotBlank()) append("\n\n").append(fresh.task.description)
                    append("\n\n").append(getString(R.string.workspace_steps))
                    fresh.orderedSteps.forEach { step ->
                        append("\n").append(step.position + 1).append(". ").append(resources.getStringArray(R.array.worker_actions)[step.action.ordinal])
                        if (step.label.isNotBlank()) append(": ").append(step.label)
                        if (step.waitMillis > 0) append(" · ").append(step.waitMillis).append(" ms")
                        append(" — ").append(step.state.name.replace('_', ' '))
                    }
                    append("\n\n").append(getString(R.string.worker_execution_note))
                    append("\n\n").append(getString(R.string.workspace_history))
                    history.forEach { append("\n\n").append(formatter.format(Date(it.createdAt))).append("\n").append(it.detail) }
                }
                val scroll = androidx.core.widget.NestedScrollView(this@WorkerActivity)
                val body = TextView(this@WorkerActivity).apply {
                    this.text = text
                    setTextAppearance(R.style.TextAppearance_Hash3_Body)
                    val padding = dp(24)
                    setPadding(padding, padding, padding, padding)
                }
                scroll.addView(body)
                val builder = MaterialAlertDialogBuilder(this@WorkerActivity).setTitle(fresh.task.title).setView(scroll).setNegativeButton(R.string.workspace_close, null)
                when (fresh.task.state) {
                    TaskState.DRAFT -> builder.setPositiveButton(R.string.worker_approve) { _, _ -> confirmApproval(fresh) }
                    TaskState.AWAITING_INPUT -> {
                        if (fresh.unansweredQuestions.isNotEmpty()) builder.setPositiveButton(R.string.worker_question) { _, _ -> showQuestion(fresh, fresh.unansweredQuestions.first()) }
                        else builder.setPositiveButton(R.string.worker_resume) { _, _ -> confirmResume(fresh.task.id) }
                    }
                    TaskState.RUNNING -> builder.setPositiveButton(R.string.worker_pause) { _, _ -> mutate { repository.pauseTask(fresh.task.id, PauseReason.USER_PAUSE, getString(R.string.worker_user_pause_prompt)) } }
                    TaskState.QUEUED -> builder.setPositiveButton(R.string.worker_run_next) { _, _ -> requestStart() }
                    else -> Unit
                }
                builder.show()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                WorkspaceUi.message(root, getString(R.string.workspace_load_error))
            }
        }
    }

    private fun confirmApproval(detail: TaskWithDetails) {
        MaterialAlertDialogBuilder(this).setTitle(R.string.worker_approval_title).setMessage(R.string.worker_approval_body)
            .setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.worker_approve) { _, _ -> mutate { repository.approveTask(detail.task.id) } }.show()
    }

    private fun showQuestion(detail: TaskWithDetails, question: WorkerQuestionEntity) {
        MaterialAlertDialogBuilder(this).setTitle(detail.task.title)
            .setMessage(question.prompt + "\n\n" + getString(R.string.worker_acknowledge_note))
            .setNegativeButton(R.string.workspace_close, null)
            .setNeutralButton(R.string.browser_open) { _, _ -> openDestination(detail.task) }
            .setPositiveButton(R.string.worker_acknowledge) { _, _ -> mutate { repository.acknowledgeQuestion(question.id) } }.show()
    }

    private fun openDestination(task: TaskEntity) {
        lifecycleScope.launch {
            try {
                when (task.targetKind) {
                    TaskTargetKind.BROWSER_PROFILE -> startActivity(Intent(this@WorkerActivity, BrowserWorkspaceActivity::class.java).putExtra(BrowserWorkspaceActivity.EXTRA_PROFILE_ID, task.profileId))
                    TaskTargetKind.ANDROID_APP -> task.shortcutId?.let { repository.getShortcut(it) }?.let { WorkspaceUi.launch(this@WorkerActivity, root, it) }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                WorkspaceUi.message(root, getString(R.string.worker_target_prompt))
            }
        }
    }

    private fun confirmResume(id: String) {
        MaterialAlertDialogBuilder(this).setTitle(R.string.worker_resume).setMessage(R.string.worker_resume_body)
            .setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.worker_resume) { _, _ -> mutate { repository.resumeTask(id) } }.show()
    }

    private fun confirmStop(id: String) {
        MaterialAlertDialogBuilder(this).setTitle(R.string.worker_stop).setMessage(R.string.worker_stop_body)
            .setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.worker_stop) { _, _ -> mutate { repository.cancelTask(id) } }.show()
    }

    private fun requestStart() {
        lifecycleScope.launch {
            try {
                if (!repository.settingEnabled(LocalSettingKey.SCREEN_READING_CONSENT) || Hash3WorkerService.instance == null) {
                    setup()
                    return@launch
                }
                if (tasks.none { it.task.state == TaskState.QUEUED }) {
                    WorkspaceUi.message(root, getString(R.string.worker_no_queue))
                    return@launch
                }
                MaterialAlertDialogBuilder(this@WorkerActivity).setTitle(R.string.worker_run_next).setMessage(R.string.worker_start_body)
                    .setNegativeButton(R.string.browser_cancel, null)
                    .setPositiveButton(R.string.worker_start) { _, _ ->
                        lifecycleScope.launch {
                            if (repository.settingEnabled(LocalSettingKey.REQUIRE_DEVICE_UNLOCK)) {
                                val manager = getSystemService(KeyguardManager::class.java)
                                @Suppress("DEPRECATION")
                                val intent = manager.createConfirmDeviceCredentialIntent(getString(R.string.worker_unlock_title), getString(R.string.worker_unlock_body))
                                if (intent == null) WorkspaceUi.message(root, getString(R.string.worker_no_device_lock)) else unlock.launch(intent)
                            } else startWorker()
                        }
                    }.show()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                WorkspaceUi.message(root, getString(R.string.workspace_operation_error))
            }
        }
    }

    private fun startWorker() {
        val accepted = Hash3WorkerService.instance?.requestRun() == true
        WorkspaceUi.message(root, getString(if (accepted) R.string.worker_start_requested else R.string.worker_busy))
    }

    private fun setup() {
        lifecycleScope.launch {
            try {
                val current = repository.settingEnabled(LocalSettingKey.REQUIRE_DEVICE_UNLOCK)
                val options = booleanArrayOf(current)
                MaterialAlertDialogBuilder(this@WorkerActivity).setTitle(R.string.worker_setup_title)
                    .setMessage(R.string.worker_consent_body)
                    .setNegativeButton(R.string.browser_cancel, null)
                    .setNeutralButton(R.string.worker_revoke) { _, _ -> mutate { repository.setSetting(LocalSettingKey.SCREEN_READING_CONSENT, false) } }
                    .setPositiveButton(R.string.worker_consent) { _, _ ->
                        MaterialAlertDialogBuilder(this@WorkerActivity).setTitle(R.string.worker_security_preferences)
                            .setMultiChoiceItems(arrayOf(getString(R.string.worker_require_unlock)), options) { _, which, checked -> options[which] = checked }
                            .setNegativeButton(R.string.browser_cancel, null)
                            .setPositiveButton(R.string.worker_open_settings) { _, _ ->
                                mutate {
                                    if (options[0] && !getSystemService(KeyguardManager::class.java).isDeviceSecure) {
                                        WorkspaceUi.message(root, getString(R.string.worker_no_device_lock))
                                        return@mutate
                                    }
                                    repository.setSetting(LocalSettingKey.REQUIRE_DEVICE_UNLOCK, options[0])
                                    repository.setSetting(LocalSettingKey.SCREEN_READING_CONSENT, true)
                                    repository.setSetting(LocalSettingKey.ONBOARDING_COMPLETE, true)
                                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                }
                            }.show()
                    }.show()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                WorkspaceUi.message(root, getString(R.string.workspace_operation_error))
            }
        }
    }

    private fun notificationSetup() {
        MaterialAlertDialogBuilder(this).setTitle(R.string.worker_notifications).setMessage(R.string.worker_notifications_body)
            .setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.worker_continue) { _, _ ->
                WorkerNotifications.prepare(this)
                if (Build.VERSION.SDK_INT >= 33) notificationConsent.launch(Manifest.permission.POST_NOTIFICATIONS)
                else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }.show()
    }

    private fun mutate(block: suspend () -> Unit) {
        if (saving) return
        saving = true
        render()
        lifecycleScope.launch {
            try {
                block()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                WorkspaceUi.message(root, if (error is IllegalArgumentException || error is IllegalStateException) error.message ?: getString(R.string.workspace_operation_error) else getString(R.string.workspace_operation_error))
            } finally {
                saving = false
                if (!isFinishing && !isDestroyed) render()
            }
        }
    }

    private fun addText(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            setTextAppearance(R.style.TextAppearance_Hash3_Body)
            setPadding(0, dp(12), 0, dp(12))
        })
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putStringArrayList("steps", ArrayList(specifications.map { "${it.action.name}|${it.waitMillis}|${it.label}" }))
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_CHAT = "worker_chat"
        const val EXTRA_TASK_ID = "worker_task_id"
    }
}
