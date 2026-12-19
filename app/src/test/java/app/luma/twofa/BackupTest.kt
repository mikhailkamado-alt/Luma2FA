package app.luma.twofa

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class BackupTest {
    private val one = Account("Почта", "Работа 😀", "test vector".encodeToByteArray(), Algorithm.SHA512, 45, true)
    private val two = Account("Почта", "Работа 😀", "other key".encodeToByteArray())
    private val password = "testing password".toCharArray()

    private fun encoded(): ByteArray = ByteArrayOutputStream().apply { Backup.write(this, listOf(one, two), password) }.toByteArray()

    @Test fun restoresMetadataAndKeys() {
        val raw = encoded()
        val accounts = Backup.read(ByteArrayInputStream(raw), password)
        assertEquals(2, accounts.size)
        assertTrue(accounts[0].sameAs(one))
        assertTrue(accounts[0].pinned)
        assertTrue(accounts[1].sameAs(two))
        assertNotEquals(one.id, accounts[0].id)
        assertFalse(raw.decodeToString().contains("test vector"))
        assertFalse(raw.contentEquals(encoded()))
    }

    @Test fun rejectsWrongPasswordAndTampering() {
        val raw = encoded()
        assertThrows(Exception::class.java) { Backup.read(ByteArrayInputStream(raw), "other".toCharArray()) }
        raw[raw.lastIndex] = (raw.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { Backup.read(ByteArrayInputStream(raw), password) }
        assertThrows(Exception::class.java) { Backup.read(ByteArrayInputStream(raw.copyOf(15)), password) }
    }

    @Test fun rejectsInvalidHeaderBeforeDerivation() {
        val raw = encoded()
        raw[11] = 9
        assertThrows(IllegalArgumentException::class.java) { Backup.read(ByteArrayInputStream(raw), password) }
        raw[11] = 1
        raw[12] = 127
        assertThrows(IllegalArgumentException::class.java) { Backup.read(ByteArrayInputStream(raw), password) }
    }

    @Test fun mergeKeepsSameNamesWithDifferentSecretsAndDropsExactDuplicates() {
        val plan = compareImport(listOf(one), listOf(one, two, two))
        assertEquals(2, plan.duplicates)
        assertEquals(listOf(two), plan.additions)
    }
}
