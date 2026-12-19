package app.luma.twofa

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Entity(tableName = "accounts")
internal class Entry(
    @PrimaryKey val id: String,
    val name: String,
    val label: String,
    val algorithm: String,
    val period: Int,
    val pinned: Boolean,
    val iv: ByteArray,
    val encrypted: ByteArray
)

@Dao
internal interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY rowid") suspend fun entries(): List<Entry>
    @Insert suspend fun add(entries: List<Entry>)
    @Query("UPDATE accounts SET name=:name, label=:label, pinned=:pinned WHERE id=:id")
    suspend fun rename(id: String, name: String, label: String, pinned: Boolean): Int
    @Query("DELETE FROM accounts WHERE id=:id") suspend fun remove(id: String): Int
}

@Database(entities = [Entry::class], version = 1, exportSchema = true)
internal abstract class VaultDatabase : RoomDatabase() {
    abstract fun entries(): AccountDao

    companion object {
        @Volatile private var instance: VaultDatabase? = null
        fun get(context: Context): VaultDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, VaultDatabase::class.java, "accounts.db")
                .build().also { instance = it }
        }
    }
}

internal class Vault(context: Context) {
    private val dao by lazy { VaultDatabase.get(context).entries() }
    private val alias = "Luma2FA.local.v1"
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun key(create: Boolean): SecretKey = synchronized(keyLock) {
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }

    private fun binding(id: String, algorithm: String, period: Int) = "$id/$algorithm/$period".encodeToByteArray()

    suspend fun load(): List<Account> {
        val records = dao.entries()
        if (records.isEmpty()) return emptyList()
        val key = key(false)
        val loaded = ArrayList<Account>(records.size)
        try {
            for (record in records) {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, record.iv))
                cipher.updateAAD(binding(record.id, record.algorithm, record.period))
                val raw = cipher.doFinal(record.encrypted)
                try {
                    loaded += Account(record.name, record.label, raw, Algorithm.valueOf(record.algorithm),
                        record.period, record.pinned, record.id).valid()
                } catch (e: Exception) {
                    raw.fill(0)
                    throw e
                }
            }
            return loaded
        } catch (e: Exception) {
            loaded.forEach { it.key.fill(0) }
            throw e
        }
    }

    suspend fun add(accounts: List<Account>, empty: Boolean) {
        val key = key(empty)
        // Room's generated list insert is atomic.
        dao.add(accounts.map { account ->
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(binding(account.id, account.algorithm.name, account.period))
            Entry(account.id, account.name, account.label, account.algorithm.name, account.period,
                account.pinned, cipher.iv, cipher.doFinal(account.key))
        })
    }

    suspend fun rename(account: Account) {
        check(dao.rename(account.id, account.name, account.label, account.pinned) == 1)
    }

    suspend fun remove(account: Account) {
        check(dao.remove(account.id) == 1)
    }

    private companion object { val keyLock = Any() }
}
