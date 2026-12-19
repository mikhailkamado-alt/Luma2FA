package app.luma.twofa

import java.io.*
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal object Backup {
    const val MAX_ACCOUNTS = 2000
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val ROUNDS = 600_000
    private const val HEADER = 8 + 4 + 4 + 16 + 12
    private val magic = "LUMA2FA!".encodeToByteArray()
    private val random = SecureRandom()

    fun write(output: OutputStream, accounts: List<Account>, password: CharArray) {
        require(accounts.size <= MAX_ACCOUNTS)
        val salt = ByteArray(16).also(random::nextBytes)
        val nonce = ByteArray(12).also(random::nextBytes)
        val head = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply { write(magic); writeInt(1); writeInt(ROUNDS); write(salt); write(nonce) }
        }.toByteArray()
        val plain = WipeableBuffer()
        try {
            val stream = DataOutputStream(plain)
            stream.writeInt(accounts.size)
            for (account in accounts) {
                account.valid()
                stream.writeUTF(account.name)
                stream.writeUTF(account.label)
                stream.writeUTF(account.algorithm.name)
                stream.writeInt(account.period)
                stream.writeBoolean(account.pinned)
                stream.writeInt(account.key.size)
                stream.write(account.key)
            }
            val cipher = cipher(Cipher.ENCRYPT_MODE, password, salt, nonce, ROUNDS, head)
            val encrypted = plain.encrypt(cipher)
            output.write(head)
            output.write(encrypted)
            output.flush()
        } finally { plain.wipe() }
    }

    fun read(input: InputStream, password: CharArray): List<Account> {
        val source = DataInputStream(input.buffered())
        val header = ByteArray(HEADER).also(source::readFully)
        val metadata = DataInputStream(ByteArrayInputStream(header))
        val tag = ByteArray(magic.size).also(metadata::readFully)
        require(magic.contentEquals(tag) && metadata.readInt() == 1) { "Формат файла не поддерживается" }
        val iterations = metadata.readInt()
        require(iterations in 100_000..1_000_000) { "Некорректные параметры резервной копии" }
        val salt = ByteArray(16).also(metadata::readFully)
        val nonce = ByteArray(12).also(metadata::readFully)
        val data = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val size = source.read(buffer)
            if (size < 0) break
            require(data.size() + size <= MAX_BYTES) { "Файл слишком большой" }
            data.write(buffer, 0, size)
        }
        require(data.size() >= 20)
        val cipher = cipher(Cipher.DECRYPT_MODE, password, salt, nonce, iterations, header)
        val plain = cipher.doFinal(data.toByteArray())
        val result = mutableListOf<Account>()
        try {
            val reader = DataInputStream(ByteArrayInputStream(plain))
            val count = reader.readInt()
            require(count in 0..MAX_ACCOUNTS)
            repeat(count) {
                val name = reader.readUTF()
                val label = reader.readUTF()
                val algorithm = Algorithm.valueOf(reader.readUTF())
                val period = reader.readInt()
                val pinned = reader.readBoolean()
                val length = reader.readInt()
                require(length in 1..128)
                val bytes = ByteArray(length)
                try {
                    reader.readFully(bytes)
                    result += Account(name, label, bytes, algorithm, period, pinned).valid()
                } catch (e: Exception) {
                    bytes.fill(0)
                    throw e
                }
            }
            require(reader.read() == -1)
            return result
        } catch (e: Exception) {
            result.forEach { it.key.fill(0) }
            throw e
        } finally { plain.fill(0) }
    }

    private fun cipher(mode: Int, password: CharArray, salt: ByteArray, nonce: ByteArray,
                       iterations: Int, header: ByteArray): Cipher {
        require(password.size in 1..256)
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return try {
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                    updateAAD(header)
                }
            } finally { key.fill(0) }
        } finally { spec.clearPassword() }
    }

    private class WipeableBuffer : ByteArrayOutputStream() {
        fun encrypt(cipher: Cipher): ByteArray = cipher.doFinal(buf, 0, count)
        fun wipe() { buf.fill(0); reset() }
    }
}

internal data class ImportPreview(val additions: List<Account>, val duplicates: Int)

internal fun compareImport(existing: List<Account>, incoming: List<Account>): ImportPreview {
    // Use fixed-size fingerprints to avoid pairwise comparisons and hash collisions on names.
    val hasher = MessageDigest.getInstance("SHA-256")
    fun signature(account: Account): String {
        val keyHash = hasher.digest(account.key).joinToString("") { "%02x".format(it) }
        return listOf(account.name, account.label, account.algorithm.name, account.period.toString(), keyHash)
            .joinToString("\u0000")
    }
    val seen = existing.mapTo(HashSet(), ::signature)
    val additions = incoming.filter { seen.add(signature(it)) }
    require(existing.size + additions.size <= Backup.MAX_ACCOUNTS) { "Слишком много аккаунтов" }
    return ImportPreview(additions, incoming.size - additions.size)
}
