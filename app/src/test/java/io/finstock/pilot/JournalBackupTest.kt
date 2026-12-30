package io.finstock.pilot

import org.junit.Assert.*
import org.junit.Test

class JournalBackupTest {
    private val rows = listOf(Entry("1", "2026-12-30", "Кофе ☕", -12550, 0, 0),
        Entry("2", "2026-12-30", "Обмен", -830000, 10000, 2))
    private val code = JournalBackup.recoveryCode()

    @Test fun roundTrip() {
        for (r in listOf(rows, emptyList())) {
            val bytes = JournalBackup.seal(r, code)
            assertFalse(bytes.contentEquals(JournalBackup.seal(r, code)))
            assertEquals(r, JournalBackup.open(JournalBackup.readBounded(bytes.inputStream()), code))
        }
    }

    @Test fun rejectDamageAndWrongCode() {
        val bytes = JournalBackup.seal(rows, code)
        for (invalid in listOf(bytes.copyOf(0), bytes.copyOf(10), bytes.copyOf(bytes.size - 1),
            bytes + 0.toByte(), bytes.clone().apply { this[0] = 0 },
            bytes.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })) {
            assertTrue(runCatching { JournalBackup.open(invalid, code) }.isFailure)
        }
        for (key in listOf("", "1234", JournalBackup.recoveryCode())) {
            assertTrue(runCatching { JournalBackup.open(bytes, key) }.isFailure)
        }
    }

    @Test fun rejectDuplicateDateAndSize() {
        for (bad in listOf(rows + rows, listOf(rows.first().copy(day = "2026-02-31")),
            listOf(rows.first().copy(category = "x".repeat(1025))))) {
            assertTrue(runCatching { JournalBackup.seal(bad, code) }.isFailure)
        }
        val huge = ByteArray(JournalBackup.MAX_BYTES + 1)
        assertTrue(runCatching { JournalBackup.readBounded(huge.inputStream()) }.isFailure)
    }
}
