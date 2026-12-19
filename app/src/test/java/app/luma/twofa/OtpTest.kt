package app.luma.twofa

import org.junit.Assert.*
import org.junit.Test

class OtpTest {
    @Test fun appendixB() {
        val times = listOf(59L, 1111111109L, 1111111111L, 1234567890L, 2000000000L, 20000000000L)
        val seed = "1234567890123456789012345678901234567890123456789012345678901234"
        val vectors = listOf(
            listOf("94287082", "07081804", "14050471", "89005924", "69279037", "65353130"),
            listOf("46119246", "68084774", "67062674", "91819424", "90698825", "77737706"),
            listOf("90693936", "25091201", "99943326", "93441116", "38618901", "47863826")
        )
        Algorithm.entries.forEachIndexed { index, algorithm ->
            val account = Account("RFC", "", seed.take(listOf(20, 32, 64)[index]).encodeToByteArray(), algorithm)
            times.forEachIndexed { i, time ->
                assertEquals(vectors[index][i], otp(account, counter(time, 30), 8))
                assertEquals(vectors[index][i].takeLast(6), otp(account, counter(time, 30)))
            }
        }
    }

    @Test fun periodsAndLeadingZero() {
        val account = Account("RFC", "", "12345678901234567890".encodeToByteArray())
        assertEquals("081804", otp(account, counter(1111111109L, 30)))
        assertEquals(1L, counter(39, 20))
        assertEquals(2L, counter(40, 20))
        assertEquals(1, remaining(39, 20))
        assertEquals(20, remaining(40, 20))
    }

    @Test fun base32NormalizesSpacesAndPadding() {
        assertArrayEquals("foo".encodeToByteArray(), base32("mZx W6==="))
        assertArrayEquals("foobar".encodeToByteArray(), base32("MZXW6YTBOI"))
        listOf("", "M", "MZ", "MZ!W6", "MZXW6=", "MZXW63==", "00000000").forEach {
            assertThrows(IllegalArgumentException::class.java) { base32(it) }
        }
    }

    @Test fun importsQrParametersAndUnicode() {
        val account = fromQr("otpauth://totp/Luma%20QR:mail%2Btest?secret=MZXW6&issuer=Luma%20QR&algorithm=SHA512&period=45&digits=6")
        assertEquals("Luma QR", account.name)
        assertEquals("mail+test", account.label)
        assertEquals(45, account.period)
        assertEquals(Algorithm.SHA512, account.algorithm)
        assertArrayEquals("foo".encodeToByteArray(), account.key)
        val default = fromQr("otpauth://totp/Name?secret=MZXW6")
        assertEquals(30, default.period)
        assertEquals(Algorithm.SHA1, default.algorithm)
        assertEquals("", default.label)
    }

    @Test fun rejectsUnsupportedQr() {
        val base = "otpauth://totp/Name?secret=MZXW6"
        listOf("https://example.test", "otpauth://hotp/Name?secret=MZXW6", "otpauth://totp/Name?secret=?",
            "$base&digits=8", "$base&period=0", "$base&period=3601", "$base&algorithm=MD5", "$base&SECRET=MY")
            .forEach { assertThrows(IllegalArgumentException::class.java) { fromQr(it) } }
    }
}
