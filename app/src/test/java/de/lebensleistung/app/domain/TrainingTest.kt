package de.lebensleistung.app.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import de.lebensleistung.app.data.AppSettings

class TrainingTest {
    @Test fun incompleteDayDoesNotAdvanceAndNewDayResetsCount() {
        val d1 = LocalDate.parse("2026-01-01")
        val d2 = d1.plusDays(1)
        val state = RotationState(Exercise.WIDE_PUSH_UP, 0, d1, 3)
        val afterTwo = TrainingRotation.record(TrainingRotation.record(state, d1, 3), d1, 3)
        assertEquals(Exercise.WIDE_PUSH_UP, afterTwo.exercise)
        assertEquals(1, TrainingRotation.record(afterTwo, d2, 3).completedToday)
    }

    @Test fun goalAdvancesOnlyOnNextActiveDay() {
        val date = LocalDate.parse("2026-01-01")
        val tomorrow = date.plusDays(1)
        var state = RotationState(Exercise.WIDE_PUSH_UP, 0, date, 2)
        state = TrainingRotation.record(state, date, 2)
        state = TrainingRotation.record(state, date, 2)
        assertEquals(Exercise.WIDE_PUSH_UP, state.exercise)
        assertEquals(Exercise.CLOSE_PUSH_UP, TrainingRotation.record(state, tomorrow, 2).exercise)
    }

    @Test fun goalOptionsAndChangesAreDateScoped() {
        val d = LocalDate.parse("2026-02-01")
        for (goal in 2..5) {
            var state = RotationState(Exercise.WIDE_PUSH_UP, 0, d, goal)
            repeat(goal) { state = TrainingRotation.record(state, d, goal) }
            assertEquals(Exercise.WIDE_PUSH_UP, state.exercise)
            assertEquals(goal, state.completedToday)
            assertEquals(Exercise.CLOSE_PUSH_UP, TrainingRotation.record(state, d.plusDays(1), goal).exercise)
        }
    }

    @Test fun multipleIncompleteDaysKeepSameExerciseAndDoNotCarryCount() {
        val d = LocalDate.parse("2026-03-01")
        val s1 = TrainingRotation.record(RotationState(Exercise.PULL_UP_OVERHAND, 0, d, 4), d, 4)
        val s2 = TrainingRotation.record(s1, d.plusDays(1), 4)
        val s3 = TrainingRotation.record(s2, d.plusDays(2), 4)
        assertEquals(Exercise.PULL_UP_OVERHAND, s3.exercise)
        assertEquals(1, s3.completedToday)
    }

    @Test fun fullCycleReturnsToFirstExercise() {
        val d = LocalDate.parse("2026-04-01")
        var state = RotationState(Exercise.WIDE_PUSH_UP, 0, d, 2)
        repeat(5) { cycle ->
            val date = d.plusDays(cycle.toLong())
            if (cycle > 0) state = TrainingRotation.record(state, date, 2)
            repeat(2) { state = TrainingRotation.record(state, date, 2) }
        }
        assertEquals(Exercise.WIDE_PUSH_UP, state.exercise)
    }

    @Test fun laterGoalChangeDoesNotRewriteDayAlreadyInProgress() {
        val date = LocalDate.parse("2026-05-01")
        val state = RotationState(Exercise.CLOSE_PUSH_UP, 2, date, 3)
        assertEquals(Exercise.CLOSE_PUSH_UP, TrainingRotation.record(state, date, 5).exercise)
        assertEquals(3, TrainingRotation.record(state, date, 5).goal)
    }

    @Test fun durationIsHoursMinutesSeconds() { assertEquals("02:34:18", formatDuration(9258)) }

    @Test fun changedDailyGoalStartsOnFollowingDate() {
        val today = LocalDate.parse("2026-06-02")
        val settings = AppSettings(dailyGoal = 3, pendingGoal = 5, pendingGoalDate = today.plusDays(1).toString())
        assertEquals(3, settings.goalFor(today))
        assertEquals(5, settings.goalFor(today.plusDays(1)))
    }
}
