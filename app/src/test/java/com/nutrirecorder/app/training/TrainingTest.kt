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
            s("Samsung Health", 1, 61),
            s("Health Connect", 120, 150, TrainingKind.RUN), // a different workout later
        )
        val kept = TrainingSummary.dedupe(list)
        assertEquals(2, kept.size)
        assertEquals("Samsung Health", kept[0].source)
        assertEquals(TrainingKind.RUN, kept[1].kind)
    }

    @Test fun smallOverlapIsNotADuplicate() {
        val kept = TrainingSummary.dedupe(listOf(s("Health Connect", 0, 60), s("Samsung Health", 50, 120, TrainingKind.RUN)))
        assertEquals(2, kept.size)
    }

    @Test fun summaryText() {
        val sum = TrainingSummary(28, listOf(s("Samsung Health", 0, 60), s("Health Connect", 1440, 1470, TrainingKind.RUN).copy(distanceM = 5000.0)), emptyList(), activeKcalPerDay = 450.0)
        val text = sum.toText()
        assertTrue(text, text.contains("2 workouts"))
        assertTrue(text, text.contains("Running"))
        assertTrue(text, text.contains("450 kcal/day"))
    }

    @Test fun samsungTypeNames() {
        assertEquals(TrainingKind.RUN, SamsungHealthSource.kindOf("TREADMILL"))
        assertEquals(TrainingKind.STRENGTH, SamsungHealthSource.kindOf("WEIGHT_MACHINE"))
        assertEquals(TrainingKind.CYCLE, SamsungHealthSource.kindOf("SPINNING"))
        assertEquals(TrainingKind.OTHER, SamsungHealthSource.kindOf("YOGA"))
    }
}
