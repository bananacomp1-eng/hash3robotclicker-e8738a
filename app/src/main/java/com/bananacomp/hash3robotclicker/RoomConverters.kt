package com.bananacomp.hash3robotclicker

import androidx.room.TypeConverter

class RoomConverters {
    @TypeConverter fun targetToString(value: TaskTargetKind): String = value.name
    @TypeConverter fun stringToTarget(value: String): TaskTargetKind = TaskTargetKind.valueOf(value)
    @TypeConverter fun taskStateToString(value: TaskState): String = value.name
    @TypeConverter fun stringToTaskState(value: String): TaskState = TaskState.valueOf(value)
    @TypeConverter fun actionToString(value: StepAction): String = value.name
    @TypeConverter fun stringToAction(value: String): StepAction = StepAction.valueOf(value)
    @TypeConverter fun stepStateToString(value: StepState): String = value.name
    @TypeConverter fun stringToStepState(value: String): StepState = StepState.valueOf(value)
    @TypeConverter fun pauseToString(value: PauseReason): String = value.name
    @TypeConverter fun stringToPause(value: String): PauseReason = PauseReason.valueOf(value)
    @TypeConverter fun resolutionToString(value: QuestionResolution?): String? = value?.name
    @TypeConverter fun stringToResolution(value: String?): QuestionResolution? = value?.let { QuestionResolution.valueOf(it) }
    @TypeConverter fun historyToString(value: HistoryKind): String = value.name
    @TypeConverter fun stringToHistory(value: String): HistoryKind = HistoryKind.valueOf(value)
    @TypeConverter fun settingToString(value: LocalSettingKey): String = value.name
    @TypeConverter fun stringToSetting(value: String): LocalSettingKey = LocalSettingKey.valueOf(value)
}
