package de.lebensleistung.app.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import java.time.LocalDate

private val Context.settingsDataStore by preferencesDataStore("settings")

data class AppSettings(
    val dailyGoal: Int = 3,
    val pendingGoal: Int? = null,
    val pendingGoalDate: String = "",
    val reminderEnabled: Boolean = true,
    val reminderHour: Int = 19,
    val reminderMinute: Int = 0,
    val paused: Boolean = false,
    val introSeen: Boolean = false,
    val exerciseIndex: Int = 0,
    val completedDate: String = "",
    val stopwatchStartedAt: Long = 0,
    val stopwatchElapsedStart: Long = 0,
    val stopwatchBootCount: Int = 0,
    val firstRepeatMask: Int = 0,
    val lastReminderDate: String = ""
) {
    fun goalFor(date: LocalDate): Int = if (pendingGoal != null && pendingGoalDate.isNotEmpty() && date >= LocalDate.parse(pendingGoalDate)) pendingGoal else dailyGoal
}

class SettingsStore(private val context: Context) {
    private object K {
        val goal = intPreferencesKey("daily_goal")
        val pendingGoal = intPreferencesKey("pending_daily_goal")
        val pendingDate = stringPreferencesKey("pending_daily_goal_date")
        val reminder = booleanPreferencesKey("reminder_enabled")
        val hour = intPreferencesKey("reminder_hour")
        val minute = intPreferencesKey("reminder_minute")
        val paused = booleanPreferencesKey("paused")
        val intro = booleanPreferencesKey("intro_seen")
        val exercise = intPreferencesKey("exercise_index")
        val completed = stringPreferencesKey("rotation_completed_date")
        val stopwatch = longPreferencesKey("stopwatch_started_at")
        val stopwatchElapsed = longPreferencesKey("stopwatch_elapsed_start")
        val stopwatchBoot = intPreferencesKey("stopwatch_boot_count")
        val firstRepeatMask = intPreferencesKey("first_repeat_mask")
        val lastReminderDate = stringPreferencesKey("last_reminder_date")
    }
    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { p ->
        AppSettings(p[K.goal] ?: 3, p[K.pendingGoal], p[K.pendingDate] ?: "", p[K.reminder] ?: true,
            p[K.hour] ?: 19, p[K.minute] ?: 0, p[K.paused] ?: false, p[K.intro] ?: false,
            p[K.exercise] ?: 0, p[K.completed] ?: "", p[K.stopwatch] ?: 0L, p[K.stopwatchElapsed] ?: 0L,
            p[K.stopwatchBoot] ?: 0, p[K.firstRepeatMask] ?: 0, p[K.lastReminderDate] ?: "")
    }
    suspend fun current() = settingsDataStoreData()
    private suspend fun settingsDataStoreData(): AppSettings = context.settingsDataStore.data.map { p ->
        AppSettings(p[K.goal] ?: 3, p[K.pendingGoal], p[K.pendingDate] ?: "", p[K.reminder] ?: true,
            p[K.hour] ?: 19, p[K.minute] ?: 0, p[K.paused] ?: false, p[K.intro] ?: false,
            p[K.exercise] ?: 0, p[K.completed] ?: "", p[K.stopwatch] ?: 0L, p[K.stopwatchElapsed] ?: 0L,
            p[K.stopwatchBoot] ?: 0, p[K.firstRepeatMask] ?: 0, p[K.lastReminderDate] ?: "")
    }.first()

    suspend fun setGoal(value: Int, today: LocalDate = LocalDate.now()) {
        require(value in 2..5)
        context.settingsDataStore.edit { p ->
            val pending = p[K.pendingGoal]; val effective = runCatching { LocalDate.parse(p[K.pendingDate] ?: "") }.getOrNull()
            if (pending != null && effective != null && !today.isBefore(effective)) { p[K.goal] = pending; p.remove(K.pendingGoal); p.remove(K.pendingDate) }
            p[K.pendingGoal] = value; p[K.pendingDate] = today.plusDays(1).toString()
        }
    }
    suspend fun advanceRotationIfNeeded(today: LocalDate = LocalDate.now()) {
        context.settingsDataStore.edit { p ->
            if (p[K.paused] == true) return@edit
            val completed = runCatching { LocalDate.parse(p[K.completed] ?: "") }.getOrNull()
            if (completed != null && today.isAfter(completed)) {
                p[K.exercise] = ((p[K.exercise] ?: 0) + 1) % 4
                p[K.completed] = ""
            }
            val pending = p[K.pendingGoal]; val effective = runCatching { LocalDate.parse(p[K.pendingDate] ?: "") }.getOrNull()
            if (pending != null && effective != null && !today.isBefore(effective)) { p[K.goal] = pending; p.remove(K.pendingGoal); p.remove(K.pendingDate) }
        }
    }
    suspend fun setReminder(enabled: Boolean) { context.settingsDataStore.edit { it[K.reminder] = enabled } }
    suspend fun setReminderTime(hour: Int, minute: Int) { require(hour in 0..23 && minute in 0..59); context.settingsDataStore.edit { it[K.hour] = hour; it[K.minute] = minute } }
    suspend fun setPaused(value: Boolean) { context.settingsDataStore.edit { p -> p[K.paused] = value; if (!value) p[K.completed] = "" } }
    suspend fun setIntroSeen() { context.settingsDataStore.edit { it[K.intro] = true } }
    suspend fun setExerciseIndex(value: Int) { context.settingsDataStore.edit { it[K.exercise] = value.coerceIn(0, 3) } }
    suspend fun setCompletedDate(date: String) { context.settingsDataStore.edit { it[K.completed] = date } }
    suspend fun startStopwatch(wallTime: Long, elapsedTime: Long, bootCount: Int) { context.settingsDataStore.edit { p -> p[K.stopwatch] = wallTime; p[K.stopwatchElapsed] = elapsedTime; p[K.stopwatchBoot] = bootCount } }
    suspend fun stopStopwatch() { context.settingsDataStore.edit { p -> p.remove(K.stopwatch); p.remove(K.stopwatchElapsed); p.remove(K.stopwatchBoot) } }
    suspend fun hasCelebratedFirstRepeat(exerciseIndex: Int) = current().firstRepeatMask and (1 shl exerciseIndex) != 0
    suspend fun markFirstRepeatCelebrated(exerciseIndex: Int) { context.settingsDataStore.edit { it[K.firstRepeatMask] = (it[K.firstRepeatMask] ?: 0) or (1 shl exerciseIndex) } }
    suspend fun consumeReminderToday(date: LocalDate): Boolean {
        var consumed = false
        context.settingsDataStore.edit { p ->
            if (p[K.reminder] != false && p[K.paused] != true && p[K.lastReminderDate] != date.toString()) {
                p[K.lastReminderDate] = date.toString(); consumed = true
            }
        }
        return consumed
    }
    suspend fun restore(settings: AppSettings) { context.settingsDataStore.edit { p ->
        p[K.goal] = settings.dailyGoal; p[K.reminder] = settings.reminderEnabled; p[K.hour] = settings.reminderHour; p[K.minute] = settings.reminderMinute
        p[K.paused] = settings.paused; p[K.exercise] = settings.exerciseIndex; p[K.completed] = settings.completedDate
        p[K.firstRepeatMask] = settings.firstRepeatMask
        p[K.lastReminderDate] = settings.lastReminderDate
        p[K.intro] = settings.introSeen
        if (settings.stopwatchStartedAt <= 0L) { p.remove(K.stopwatch); p.remove(K.stopwatchElapsed); p.remove(K.stopwatchBoot) }
        else { p[K.stopwatch] = settings.stopwatchStartedAt; p[K.stopwatchElapsed] = settings.stopwatchElapsedStart; p[K.stopwatchBoot] = settings.stopwatchBootCount }
        if (settings.pendingGoal == null) p.remove(K.pendingGoal) else p[K.pendingGoal] = settings.pendingGoal
        p[K.pendingDate] = settings.pendingGoalDate
    } }
}
