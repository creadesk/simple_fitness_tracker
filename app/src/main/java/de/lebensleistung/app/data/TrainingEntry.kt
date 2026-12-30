package de.lebensleistung.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "training_entries")
data class TrainingEntry(
    @PrimaryKey val id: String,
    val exercise: String,
    val performedAtMillis: Long,
    val repetitions: Int,
    val holdSeconds: Long,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val note: String = ""
) {
    init { require(repetitions >= 0 && holdSeconds >= 0); require((repetitions > 0) xor (holdSeconds > 0)) }
}
