package com.bananacomp.hash3robotclicker

import android.content.Context
import androidx.room.withTransaction
import java.net.URI
import java.util.UUID

/**
 * All mutations are transactional. No endpoint, AI integration, cloning mechanism or
 * WebView capability is implied by a saved record. Callers must check device support
 * before opening a browser storageKey and must obtain approval before executing steps.
 */
class Hash3Repository(private val database: Hash3Database) {
    private val dao = database.dao()

    val profiles = dao.observeProfiles()
    val shortcuts = dao.observeShortcuts()
    val tasks = dao.observeTasks()
    val questions = dao.observeQuestions()
    val settings = dao.observeSettings()

    fun observeTask(id: String) = dao.observeTask(id)
    fun observeHistory(taskId: String) = dao.observeHistory(taskId)
    suspend fun getProfile(id: String) = dao.profile(id)
    suspend fun getShortcut(id: String) = dao.shortcut(id)
    suspend fun getTask(id: String) = dao.taskDetails(id)
    suspend fun settingEnabled(key: LocalSettingKey): Boolean = dao.setting(key)?.enabled == true

    suspend fun setSetting(key: LocalSettingKey, enabled: Boolean) {
        dao.putSetting(LocalSettingEntity(key, enabled, now()))
    }

    suspend fun createProfile(name: String, homeUrl: String): String = database.withTransaction {
        require(dao.profileCount() < MAX_PROFILES) { "At most 60 saved browser profiles are supported. Remove an unused profile first." }
        val id = newId()
        val time = now()
        dao.insertProfile(BrowserProfileEntity(id, bounded(name, 80, "Profile name"), safeHttpsUrl(homeUrl), "hash3_${id.replace("-", "")}", time, time))
        id
    }

    suspend fun updateProfile(id: String, name: String, homeUrl: String) = database.withTransaction {
        val profile = requireNotNull(dao.profile(id)) { "Profile no longer exists." }
        dao.updateProfile(profile.copy(name = bounded(name, 80, "Profile name"), homeUrl = safeHttpsUrl(homeUrl), updatedAt = now()))
    }

    suspend fun saveShortcut(label: String, packageName: String, activityName: String): String = database.withTransaction {
        val cleanLabel = bounded(label, 120, "App label")
        val cleanPackage = bounded(packageName, 255, "Package name")
        val cleanActivity = bounded(activityName, 512, "Activity name")
        require(cleanPackage.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "Invalid Android package name." }
        val existing = dao.findShortcut(cleanPackage, cleanActivity)
        require(existing?.archived == false || dao.activeShortcutCount() < MAX_SHORTCUTS) { "At most 100 active app shortcuts are supported." }
        if (existing != null) {
            dao.updateShortcut(existing.copy(label = cleanLabel, archived = false))
            existing.id
        } else {
            val id = newId()
            dao.insertShortcut(AppShortcutEntity(id, cleanLabel, cleanPackage, cleanActivity, now()))
            id
        }
    }

    /** Archiving preserves referenced history; queued tasks cannot start an archived target. */
    suspend fun archiveProfile(id: String) = database.withTransaction {
        val profile = requireNotNull(dao.profile(id)) { "Profile no longer exists." }
        requireNoActiveTargetTask(profileId = id)
        dao.updateProfile(profile.copy(archived = true, updatedAt = now()))
    }

    suspend fun archiveShortcut(id: String) = database.withTransaction {
        val shortcut = requireNotNull(dao.shortcut(id)) { "Shortcut no longer exists." }
        requireNoActiveTargetTask(shortcutId = id)
        dao.updateShortcut(shortcut.copy(archived = true))
    }

    /** The browser UI must also remove the corresponding WebView profile storage. */
    suspend fun deleteUnreferencedProfile(id: String) = database.withTransaction {
        require(dao.profileReferences(id) == 0) { "Remove this profile's saved tasks before deleting it." }
        dao.deleteProfile(id)
    }

    suspend fun deleteUnreferencedShortcut(id: String) = database.withTransaction {
        require(dao.shortcutReferences(id) == 0) { "Remove this shortcut's saved tasks before deleting it." }
        dao.deleteShortcut(id)
    }

    suspend fun createTask(title: String, description: String, target: LocalTaskTarget, specifications: List<StepSpecification>): String = database.withTransaction {
        require(specifications.size in 1..MAX_STEPS) { "A task must contain between 1 and 100 explicit steps." }
        val taskId = newId()
        val time = now()
        val cleanTitle = bounded(title, 120, "Task title")
        val cleanDescription = description.trim()
        require(cleanDescription.length <= 2000) { "Keep the task description within 2000 characters and do not include secrets." }
        val task = when (target) {
            is LocalTaskTarget.BrowserProfile -> {
                val profile = requireNotNull(dao.profile(target.id)) { "Select an existing browser profile." }
                require(!profile.archived) { "This browser profile is archived." }
                TaskEntity(taskId, cleanTitle, cleanDescription, TaskTargetKind.BROWSER_PROFILE, profile.id, null, profile.name, createdAt = time, updatedAt = time)
            }
            is LocalTaskTarget.AndroidApp -> {
                val shortcut = requireNotNull(dao.shortcut(target.id)) { "Select an existing app shortcut." }
                require(!shortcut.archived) { "This app shortcut is archived." }
                TaskEntity(taskId, cleanTitle, cleanDescription, TaskTargetKind.ANDROID_APP, null, shortcut.id, shortcut.label, createdAt = time, updatedAt = time)
            }
        }
        val steps = specifications.mapIndexed { position, spec ->
            val label = spec.label.trim()
            when (spec.action) {
                StepAction.CLICK_LABEL -> {
                    bounded(label, 200, "Exact visible label")
                    require(spec.waitMillis == 0L) { "Click steps cannot contain a wait duration." }
                }
                StepAction.MANUAL_INPUT -> {
                    bounded(label, 500, "Manual instruction")
                    require(spec.waitMillis == 0L) { "Manual steps cannot contain a wait duration." }
                }
                StepAction.WAIT -> {
                    require(spec.waitMillis in 100L..60_000L) { "Wait duration must be between 100 ms and 60 seconds." }
                    require(label.isEmpty()) { "Wait steps do not accept labels." }
                }
                else -> require(label.isEmpty() && spec.waitMillis == 0L) { "Navigation steps do not accept labels or wait durations." }
            }
            TaskStepEntity(newId(), taskId, position, spec.action, label, spec.waitMillis)
        }
        dao.insertTask(task)
        dao.insertSteps(steps)
        history(taskId, HistoryKind.CREATED, "Draft saved; descriptions are not executable plans.")
        taskId
    }

    /** Approval authorizes only the saved immutable structured sequence, not arbitrary instructions. */
    suspend fun approveTask(taskId: String) = database.withTransaction {
        val task = requireTask(taskId)
        require(task.state == TaskState.DRAFT) { "Only a draft can be approved." }
        require(targetAvailable(task)) { "The selected target is unavailable or archived." }
        require(dao.steps(taskId).isNotEmpty()) { "Add explicit steps before approval." }
        val time = now()
        dao.updateTask(task.copy(state = TaskState.QUEUED, approvedAt = time, updatedAt = time, statusDetail = "Approved; waiting for the visible-screen worker."))
        history(taskId, HistoryKind.APPROVED, "User approved the saved structured actions.")
    }

    /** Called by the service only after enablement and consent checks. At most one task runs. */
    suspend fun claimNextTask(): TaskWithDetails? = database.withTransaction {
        if (dao.runningTasks().isNotEmpty()) return@withTransaction null
        val task = dao.nextQueuedTask() ?: return@withTransaction null
        if (!targetAvailable(task)) {
            failInternal(task, "The selected app shortcut or browser profile is unavailable.")
            return@withTransaction null
        }
        check(task.approvedAt != null) { "Unapproved task cannot execute." }
        val time = now()
        dao.updateTask(task.copy(state = TaskState.RUNNING, startedAt = task.startedAt ?: time, updatedAt = time, statusDetail = "Starting the approved visible-screen task."))
        history(task.id, HistoryKind.STARTED, "Sequential worker claimed this task.")
        dao.taskDetails(task.id)
    }

    /** The caller must still verify foreground package, screen safety and the exact action. */
    suspend fun beginNextStep(taskId: String): TaskStepEntity? = database.withTransaction {
        val task = requireTask(taskId)
        require(task.state == TaskState.RUNNING) { "This task is not running." }
        val steps = dao.steps(taskId)
        require(steps.none { it.state == StepState.RUNNING || it.state == StepState.AWAITING_INPUT }) { "Resolve the active step before starting another." }
        require(dao.openQuestions(taskId).isEmpty()) { "Resolve manual-input requests first." }
        val step = steps.firstOrNull { it.state == StepState.PENDING }
        if (step == null) {
            require(steps.all { it.state == StepState.SUCCEEDED }) { "The task contains incomplete steps." }
            completeInternal(task)
            return@withTransaction null
        }
        val started = step.copy(state = StepState.RUNNING, startedAt = now(), statusDetail = "Approved step started.")
        dao.updateStep(started)
        dao.updateTask(task.copy(updatedAt = now(), statusDetail = "Running step ${step.position + 1} of ${steps.size}."))
        history(taskId, HistoryKind.STEP_STARTED, "Started ${step.action.name}.", step.id)
        started
    }

    /** Persist success only after the caller observes the real action result. */
    suspend fun completeStep(taskId: String, stepId: String) = database.withTransaction {
        val task = requireTask(taskId)
        require(task.state == TaskState.RUNNING) { "Paused or stopped tasks cannot complete an action." }
        val step = requireNotNull(dao.step(stepId)) { "Step no longer exists." }
        require(step.taskId == taskId && step.state == StepState.RUNNING) { "This is not the active step." }
        require(step.action != StepAction.MANUAL_INPUT) { "Manual steps require a user acknowledgement." }
        dao.updateStep(step.copy(state = StepState.SUCCEEDED, finishedAt = now(), statusDetail = "Action result confirmed by the worker."))
        history(taskId, HistoryKind.STEP_COMPLETED, "Action result confirmed.", step.id)
        if (dao.steps(taskId).all { it.state == StepState.SUCCEEDED }) completeInternal(task)
        else dao.updateTask(task.copy(updatedAt = now(), statusDetail = "Step completed; next approved step is pending."))
    }

    /** Supply a sanitized prompt; account secrets must be entered in the destination UI. */
    suspend fun pauseTask(taskId: String, reason: PauseReason, prompt: String): String = database.withTransaction {
        val task = requireTask(taskId)
        require(task.state == TaskState.RUNNING || task.state == TaskState.QUEUED) { "Only an active or queued task can pause." }
        pauseInternal(task, reason, bounded(prompt, 1000, "Manual-input request"))
    }

    /**
     * No free-text secret reply is stored. Acknowledgement does not automatically restart
     * the worker. Completing an explicit MANUAL_INPUT step is the only step advanced here.
     */
    suspend fun acknowledgeQuestion(questionId: String) = database.withTransaction {
        val question = requireNotNull(dao.question(questionId)) { "Question no longer exists." }
        require(question.resolvedAt == null) { "This request has already been resolved." }
        val task = requireTask(question.taskId)
        require(task.state == TaskState.AWAITING_INPUT) { "This task is no longer awaiting input." }
        dao.updateQuestion(question.copy(resolvedAt = now(), resolution = QuestionResolution.COMPLETED))
        val step = question.stepId?.let { dao.step(it) }
        if (step != null && step.action == StepAction.MANUAL_INPUT && step.state == StepState.AWAITING_INPUT && question.reason == PauseReason.MANUAL_INPUT) {
            dao.updateStep(step.copy(state = StepState.SUCCEEDED, finishedAt = now(), statusDetail = "User acknowledged completing the manual step."))
            history(task.id, HistoryKind.STEP_COMPLETED, "User acknowledged the manual step.", step.id)
        }
        dao.updateTask(task.copy(updatedAt = now(), statusDetail = "Manual request acknowledged. Review and explicitly resume."))
        history(task.id, HistoryKind.QUESTION_RESOLVED, "User acknowledged the manual request.", question.stepId)
    }

    /** Resumption is a fresh user decision; interrupted clicks are never silently replayed. */
    suspend fun resumeTask(taskId: String) = database.withTransaction {
        val task = requireTask(taskId)
        require(task.state == TaskState.AWAITING_INPUT) { "This task is not paused." }
        require(dao.openQuestions(taskId).isEmpty()) { "Acknowledge all manual-input requests before resuming." }
        require(targetAvailable(task)) { "The selected target is unavailable or archived." }
        val steps = dao.steps(taskId)
        if (steps.all { it.state == StepState.SUCCEEDED }) {
            completeInternal(task)
        } else {
            steps.filter { it.state == StepState.AWAITING_INPUT || it.state == StepState.RUNNING }.forEach {
                dao.updateStep(it.copy(state = StepState.PENDING, startedAt = null, finishedAt = null, statusDetail = "User approved retry after reviewing the destination screen."))
            }
            val time = now()
            dao.updateTask(task.copy(state = TaskState.QUEUED, approvedAt = time, updatedAt = time, statusDetail = "User approved resumption; waiting for worker."))
            history(taskId, HistoryKind.RESUMED, "User explicitly approved resumption and retry of any interrupted step.")
        }
    }

    suspend fun failTask(taskId: String, sanitizedReason: String) = database.withTransaction {
        val task = requireTask(taskId)
        require(!isTerminal(task.state)) { "This task has already ended." }
        failInternal(task, bounded(sanitizedReason, 1000, "Failure reason"))
    }

    suspend fun cancelTask(taskId: String) = database.withTransaction {
        val task = requireTask(taskId)
        if (isTerminal(task.state)) return@withTransaction
        val time = now()
        dao.steps(taskId).filter { it.state != StepState.SUCCEEDED }.forEach {
            dao.updateStep(it.copy(state = StepState.CANCELLED, finishedAt = time, statusDetail = "Cancelled by user."))
        }
        dismissQuestions(taskId, time)
        dao.updateTask(task.copy(state = TaskState.CANCELLED, updatedAt = time, finishedAt = time, statusDetail = "Cancelled by user."))
        history(taskId, HistoryKind.CANCELLED, "User stopped the task.")
    }

    /**
     * Invoke once when a new worker session starts, before claiming work—not on every
     * Activity creation. Process death or service revocation must not trigger silent retry.
     */
    suspend fun recoverInterruptedTasks(): Int = database.withTransaction {
        val interrupted = dao.runningTasks()
        interrupted.forEach {
            pauseInternal(it, PauseReason.SERVICE_INTERRUPTED, "The worker was interrupted. Check the destination screen for actions that may already have happened, then acknowledge and explicitly resume or stop. Never enter passwords or verification codes in Chat.")
        }
        interrupted.size
    }

    suspend fun deleteInactiveTask(taskId: String) = database.withTransaction {
        require(dao.deleteInactiveTask(taskId) == 1) { "Stop the task before removing its history." }
    }

    private suspend fun pauseInternal(task: TaskEntity, reason: PauseReason, prompt: String): String {
        val time = now()
        val step = dao.steps(task.id).firstOrNull { it.state == StepState.RUNNING }
        if (step != null) dao.updateStep(step.copy(state = StepState.AWAITING_INPUT, statusDetail = "Paused for user review."))
        val questionId = newId()
        dao.insertQuestion(WorkerQuestionEntity(questionId, task.id, step?.id, reason, prompt, time))
        dao.updateTask(task.copy(state = TaskState.AWAITING_INPUT, updatedAt = time, statusDetail = "Paused: ${reason.name}. User input required in the destination UI."))
        history(task.id, HistoryKind.PAUSED, "Paused for ${reason.name}; no security check was bypassed.", step?.id)
        return questionId
    }

    private suspend fun completeInternal(task: TaskEntity) {
        val time = now()
        dao.updateTask(task.copy(state = TaskState.SUCCEEDED, updatedAt = time, finishedAt = time, statusDetail = "All approved steps completed; this does not certify any financial or service outcome."))
        history(task.id, HistoryKind.COMPLETED, "All explicit steps completed. No external earnings or financial outcome is asserted.")
    }

    private suspend fun failInternal(task: TaskEntity, reason: String) {
        val time = now()
        val steps = dao.steps(task.id)
        steps.filter { it.state == StepState.RUNNING || it.state == StepState.AWAITING_INPUT }.forEach {
            dao.updateStep(it.copy(state = StepState.FAILED, finishedAt = time, statusDetail = reason))
        }
        steps.filter { it.state == StepState.PENDING }.forEach {
            dao.updateStep(it.copy(state = StepState.CANCELLED, finishedAt = time, statusDetail = "Not executed because the task failed."))
        }
        dismissQuestions(task.id, time)
        dao.updateTask(task.copy(state = TaskState.FAILED, updatedAt = time, finishedAt = time, statusDetail = reason))
        history(task.id, HistoryKind.FAILED, reason)
    }

    private suspend fun dismissQuestions(taskId: String, time: Long) {
        dao.openQuestions(taskId).forEach {
            dao.updateQuestion(it.copy(resolvedAt = time, resolution = QuestionResolution.DISMISSED))
        }
    }

    private suspend fun targetAvailable(task: TaskEntity): Boolean = when (task.targetKind) {
        TaskTargetKind.BROWSER_PROFILE -> task.profileId?.let { dao.profile(it)?.archived == false } == true && task.shortcutId == null
        TaskTargetKind.ANDROID_APP -> task.shortcutId?.let { dao.shortcut(it)?.archived == false } == true && task.profileId == null
    }

    private suspend fun requireNoActiveTargetTask(profileId: String? = null, shortcutId: String? = null) {
        require(dao.runningTasks().none {
            (profileId != null && it.profileId == profileId) || (shortcutId != null && it.shortcutId == shortcutId)
        }) { "Pause or stop the running task before archiving its target." }
    }

    private suspend fun requireTask(id: String): TaskEntity = requireNotNull(dao.task(id)) { "Task no longer exists." }

    private suspend fun history(taskId: String, kind: HistoryKind, detail: String, stepId: String? = null) {
        dao.insertHistory(ExecutionHistoryEntity(taskId = taskId, stepId = stepId, kind = kind, detail = detail, createdAt = now()))
    }

    private fun isTerminal(state: TaskState): Boolean = state == TaskState.SUCCEEDED || state == TaskState.FAILED || state == TaskState.CANCELLED
    private fun now(): Long = System.currentTimeMillis()
    private fun newId(): String = UUID.randomUUID().toString()

    private fun bounded(value: String, maxLength: Int, field: String): String {
        val clean = value.trim()
        require(clean.isNotEmpty() && clean.length <= maxLength) { "$field must contain between 1 and $maxLength characters." }
        require(clean.none { it == '\u0000' }) { "$field contains an invalid character." }
        return clean
    }

    companion object {
        const val MAX_PROFILES = 60
        const val MAX_SHORTCUTS = 100
        const val MAX_STEPS = 100

        fun get(context: Context): Hash3Repository = Hash3Repository(Hash3Database.get(context))

        /** No credentials in URLs, cleartext HTTP, file access or executable URL schemes. */
        fun safeHttpsUrl(input: String): String {
            val trimmed = input.trim()
            require(trimmed.isNotEmpty() && trimmed.length <= 4096) { "Enter an HTTPS address within 4096 characters." }
            require(trimmed.none { it.isWhitespace() || it.isISOControl() } && !trimmed.contains('\\')) { "The address contains unsafe characters." }
            val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
            val uri = try {
                URI(candidate)
            } catch (_: Exception) {
                throw IllegalArgumentException("Enter a valid HTTPS address.")
            }
            require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && (uri.port == -1 || uri.port in 1..65535)) {
                "Only HTTPS addresses without embedded credentials are allowed."
            }
            return uri.toASCIIString()
        }
    }
}
