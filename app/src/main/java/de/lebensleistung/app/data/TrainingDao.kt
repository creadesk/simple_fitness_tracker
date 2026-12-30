package de.lebensleistung.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface TrainingDao {
    @Query("SELECT * FROM training_entries ORDER BY performedAtMillis DESC") fun observeAll(): Flow<List<TrainingEntry>>
    @Query("SELECT * FROM training_entries WHERE exercise = :exercise ORDER BY performedAtMillis") fun observeExercise(exercise: String): Flow<List<TrainingEntry>>
    @Query("SELECT * FROM training_entries ORDER BY performedAtMillis DESC") suspend fun getAll(): List<TrainingEntry>
    @Query("SELECT * FROM training_entries WHERE id = :id LIMIT 1") suspend fun getById(id: String): TrainingEntry?
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insert(entry: TrainingEntry)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertAll(entries: List<TrainingEntry>)
    @Update suspend fun update(entry: TrainingEntry)
    @Delete suspend fun delete(entry: TrainingEntry)
    @Query("DELETE FROM training_entries") suspend fun deleteAll()
}

@Entity(tableName = "daily_notes")
data class DailyNote(@PrimaryKey val date: String, val note: String, val updatedAtMillis: Long)

@Dao
interface DailyNoteDao {
    @Query("SELECT * FROM daily_notes ORDER BY date DESC") fun observeAll(): Flow<List<DailyNote>>
    @Query("SELECT * FROM daily_notes ORDER BY date DESC") suspend fun getAll(): List<DailyNote>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(note: DailyNote)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertAll(notes: List<DailyNote>)
    @Query("DELETE FROM daily_notes") suspend fun deleteAll()
}

@Database(entities = [TrainingEntry::class, DailyNote::class], version = 3, exportSchema = true)
abstract class TrainingDatabase : RoomDatabase() {
    abstract fun trainingDao(): TrainingDao
    abstract fun dailyNoteDao(): DailyNoteDao
}
