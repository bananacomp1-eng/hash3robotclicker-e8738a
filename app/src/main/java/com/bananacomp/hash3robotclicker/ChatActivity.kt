package com.bananacomp.hash3robotclicker

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class ChatActivity : AppCompatActivity() {
    private lateinit var repository: Hash3Repository
    private lateinit var root: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private lateinit var progress: View
    private lateinit var filterGroup: ChipGroup
    private lateinit var chipPending: Chip
    private lateinit var inputText: TextInputEditText
    private lateinit var btnSend: MaterialButton

    private var tasks = emptyList<TaskWithDetails>()
    private var allQuestions = emptyList<WorkerQuestionEntity>()
    private var displayedQuestions = emptyList<WorkerQuestionEntity>()
    private var activeFilter = FilterMode.PENDING
    private var observation: Job? = null
    private var isBusy = false
    private val adapter = ChatMessageAdapter()

    enum class FilterMode { ALL, PENDING, RESOLVED }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)
        repository = Hash3Repository.get(this)
        root = findViewById(R.id.chat_root)
        toolbar = findViewById(R.id.chat_toolbar)
        recyclerView = findViewById(R.id.chat_recycler)
        emptyView = findViewById(R.id.chat_empty_view)
        progress = findViewById(R.id.chat_progress)
        filterGroup = findViewById(R.id.chat_filter_group)
        chipPending = findViewById(R.id.chip_filter_pending)
        inputText = findViewById(R.id.chat_input_text)
        btnSend = findViewById(R.id.chat_btn_send)

        WorkspaceUi.insets(root)
        toolbar.setNavigationOnClickListener { finish() }

        recyclerView.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        recyclerView.adapter = adapter

        filterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            activeFilter = when {
                checkedIds.contains(R.id.chip_filter_all) -> FilterMode.ALL
                checkedIds.contains(R.id.chip_filter_resolved) -> FilterMode.RESOLVED
                else -> FilterMode.PENDING
            }
            applyFilter()
        }

        btnSend.setOnClickListener { handleQuickInstruction() }
        inputText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                handleQuickInstruction()
                true
            } else false
        }

        observeData()
    }

    private fun observeData() {
        observation?.cancel()
        progress.isVisible = true
        observation = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    combine(repository.questions, repository.tasks) { q, t -> Pair(q, t) }
                        .collect { (questions, taskList) ->
                            allQuestions = questions
                            tasks = taskList
                            progress.isVisible = false
                            updateFilterCounts()
                            applyFilter()
                        }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    progress.isVisible = false
                    WorkspaceUi.message(root, getString(R.string.workspace_load_error))
                }
            }
        }
    }

    private fun updateFilterCounts() {
        val pendingCount = allQuestions.count { it.resolvedAt == null }
        chipPending.text = getString(R.string.chat_filter_pending, pendingCount)
    }

    private fun applyFilter() {
        displayedQuestions = when (activeFilter) {
            FilterMode.ALL -> allQuestions
            FilterMode.PENDING -> allQuestions.filter { it.resolvedAt == null }
            FilterMode.RESOLVED -> allQuestions.filter { it.resolvedAt != null }
        }.sortedBy { it.createdAt }

        adapter.submitList(displayedQuestions)
        emptyView.isVisible = displayedQuestions.isEmpty()
        if (displayedQuestions.isNotEmpty()) {
            recyclerView.scrollToPosition(displayedQuestions.size - 1)
        }
    }

    private fun handleQuickInstruction() {
        val text = inputText.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        // The user is providing instructions or acknowledgment note
        val oldestPending = allQuestions.firstOrNull { it.resolvedAt == null }
        if (oldestPending != null) {
            inputText.setText("")
            acknowledgeQuestion(oldestPending.id)
        } else {
            WorkspaceUi.message(root, getString(R.string.dashboard_no_questions))
        }
    }

    private fun acknowledgeQuestion(questionId: String) {
        if (isBusy) return
        isBusy = true
        lifecycleScope.launch {
            try {
                repository.acknowledgeQuestion(questionId)
                WorkspaceUi.message(root, getString(R.string.chat_prompt_acknowledged))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                WorkspaceUi.message(root, e.message ?: getString(R.string.workspace_operation_error))
            } finally {
                isBusy = false
            }
        }
    }

    private fun resumeTask(taskId: String) {
        if (isBusy) return
        isBusy = true
        lifecycleScope.launch {
            try {
                repository.resumeTask(taskId)
                WorkspaceUi.message(root, getString(R.string.chat_task_resumed))
                // Offer to dispatch if service is running
                Hash3WorkerService.instance?.requestRun()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                WorkspaceUi.message(root, e.message ?: getString(R.string.workspace_operation_error))
            } finally {
                isBusy = false
            }
        }
    }

    private fun cancelTask(taskId: String) {
        if (isBusy) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.worker_stop)
            .setMessage(R.string.worker_stop_body)
            .setNegativeButton(R.string.browser_cancel, null)
            .setPositiveButton(R.string.worker_stop) { _, _ ->
                lifecycleScope.launch {
                    try {
                        repository.cancelTask(taskId)
                        WorkspaceUi.message(root, getString(R.string.chat_task_stopped))
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        WorkspaceUi.message(root, getString(R.string.workspace_operation_error))
                    }
                }
            }
            .show()
    }

    private fun openDestination(task: TaskEntity) {
        lifecycleScope.launch {
            try {
                when (task.targetKind) {
                    TaskTargetKind.BROWSER_PROFILE -> {
                        startActivity(
                            Intent(this@ChatActivity, BrowserWorkspaceActivity::class.java)
                                .putExtra(BrowserWorkspaceActivity.EXTRA_PROFILE_ID, task.profileId)
                        )
                    }
                    TaskTargetKind.ANDROID_APP -> {
                        val shortcut = task.shortcutId?.let { repository.getShortcut(it) }
                        if (shortcut != null) {
                            WorkspaceUi.launch(this@ChatActivity, root, shortcut)
                        } else {
                            WorkspaceUi.message(root, getString(R.string.chat_target_not_found))
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                WorkspaceUi.message(root, getString(R.string.chat_target_not_found))
            }
        }
    }

    inner class ChatMessageAdapter : RecyclerView.Adapter<ChatMessageViewHolder>() {
        private var items = emptyList<WorkerQuestionEntity>()

        fun submitList(newItems: List<WorkerQuestionEntity>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChatMessageViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_chat_message, parent, false)
            return ChatMessageViewHolder(view)
        }

        override fun onBindViewHolder(holder: ChatMessageViewHolder, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size
    }

    inner class ChatMessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val taskLabel: TextView = itemView.findViewById(R.id.chat_item_task_label)
        private val time: TextView = itemView.findViewById(R.id.chat_item_time)
        private val reasonBadge: TextView = itemView.findViewById(R.id.chat_item_reason_badge)
        private val promptText: TextView = itemView.findViewById(R.id.chat_item_prompt_text)
        private val statusText: TextView = itemView.findViewById(R.id.chat_item_status_text)
        private val actionBar: LinearLayout = itemView.findViewById(R.id.chat_item_action_bar)
        private val btnOpen: MaterialButton = itemView.findViewById(R.id.chat_item_btn_open)
        private val btnAck: MaterialButton = itemView.findViewById(R.id.chat_item_btn_ack)
        private val taskControlBar: LinearLayout = itemView.findViewById(R.id.chat_item_task_control_bar)
        private val btnResume: MaterialButton = itemView.findViewById(R.id.chat_item_btn_resume)
        private val btnCancel: MaterialButton = itemView.findViewById(R.id.chat_item_btn_cancel)

        private val dateFormat = DateFormat.getTimeInstance(DateFormat.SHORT)

        fun bind(question: WorkerQuestionEntity) {
            val matchedTaskWithDetails = tasks.firstOrNull { it.task.id == question.taskId }
            val task = matchedTaskWithDetails?.task

            taskLabel.text = task?.let { "${it.title} (${it.targetLabel})" } ?: question.taskId
            time.text = dateFormat.format(Date(question.createdAt))
            promptText.text = question.prompt

            reasonBadge.text = when (question.reason) {
                PauseReason.SECURITY_CHECK -> getString(R.string.chat_reason_security)
                PauseReason.MANUAL_INPUT -> getString(R.string.chat_reason_manual)
                PauseReason.USER_PAUSE -> getString(R.string.chat_reason_user)
                PauseReason.SERVICE_INTERRUPTED -> getString(R.string.chat_reason_interrupted)
                PauseReason.TARGET_UNAVAILABLE -> getString(R.string.chat_reason_target)
            }

            val isResolved = question.resolvedAt != null
            if (isResolved) {
                statusText.text = if (question.resolution == QuestionResolution.COMPLETED)
                    getString(R.string.chat_status_completed) else getString(R.string.chat_status_dismissed)
                statusText.setTextColor(ContextCompat.getColor(this@ChatActivity, R.color.success))
                actionBar.isVisible = false

                val canResume = task?.state == TaskState.AWAITING_INPUT &&
                        matchedTaskWithDetails.unansweredQuestions.isEmpty()
                taskControlBar.isVisible = canResume
                btnResume.setOnClickListener { resumeTask(question.taskId) }
                btnCancel.setOnClickListener { cancelTask(question.taskId) }
            } else {
                statusText.text = getString(R.string.chat_status_pending)
                statusText.setTextColor(ContextCompat.getColor(this@ChatActivity, R.color.paused))
                actionBar.isVisible = true
                taskControlBar.isVisible = false

                btnOpen.setOnClickListener { task?.let { openDestination(it) } }
                btnAck.setOnClickListener { acknowledgeQuestion(question.id) }
            }
        }
    }
}
