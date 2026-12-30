package de.lebensleistung.app.domain

import de.lebensleistung.app.R
import java.time.LocalDate

enum class Exercise(val titleRes: Int, val cueRes: Int) {
    WIDE_PUSH_UP(R.string.exercise_wide, R.string.cue_wide),
    CLOSE_PUSH_UP(R.string.exercise_close, R.string.cue_close),
    PULL_UP_OVERHAND(R.string.exercise_overhand, R.string.cue_overhand),
    PULL_UP_UNDERHAND(R.string.exercise_underhand, R.string.cue_underhand);

    fun next() = entries[(ordinal + 1) % entries.size]
}

data class RotationState(val exercise: Exercise, val completedToday: Int, val day: LocalDate, val goal: Int)

/** Each date starts at zero; an exercise advances once, only when that date's goal is met. */
object TrainingRotation {
    fun record(state: RotationState, date: LocalDate, goalForDate: Int): RotationState {
        require(goalForDate in 2..5)
        val advanced = state.day.isBefore(date) && state.completedToday >= state.goal
        val exercise = if (advanced) state.exercise.next() else state.exercise
        val count = if (state.day == date) state.completedToday else 0
        val activeGoal = if (state.day == date) state.goal else goalForDate
        return RotationState(exercise, count + 1, date, activeGoal)
    }
}

data class ExerciseStats(val repetitions: Int, val holdSeconds: Long, val bestReps: Int, val bestHoldSeconds: Long, val sessions: Int)
fun formatDuration(totalSeconds: Long): String {
    val h = totalSeconds / 3600; val m = (totalSeconds % 3600) / 60; val s = totalSeconds % 60
    return "%02d:%02d:%02d".format(h, m, s)
}
