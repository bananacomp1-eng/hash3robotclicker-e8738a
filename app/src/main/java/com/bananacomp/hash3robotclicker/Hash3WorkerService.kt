package com.bananacomp.hash3robotclicker

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Local deterministic execution. Connecting never starts a task or drains the queue. */
class Hash3WorkerService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repository: Hash3Repository
    private var execution: Job? = null
    private var activeTask: String? = null
    private var ready = false
    private var initializing = false

    override fun onServiceConnected() {
        repository = Hash3Repository.get(this)
        instance = this
        WorkerNotifications.prepare(this)
        if (initializing || ready) return
        initializing = true
        scope.launch {
            try {
                repository.recoverInterruptedTasks()
                ready = true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ready = false
            } finally {
                initializing = false
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No event text, raw screen tree, screenshots or credentials are persisted.
    }

    override fun onInterrupt() {
        interruptExecution()
    }

    private fun interruptExecution() {
        val id = activeTask
        execution?.cancel()
        if (id != null && ::repository.isInitialized) {
            scope.launch {
                runCatching {
                    if (isRunning(id)) {
                        repository.pauseTask(id, PauseReason.SERVICE_INTERRUPTED, getString(R.string.worker_interrupted_prompt))
                        notifyPause(id)
                    }
                }
            }
        }
    }

    fun requestRun(): Boolean {
        if (!ready || execution?.isActive == true) return false
        execution = scope.launch {
            var taskId: String? = null
            try {
                if (!repository.settingEnabled(LocalSettingKey.SCREEN_READING_CONSENT)) return@launch
                if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return@launch
                val claimed = repository.claimNextTask() ?: return@launch
                val task = claimed.task
                taskId = task.id
                activeTask = task.id
                openTarget(task)
                var available = false
                for (attempt in 0 until 40) {
                    delay(250)
                    if (!mayContinue(task.id)) return@launch
                    if (targetRoot(task) != null) {
                        available = true
                        break
                    }
                }
                if (!available) {
                    pause(task.id, PauseReason.TARGET_UNAVAILABLE, R.string.worker_target_prompt)
                    return@launch
                }
                while (mayContinue(task.id)) {
                    val step = repository.beginNextStep(task.id) ?: break
                    if (step.action == StepAction.MANUAL_INPUT) {
                        repository.pauseTask(task.id, PauseReason.MANUAL_INPUT, getString(R.string.worker_manual_prompt, step.label))
                        notifyPause(task.id)
                        return@launch
                    }
                    val tree = targetRoot(task)
                    if (tree == null) {
                        pause(task.id, PauseReason.TARGET_UNAVAILABLE, R.string.worker_target_prompt)
                        return@launch
                    }
                    val nodes = descendants(tree)
                    if (nodes.isEmpty() || protectedScreen(nodes)) {
                        pause(task.id, PauseReason.SECURITY_CHECK, R.string.worker_security_prompt)
                        return@launch
                    }
                    if (step.action == StepAction.CLICK_LABEL && sensitiveAction.containsMatchIn(step.label)) {
                        pause(task.id, PauseReason.MANUAL_INPUT, R.string.worker_sensitive_prompt)
                        return@launch
                    }
                    if (!mayContinue(task.id)) return@launch
                    val accepted = when (step.action) {
                        StepAction.CLICK_LABEL -> clickExact(nodes, step.label, tree)
                        StepAction.SCROLL_FORWARD -> scroll(nodes, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        StepAction.SCROLL_BACKWARD -> scroll(nodes, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                        StepAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
                        StepAction.WAIT -> waitSafely(task, step.waitMillis)
                        StepAction.MANUAL_INPUT -> false
                    }
                    if (!isRunning(task.id)) return@launch
                    if (!accepted) {
                        pause(task.id, PauseReason.MANUAL_INPUT, R.string.worker_action_prompt)
                        return@launch
                    }
                    // This confirms Android accepted an action, not a remote website outcome.
                    repository.completeStep(task.id, step.id)
                    if (repository.getTask(task.id)?.task?.state == TaskState.RUNNING) {
                        if (!waitSafely(task, 700)) {
                            if (isRunning(task.id)) pause(task.id, PauseReason.TARGET_UNAVAILABLE, R.string.worker_target_prompt)
                            return@launch
                        }
                    }
                }
                if (repository.getTask(task.id)?.task?.state == TaskState.SUCCEEDED) {
                    WorkerNotifications.show(this@Hash3WorkerService, task.id, R.string.worker_completed_title, R.string.worker_completed_notification)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                taskId?.let { id ->
                    runCatching {
                        if (isRunning(id)) {
                            repository.pauseTask(id, PauseReason.SERVICE_INTERRUPTED, getString(R.string.worker_interrupted_prompt))
                            notifyPause(id)
                        }
                    }
                }
            } finally {
                activeTask = null
            }
        }
        return true
    }

    private suspend fun mayContinue(id: String): Boolean {
        if (!isRunning(id)) return false
        if (!repository.settingEnabled(LocalSettingKey.SCREEN_READING_CONSENT)) {
            pause(id, PauseReason.USER_PAUSE, R.string.worker_consent_revoked_prompt)
            return false
        }
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            pause(id, PauseReason.SECURITY_CHECK, R.string.worker_locked_prompt)
            return false
        }
        return true
    }

    @Suppress("DEPRECATION")
    private suspend fun openTarget(task: TaskEntity) {
        val intent = when (task.targetKind) {
            TaskTargetKind.BROWSER_PROFILE -> {
                val profile = requireNotNull(task.profileId?.let { repository.getProfile(it) })
                require(!profile.archived)
                Intent(this, BrowserWorkspaceActivity::class.java).putExtra(BrowserWorkspaceActivity.EXTRA_PROFILE_ID, profile.id)
            }
            TaskTargetKind.ANDROID_APP -> {
                val app = requireNotNull(task.shortcutId?.let { repository.getShortcut(it) })
                require(!app.archived && app.packageName != packageName)
                val component = ComponentName(app.packageName, app.activityName)
                val info = packageManager.getActivityInfo(component, 0)
                require(info.exported && info.enabled && info.applicationInfo.enabled)
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName)
                require(packageManager.queryIntentActivities(launcher, 0).any {
                    it.activityInfo.name == app.activityName && it.activityInfo.packageName == app.packageName
                })
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component)
            }
        }
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private suspend fun targetRoot(task: TaskEntity): AccessibilityNodeInfo? {
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return null
        val root = rootInActiveWindow ?: return null
        return when (task.targetKind) {
            TaskTargetKind.ANDROID_APP -> {
                val app = task.shortcutId?.let { repository.getShortcut(it) } ?: return null
                root.takeIf { it.packageName?.toString() == app.packageName }
            }
            TaskTargetKind.BROWSER_PROFILE -> {
                val profile = task.profileId?.let { repository.getProfile(it) } ?: return null
                if (root.packageName?.toString() != packageName) return null
                val description = getString(R.string.web_content_description, profile.name)
                descendants(root).firstOrNull {
                    it.className?.toString() == "android.webkit.WebView" && it.contentDescription?.toString() == description
                }
            }
        }
    }

    private fun descendants(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
        val result = ArrayList<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        var scheduled = 1
        while (queue.isNotEmpty() && visited < 1500) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser) result.add(node)
            for (index in 0 until node.childCount) {
                if (scheduled >= 1500) break
                node.getChild(index)?.let { queue.add(it); scheduled++ }
            }
        }
        // Truncated trees cannot be certified safe: return no actionable nodes.
        if (scheduled >= 1500) return emptyList()
        return result
    }

    private fun protectedScreen(nodes: List<AccessibilityNodeInfo>): Boolean = nodes.any {
        it.isPassword || securityWords.containsMatchIn(it.text?.toString().orEmpty()) || securityWords.containsMatchIn(it.contentDescription?.toString().orEmpty())
    }

    private fun clickExact(nodes: List<AccessibilityNodeInfo>, label: String, boundary: AccessibilityNodeInfo): Boolean {
        val matches = nodes.filter {
            it.isEnabled && (it.text?.toString()?.trim()?.equals(label, true) == true || it.contentDescription?.toString()?.trim()?.equals(label, true) == true)
        }
        if (matches.size != 1) return false
        var node: AccessibilityNodeInfo? = matches.single()
        repeat(6) {
            val current = node ?: return false
            if (!current.isVisibleToUser || !current.isEnabled || current.isPassword) return false
            if (sensitiveAction.containsMatchIn(current.text?.toString().orEmpty()) || sensitiveAction.containsMatchIn(current.contentDescription?.toString().orEmpty())) return false
            if (current.isClickable) return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (current == boundary) return false
            node = current.parent
        }
        return false
    }

    private fun scroll(nodes: List<AccessibilityNodeInfo>, action: Int): Boolean {
        val scrollable = nodes.filter { it.isScrollable && it.isEnabled }
        return scrollable.size == 1 && scrollable.single().performAction(action)
    }

    private suspend fun waitSafely(task: TaskEntity, duration: Long): Boolean {
        var remaining = duration
        while (remaining > 0) {
            val interval = minOf(remaining, 200)
            delay(interval)
            remaining -= interval
            if (!mayContinue(task.id)) return false
            val tree = targetRoot(task) ?: return false
            val nodes = descendants(tree)
            if (nodes.isEmpty() || protectedScreen(nodes)) {
                pause(task.id, PauseReason.SECURITY_CHECK, R.string.worker_security_prompt)
                return false
            }
        }
        return true
    }

    private suspend fun isRunning(id: String) = repository.getTask(id)?.task?.state == TaskState.RUNNING

    private suspend fun pause(id: String, reason: PauseReason, prompt: Int) {
        if (isRunning(id)) {
            repository.pauseTask(id, reason, getString(prompt))
            notifyPause(id)
        }
    }

    private fun notifyPause(id: String) {
        WorkerNotifications.show(this, id, R.string.worker_paused_title, R.string.worker_paused_notification)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        ready = false
        if (instance === this) instance = null
        interruptExecution()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        ready = false
        if (instance === this) instance = null
        scope.cancel()
        if (::repository.isInitialized) {
            val recoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            recoveryScope.launch {
                try {
                    runCatching { repository.recoverInterruptedTasks() }
                } finally {
                    recoveryScope.cancel()
                }
            }
        }
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: Hash3WorkerService? = null
            private set
        private val securityWords = Regex("\\b(captcha|recaptcha|hcaptcha|otp|password|passcode|pin|fingerprint|biometric|verification|verify|advertisement|sponsored|watch ad|one.time code|security code|bet|betting|casino|wager|deposit|withdraw|payment|purchase)\\b", RegexOption.IGNORE_CASE)
        private val sensitiveAction = Regex("\\b(send|submit|confirm|pay|buy|purchase|transfer|withdraw|deposit|claim|mine|mining|bet|wager|accept|agree|delete|survey|sign in|log in|login|password|verify)\\b", RegexOption.IGNORE_CASE)
    }
}
