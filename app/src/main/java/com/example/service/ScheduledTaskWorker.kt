package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.LogEntryEntity
import com.example.data.local.LoopCastDatabase
import com.example.data.local.StudioTaskEntity
import com.example.model.OperatingMode
import com.example.model.TaskStatus
import com.example.model.TaskType
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker for Mobile Mode scheduled streaming/recording tasks.
 * Persists task execution state and starts StudioForegroundService when triggered.
 */
class ScheduledTaskWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val scheduleId = inputData.getLong(KEY_SCHEDULE_ID, -1L)
        val title = inputData.getString(KEY_TITLE) ?: "Scheduled Broadcast"
        val actionType = inputData.getString(KEY_ACTION_TYPE) ?: "STREAM_START"

        val db = LoopCastDatabase.getInstance(applicationContext)
        val taskId = "sched_${scheduleId}_${UUID.randomUUID().toString().take(6)}"
        db.studioTaskDao().upsertTask(
            StudioTaskEntity(
                taskId = taskId,
                engineDevice = OperatingMode.MOBILE_ONLY.name,
                taskType = TaskType.SCHEDULED.name,
                status = TaskStatus.RUNNING.name,
                title = "$title ($actionType)",
                progress = 0.1f
            )
        )
        db.historyDao().insertLog(
            LogEntryEntity(
                source = "MobileScheduler",
                level = "INFO",
                message = "WorkManager triggered scheduled job #$scheduleId: $title ($actionType)."
            )
        )

        runCatching {
            StudioForegroundService.start(
                context = applicationContext,
                title = "Scheduled: $title",
                body = "Executing $actionType via LoopCast Mobile Engine"
            )
        }
        return Result.success()
    }

    companion object {
        const val KEY_SCHEDULE_ID = "schedule_id"
        const val KEY_TITLE = "title"
        const val KEY_ACTION_TYPE = "action_type"

        fun enqueueSchedule(
            context: Context,
            scheduleId: Long,
            title: String,
            actionType: String,
            triggerEpochMs: Long
        ) {
            val delayMs = (triggerEpochMs - System.currentTimeMillis()).coerceAtLeast(5_000L)
            val data = Data.Builder()
                .putLong(KEY_SCHEDULE_ID, scheduleId)
                .putString(KEY_TITLE, title)
                .putString(KEY_ACTION_TYPE, actionType)
                .build()
            val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(data)
                .addTag("loopcast_schedule_$scheduleId")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "loopcast_schedule_$scheduleId",
                ExistingWorkPolicy.REPLACE,
                req
            )
        }

        fun cancelSchedule(context: Context, scheduleId: Long) {
            WorkManager.getInstance(context).cancelUniqueWork("loopcast_schedule_$scheduleId")
        }
    }
}
