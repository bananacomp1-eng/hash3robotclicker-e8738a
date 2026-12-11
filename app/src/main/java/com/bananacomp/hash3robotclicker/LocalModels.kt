package com.bananacomp.hash3robotclicker

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/** Each storageKey identifies a genuinely isolated WebView profile, never a shared tab. */
@Entity(tableName = "browser_profiles", indices = [Index(value = ["storageKey"], unique = true)])
data class BrowserProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val homeUrl: String,
    val storageKey: String,
    val createdAt: Long,
    val updatedAt: Long,
    val archived: Boolean = false
)

@Entity(tableName = "app_shortcuts", indices = [Index(value = ["packageName", "activityName"], unique = true)])
data class AppShortcutEntity(
    @PrimaryKey val id: String,
    val label: String,
    val packageName: String,
    val activityName: String,
    val createdAt: Long,
    val archived: Boolean = false
)

enum class TaskTargetKind { BROWSER_PROFILE, ANDROID_APP }
enum class TaskState { DRAFT, QUEUED, RUNNING, AWAITING_INPUT, SUCCEEDED, FAILED, CANCELLED }
enum class StepAction { CLICK_LABEL, SCROLL_FORWARD, SCROLL_BACKWARD, BACK, WAIT, MANUAL_INPUT }
enum class StepState { PENDING, RUNNING, AWAITING_INPUT, SUCCEEDED, FAILED, CANCELLED }
enum class PauseReason { USER_PAUSE, MANUAL_INPUT, SECURITY_CHECK, SERVICE_INTERRUPTED, TARGET_UNAVAILABLE }
enum class QuestionResolution { COMPLETED, DISMISSED }
enum class HistoryKind { CREATED, APPROVED, STARTED, STEP_STARTED, STEP_COMPLETED, PAUSED, QUESTION_RESOLVED, RESUMED, COMPLETED, FAILED, CANCELLED }

/** These settings are public preferences, not passwords, credentials or authentication tokens. */
enum class LocalSettingKey { ONBOARDING_COMPLETE, SCREEN_READING_CONSENT, NOTIFICATIONS_EXPLAINED, REQUIRE_DEVICE_UNLOCK }

@Entity(
    tableName = "tasks",
    foreignKeys = [
        ForeignKey(entity = BrowserProfileEntity::class, parentColumns = ["id"], childColumns = ["profileId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = AppShortcutEntity::class, parentColumns = ["id"], childColumns = ["shortcutId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("profileId"), Index("shortcutId"), Index(value = ["state", "createdAt"])]
)
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    /** Intent documentation only; this is not an executable AI plan. Never put secrets here. */
    val description: String,
    val targetKind: TaskTargetKind,
    val profileId: String?,
    val shortcutId: String?,
    val targetLabel: String,
    val state: TaskState = TaskState.DRAFT,
    val createdAt: Long,
    val updatedAt: Long,
    val approvedAt: Long? = null,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val statusDetail: String = ""
)

@Entity(
    tableName = "task_steps",
    foreignKeys = [ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["taskId", "position"], unique = true)]
)
data class TaskStepEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val position: Int,
    val action: StepAction,
    /** Exact visible label for CLICK_LABEL, or a non-secret instruction for MANUAL_INPUT. */
    val label: String = "",
    val waitMillis: Long = 0,
    val state: StepState = StepState.PENDING,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val statusDetail: String = ""
)

@Entity(
    tableName = "worker_questions",
    foreignKeys = [
        ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TaskStepEntity::class, parentColumns = ["id"], childColumns = ["stepId"], onDelete = ForeignKey.SET_NULL)
    ],
    indices = [Index("taskId"), Index("stepId"), Index(value = ["resolvedAt", "createdAt"])]
)
data class WorkerQuestionEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val stepId: String?,
    val reason: PauseReason,
    /** Store a sanitized request, never copied password fields or raw screen contents. */
    val prompt: String,
    val createdAt: Long,
    val resolvedAt: Long? = null,
    val resolution: QuestionResolution? = null
)

@Entity(
    tableName = "execution_history",
    foreignKeys = [ForeignKey(entity = TaskEntity::class, parentColumns = ["id"], childColumns = ["taskId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["taskId", "createdAt"])]
)
data class ExecutionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    val stepId: String? = null,
    val kind: HistoryKind,
    val detail: String,
    val createdAt: Long
)

@Entity(tableName = "local_settings")
data class LocalSettingEntity(
    @PrimaryKey val key: LocalSettingKey,
    val enabled: Boolean,
    val updatedAt: Long
)

data class TaskWithDetails(
    @Embedded val task: TaskEntity,
    @Relation(parentColumn = "id", entityColumn = "taskId") val steps: List<TaskStepEntity>,
    @Relation(parentColumn = "id", entityColumn = "taskId") val questions: List<WorkerQuestionEntity>
) {
    val orderedSteps: List<TaskStepEntity> get() = steps.sortedBy { it.position }
    val completedSteps: Int get() = steps.count { it.state == StepState.SUCCEEDED }
    val unansweredQuestions: List<WorkerQuestionEntity> get() = questions.filter { it.resolvedAt == null }.sortedBy { it.createdAt }
}

sealed class LocalTaskTarget {
    data class BrowserProfile(val id: String) : LocalTaskTarget()
    data class AndroidApp(val id: String) : LocalTaskTarget()
}

data class StepSpecification(
    val action: StepAction,
    val label: String = "",
    val waitMillis: Long = 0
)
