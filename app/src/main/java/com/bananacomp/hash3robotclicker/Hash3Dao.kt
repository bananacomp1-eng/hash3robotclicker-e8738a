package com.bananacomp.hash3robotclicker

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** UI and services should use Hash3Repository so transactional invariants are preserved. */
@Dao
interface Hash3Dao {
    @Query("SELECT * FROM browser_profiles WHERE archived = 0 ORDER BY updatedAt DESC, id ASC")
    fun observeProfiles(): Flow<List<BrowserProfileEntity>>

    @Query("SELECT * FROM browser_profiles WHERE id = :id LIMIT 1")
    suspend fun profile(id: String): BrowserProfileEntity?

    @Query("SELECT COUNT(*) FROM browser_profiles")
    suspend fun profileCount(): Int

    @Insert suspend fun insertProfile(profile: BrowserProfileEntity)
    @Update suspend fun updateProfile(profile: BrowserProfileEntity)

    @Query("SELECT * FROM app_shortcuts WHERE archived = 0 ORDER BY label COLLATE NOCASE, id ASC")
    fun observeShortcuts(): Flow<List<AppShortcutEntity>>

    @Query("SELECT * FROM app_shortcuts WHERE id = :id LIMIT 1")
    suspend fun shortcut(id: String): AppShortcutEntity?

    @Query("SELECT * FROM app_shortcuts WHERE packageName = :packageName AND activityName = :activityName LIMIT 1")
    suspend fun findShortcut(packageName: String, activityName: String): AppShortcutEntity?

    @Query("SELECT COUNT(*) FROM app_shortcuts WHERE archived = 0")
    suspend fun activeShortcutCount(): Int

    @Insert suspend fun insertShortcut(shortcut: AppShortcutEntity)
    @Update suspend fun updateShortcut(shortcut: AppShortcutEntity)

    @Transaction
    @Query("SELECT * FROM tasks ORDER BY updatedAt DESC, id ASC")
    fun observeTasks(): Flow<List<TaskWithDetails>>

    @Transaction
    @Query("SELECT * FROM tasks WHERE id = :id LIMIT 1")
    fun observeTask(id: String): Flow<TaskWithDetails?>

    @Transaction
    @Query("SELECT * FROM tasks WHERE id = :id LIMIT 1")
    suspend fun taskDetails(id: String): TaskWithDetails?

    @Query("SELECT * FROM tasks WHERE id = :id LIMIT 1")
    suspend fun task(id: String): TaskEntity?

    @Query("SELECT * FROM tasks WHERE state = 'QUEUED' ORDER BY createdAt ASC, id ASC LIMIT 1")
    suspend fun nextQueuedTask(): TaskEntity?

    @Query("SELECT * FROM tasks WHERE state = 'RUNNING' ORDER BY createdAt ASC")
    suspend fun runningTasks(): List<TaskEntity>

    @Insert suspend fun insertTask(task: TaskEntity)
    @Update suspend fun updateTask(task: TaskEntity)
    @Insert suspend fun insertSteps(steps: List<TaskStepEntity>)
    @Update suspend fun updateStep(step: TaskStepEntity)

    @Query("SELECT * FROM task_steps WHERE id = :id LIMIT 1")
    suspend fun step(id: String): TaskStepEntity?

    @Query("SELECT * FROM task_steps WHERE taskId = :taskId ORDER BY position ASC")
    suspend fun steps(taskId: String): List<TaskStepEntity>

    @Query("SELECT * FROM worker_questions ORDER BY createdAt DESC, id ASC")
    fun observeQuestions(): Flow<List<WorkerQuestionEntity>>

    @Query("SELECT * FROM worker_questions WHERE taskId = :taskId AND resolvedAt IS NULL ORDER BY createdAt ASC")
    suspend fun openQuestions(taskId: String): List<WorkerQuestionEntity>

    @Query("SELECT * FROM worker_questions WHERE id = :id LIMIT 1")
    suspend fun question(id: String): WorkerQuestionEntity?

    @Insert suspend fun insertQuestion(question: WorkerQuestionEntity)
    @Update suspend fun updateQuestion(question: WorkerQuestionEntity)
    @Insert suspend fun insertHistory(history: ExecutionHistoryEntity)

    @Query("SELECT * FROM execution_history WHERE taskId = :taskId ORDER BY createdAt ASC, id ASC")
    fun observeHistory(taskId: String): Flow<List<ExecutionHistoryEntity>>

    @Query("SELECT * FROM local_settings ORDER BY `key` ASC")
    fun observeSettings(): Flow<List<LocalSettingEntity>>

    @Query("SELECT * FROM local_settings WHERE `key` = :key LIMIT 1")
    suspend fun setting(key: LocalSettingKey): LocalSettingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSetting(setting: LocalSettingEntity)

    @Query("DELETE FROM tasks WHERE id = :id AND state IN ('DRAFT', 'SUCCEEDED', 'FAILED', 'CANCELLED')")
    suspend fun deleteInactiveTask(id: String): Int

    @Query("SELECT COUNT(*) FROM tasks WHERE profileId = :id")
    suspend fun profileReferences(id: String): Int

    @Query("SELECT COUNT(*) FROM tasks WHERE shortcutId = :id")
    suspend fun shortcutReferences(id: String): Int

    @Query("DELETE FROM browser_profiles WHERE id = :id")
    suspend fun deleteProfile(id: String)

    @Query("DELETE FROM app_shortcuts WHERE id = :id")
    suspend fun deleteShortcut(id: String)
}
