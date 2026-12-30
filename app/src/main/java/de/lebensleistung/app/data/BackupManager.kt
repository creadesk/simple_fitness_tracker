package de.lebensleistung.app.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import de.lebensleistung.app.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BackupManager(private val context: Context, private val db: TrainingDatabase, private val settings: SettingsStore) {
    suspend fun export(uri: Uri) {
        val payload = serialize()
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(payload) }
                ?: throw IOException(context.getString(R.string.backup_write_error))
        }
    }
    private suspend fun serialize(): String {
        val cfg = settings.current()
        val rows = db.trainingDao().getAll()
        val notes = db.dailyNoteDao().getAll()
        val root = JSONObject().put("format", "lebensleistung-backup").put("version", 1)
        val entries = JSONArray()
        rows.forEach { row -> entries.put(JSONObject().put("id", row.id).put("exercise", row.exercise)
            .put("performedAtMillis", row.performedAtMillis).put("repetitions", row.repetitions)
            .put("holdSeconds", row.holdSeconds).put("createdAtMillis", row.createdAtMillis)
            .put("updatedAtMillis", row.updatedAtMillis).put("note", row.note)) }
        val dailyNotes = JSONArray()
        notes.forEach { dailyNotes.put(JSONObject().put("date", it.date).put("note", it.note).put("updatedAtMillis", it.updatedAtMillis)) }
        root.put("entries", entries).put("dailyNotes", dailyNotes).put("settings", JSONObject().put("dailyGoal", cfg.dailyGoal)
            .put("pendingGoal", cfg.pendingGoal ?: JSONObject.NULL).put("pendingGoalDate", cfg.pendingGoalDate)
            .put("reminderEnabled", cfg.reminderEnabled).put("reminderHour", cfg.reminderHour).put("reminderMinute", cfg.reminderMinute)
            .put("paused", cfg.paused).put("exerciseIndex", cfg.exerciseIndex).put("completedDate", cfg.completedDate)
            .put("introSeen", cfg.introSeen).put("firstRepeatMask", cfg.firstRepeatMask).put("stopwatchStartedAt", cfg.stopwatchStartedAt)
            .put("stopwatchElapsedStart", cfg.stopwatchElapsedStart).put("stopwatchBootCount", cfg.stopwatchBootCount)
            .put("lastReminderDate", cfg.lastReminderDate))
        return root.toString(2)
    }

    suspend fun importReplace(uri: Uri) {
        val raw = withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IOException(context.getString(R.string.backup_read_error))
        }
        val root = JSONObject(raw)
        require(root.getString("format") == "lebensleistung-backup") { context.getString(R.string.backup_wrong_format) }
        val version = root.getInt("version")
        require(version in 1..1) { context.getString(R.string.backup_unsupported) }
        val array = root.getJSONArray("entries")
        val parsed = ArrayList<TrainingEntry>(array.length())
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            val exercise = o.getString("exercise")
            require(de.lebensleistung.app.domain.Exercise.entries.any { it.name == exercise }) { context.getString(R.string.backup_bad_exercise, i + 1) }
            val reps = o.getInt("repetitions"); val seconds = o.getLong("holdSeconds")
            require(reps >= 0 && seconds >= 0 && ((reps > 0) xor (seconds > 0))) { context.getString(R.string.backup_bad_performance, i + 1) }
            parsed += TrainingEntry(o.optString("id", UUID.randomUUID().toString()), exercise,
                o.getLong("performedAtMillis"), reps, seconds, o.optLong("createdAtMillis", o.getLong("performedAtMillis")),
                o.optLong("updatedAtMillis", o.getLong("performedAtMillis")), o.optString("note", ""))
        }
        val parsedNotes = ArrayList<DailyNote>()
        val notesArray = root.optJSONArray("dailyNotes") ?: JSONArray()
        for (i in 0 until notesArray.length()) {
            val o = notesArray.getJSONObject(i)
            val date = o.getString("date")
            require(runCatching { java.time.LocalDate.parse(date) }.isSuccess) { context.getString(R.string.backup_bad_note_date, i + 1) }
            parsedNotes += DailyNote(date, o.optString("note", ""), o.optLong("updatedAtMillis", 0))
        }
        val cfgObj = root.getJSONObject("settings")
        val pendingDate = cfgObj.optString("pendingGoalDate", "")
        require(pendingDate.isEmpty() || runCatching { java.time.LocalDate.parse(pendingDate) }.isSuccess) { context.getString(R.string.backup_bad_goal_date) }
        val importedSettings = AppSettings(dailyGoal = cfgObj.optInt("dailyGoal", 3).coerceIn(2, 5),
            pendingGoal = if (cfgObj.isNull("pendingGoal")) null else cfgObj.optInt("pendingGoal").coerceIn(2, 5),
            pendingGoalDate = pendingDate, reminderEnabled = cfgObj.optBoolean("reminderEnabled", true),
            reminderHour = cfgObj.optInt("reminderHour", 19).coerceIn(0, 23), reminderMinute = cfgObj.optInt("reminderMinute", 0).coerceIn(0, 59),
            paused = cfgObj.optBoolean("paused", false), exerciseIndex = cfgObj.optInt("exerciseIndex", 0).coerceIn(0, 3), completedDate = cfgObj.optString("completedDate", ""),
            introSeen = cfgObj.optBoolean("introSeen", true), stopwatchStartedAt = cfgObj.optLong("stopwatchStartedAt", 0),
            stopwatchElapsedStart = cfgObj.optLong("stopwatchElapsedStart", 0), stopwatchBootCount = cfgObj.optInt("stopwatchBootCount", 0),
            firstRepeatMask = cfgObj.optInt("firstRepeatMask", 0) and 15, lastReminderDate = cfgObj.optString("lastReminderDate", ""))

        // Keep a full local safety copy before replacing anything.
        withContext(Dispatchers.IO) { java.io.File(context.filesDir, "before-import-${System.currentTimeMillis()}.json").writeText(serialize(), Charsets.UTF_8) }
        db.withTransaction { db.trainingDao().deleteAll(); db.trainingDao().insertAll(parsed); db.dailyNoteDao().deleteAll(); db.dailyNoteDao().upsertAll(parsedNotes) }
        settings.restore(importedSettings)
    }
}
