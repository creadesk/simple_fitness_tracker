package de.lebensleistung.app.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import de.lebensleistung.app.MainActivity
import de.lebensleistung.app.R
import java.time.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = SettingsStore(applicationContext)
        val settings = store.current()
        if (settings.reminderEnabled && !settings.paused) {
            val today = LocalDate.now()
            if (store.consumeReminderToday(today)) {
                val db = androidx.room.Room.databaseBuilder(applicationContext, TrainingDatabase::class.java, "lebensleistung.db")
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
                try {
                val exercise = de.lebensleistung.app.domain.Exercise.entries[settings.exerciseIndex]
                val count = db.trainingDao().getAll().count { it.exercise == exercise.name && Instant.ofEpochMilli(it.performedAtMillis).atZone(ZoneId.systemDefault()).toLocalDate() == today }
                val goal = settings.goalFor(today)
                if (count < goal && (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
                    ensureChannel()
                    val intent = android.content.Intent(applicationContext, MainActivity::class.java).putExtra("show_day_summary", true)
                    val pending = android.app.PendingIntent.getActivity(applicationContext, 1, intent, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
                    NotificationManagerCompat.from(applicationContext).notify(1900, NotificationCompat.Builder(applicationContext, CHANNEL)
                        .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(applicationContext.getString(R.string.notification_title))
                        .setContentText(applicationContext.getString(R.string.notification_short))
                        .setStyle(NotificationCompat.BigTextStyle().bigText(applicationContext.resources.getQuantityString(R.plurals.notification_body, goal, count, goal)))
                        .setContentIntent(pending).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_DEFAULT).build())
                }
                } finally { db.close() }
            }
        }
        if (settings.reminderEnabled && !settings.paused) {
            val latest = store.current()
            scheduleNext(applicationContext, settings.reminderHour, settings.reminderMinute, latest.lastReminderDate)
        }
        return Result.success()
    }
    private fun ensureChannel() {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, applicationContext.getString(R.string.notification_channel), NotificationManager.IMPORTANCE_DEFAULT))
    }
    companion object {
        const val CHANNEL = "daily_close"
        fun scheduleNext(context: Context, hour: Int = 19, minute: Int = 0, lastReminderDate: String = "") {
            val request = OneTimeWorkRequestBuilder<ReminderWorker>()
                .setInitialDelay(delayUntilReminder(hour, minute, lastReminderDate), TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("daily-reminder", ExistingWorkPolicy.REPLACE, request)
        }
        private fun delayUntilReminder(hour: Int, minute: Int, lastReminderDate: String): Long {
            val now = ZonedDateTime.now()
            var next = now.toLocalDate().atTime(hour, minute).atZone(now.zone)
            if (!next.isAfter(now)) {
                if (lastReminderDate == now.toLocalDate().toString()) next = next.plusDays(1)
                else return 1_000L
            }
            return Duration.between(now, next).toMillis()
        }
    }
}

val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE training_entries ADD COLUMN note TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
    override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS daily_notes (date TEXT NOT NULL, note TEXT NOT NULL, updatedAtMillis INTEGER NOT NULL, PRIMARY KEY(date))")
    }
}
