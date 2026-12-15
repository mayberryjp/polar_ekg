package io.github.mayberryjp.polarpaper

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SessionExportTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun edfPreservesEverySampleItsGapAndSameTimeEventAnnotations() {
        val samples = listOf(EcgPoint(1_000_000_000L, 1000), EcgPoint(1_007_692_307L, -500), EcgPoint(3_000_000_000L, 300))
        val summary = SessionSummary(1, 1_767_225_600_123L, 2000, "TEST", 130, "Completed", 3, Metrics())
        val events = listOf(
            ReviewEvent(EventKind.MARKER, samples.first().sensorNs, detail = "Test marker"),
            ReviewEvent(EventKind.IRREGULAR, samples.first().sensorNs, 1_000_000_000, "Test review flag"),
        )
        val file = temporary.newFile("test.edf")
        writeSessionEdf(file, summary, EcgRange(samples.first().sensorNs, samples.last().sensorNs), events, -500, 1000, samples.asSequence())
        val bytes = file.readBytes()
        fun field(offset: Int, length: Int) = String(bytes, offset, length, Charsets.US_ASCII).trim()
        assertEquals("EDF+D", field(192, 44))
        assertEquals(3, field(236, 8).toInt())
        assertEquals(2, field(252, 4).toInt())
        assertEquals(1, field(688, 8).toInt())
        val recordBytes = 2 + field(696, 8).toInt() * 2
        assertEquals(768 + 3 * recordBytes, bytes.size)
        samples.forEachIndexed { index, sample ->
            assertEquals(sample.microVolts, ByteBuffer.wrap(bytes, 768 + index * recordBytes, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
        }
        val firstAnnotations = String(bytes, 770, recordBytes - 2, Charsets.US_ASCII)
        assertTrue(firstAnnotations.contains("+0.123\u0014\u0014\u0000"))
        assertTrue(firstAnnotations.contains("UNVALIDATED"))
        assertTrue(firstAnnotations.contains("MARK"))
        assertTrue(firstAnnotations.contains("IRREG?"))
        val lastAnnotations = String(bytes, 770 + 2 * recordBytes, recordBytes - 2, Charsets.US_ASCII)
        assertTrue(lastAnnotations.contains("+2.123\u0014\u0014\u0000"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun edfRejectsOverlappingTimestampsInsteadOfFabricatingAContinuousSignal() {
        val summary = SessionSummary(1, 1_767_225_600_000L, 1000, "TEST", 130, "Completed", 2, Metrics())
        writeSessionEdf(temporary.newFile(), summary, EcgRange(0, 100), emptyList(), 0, 1,
            sequenceOf(EcgPoint(0, 0), EcgPoint(100, 1)))
    }
}
