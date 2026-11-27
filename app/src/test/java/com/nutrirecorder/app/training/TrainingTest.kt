package com.nutrirecorder.app.training

import com.nutrirecorder.app.health.SamsungHealthSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TrainingTest {
    private val t0 = Instant.parse("2026-11-20T18:00:00Z")
    private fun s(source: String, startMin: Long, endMin: Long, kind: TrainingKind = TrainingKind.STRENGTH) =
        TrainingSession(source, t0.plusSeconds(startMin * 60), t0.plusSeconds(endMin * 60), kind, "$source session")

    @Test fun overlappingCopiesKeepRicherSource() {
        val list = listOf(
            s("Health Connect", 0, 60),
            s("LiftTracker", 2, 58),
            s("Samsung Health", 1, 61),
            s("Health Connect", 120, 150, TrainingKind.RUN), // a different workout later
        )
        val kept = TrainingSummary.dedupe(list)
        assertEquals(2, kept.size)
        assertEquals("LiftTracker", kept[0].source)
        assertEquals(TrainingKind.RUN, kept[1].kind)
    }

    @Test fun smallOverlapIsNotADuplicate() {
        val kept = TrainingSummary.dedupe(listOf(s("Health Connect", 0, 60), s("Samsung Health", 50, 120, TrainingKind.RUN)))
        assertEquals(2, kept.size)
    }

    @Test fun summaryText() {
        val sum = TrainingSummary(28, listOf(s("LiftTracker", 0, 60), s("Health Connect", 1440, 1470, TrainingKind.RUN).copy(distanceM = 5000.0)), emptyList(), activeKcalPerDay = 450.0)
        val text = sum.toText()
        assertTrue(text, text.contains("2 workouts"))
        assertTrue(text, text.contains("Running"))
        assertTrue(text, text.contains("450 kcal/day"))
    }

    @Test fun liftTrackerExportParsing() {
        val json = """
            {"schemaVersion":1,"app":"Lift Tracker","workouts":[
              {"id":"a","title":"Push day","startTimeEpochSeconds":${t0.epochSecond},"endTimeEpochSeconds":${t0.epochSecond + 3600},
               "durationSeconds":3600,"totalVolumeKg":8200.5,"completedSets":18,"caloriesKcal":310,"archived":false},
              {"id":"b","title":"Old","startTimeEpochSeconds":${t0.epochSecond - 86400 * 60},"endTimeEpochSeconds":${t0.epochSecond - 86400 * 60 + 3000},"archived":false},
              {"id":"c","title":"Archived","startTimeEpochSeconds":${t0.epochSecond},"endTimeEpochSeconds":${t0.epochSecond + 100},"archived":true}
            ],"routines":[]}
        """.trimIndent()
        val list = CompanionParsers.liftTracker(json, t0.minusSeconds(86400 * 28))
        assertEquals(1, list.size)
        assertEquals("Push day", list[0].title)
        assertEquals(8200.5, list[0].volumeKg!!, 0.0)
        assertEquals(18, list[0].sets)
        assertEquals(310.0, list[0].kcal!!, 0.0)
    }

    @Test fun runAnalyzerExportParsing() {
        val json = """{"schemaVersion":1,"runs":[{"title":"Easy run","startTimeEpochSeconds":${t0.epochSecond},"endTimeEpochSeconds":${t0.epochSecond + 1800},"distanceMeters":5200,"caloriesKcal":350}],
            "workouts":[{"type":"CYCLING","startTimeEpochSeconds":${t0.epochSecond + 7200},"durationSeconds":3600}]}"""
        val list = CompanionParsers.runAnalyzer(json, t0.minusSeconds(3600))
        assertEquals(2, list.size)
        assertEquals(TrainingKind.RUN, list[0].kind)
        assertEquals(5200.0, list[0].distanceM!!, 0.0)
        assertEquals(TrainingKind.CYCLE, list[1].kind)
    }

    @Test fun samsungTypeNames() {
        assertEquals(TrainingKind.RUN, SamsungHealthSource.kindOf("TREADMILL"))
        assertEquals(TrainingKind.STRENGTH, SamsungHealthSource.kindOf("WEIGHT_MACHINE"))
        assertEquals(TrainingKind.CYCLE, SamsungHealthSource.kindOf("SPINNING"))
        assertEquals(TrainingKind.OTHER, SamsungHealthSource.kindOf("YOGA"))
    }
}
