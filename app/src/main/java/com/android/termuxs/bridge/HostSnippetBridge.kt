package com.android.termuxs.bridge

import android.content.Context
import androidx.room.*
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.termux.terminal.TerminalSession
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.SecureRandom

@Entity(tableName = "hosts")
data class HostEntity(
    @PrimaryKey val id: String,
    val name: String,
    val groupTag: String,
    val protocol: String, // SSH, MOSH, TELNET, LOCAL
    val hostname: String,
    val port: Int,
    val username: String,
    val keyAlias: String?,
    val startupCommand: String?
)

@Entity(tableName = "snippets")
data class SnippetEntity(
    @PrimaryKey val id: String,
    val title: String,
    val category: String,
    val command: String,
    val autoExecute: Boolean
)

@Dao
interface VaultDao {
    @Query("SELECT * FROM hosts ORDER BY groupTag, name")
    suspend fun getAllHosts(): List<HostEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertHost(host: HostEntity)

    @Query("SELECT * FROM snippets ORDER BY category, title")
    suspend fun getAllSnippets(): List<SnippetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnippet(snippet: SnippetEntity)
}

@Database(entities = [HostEntity::class, SnippetEntity::class], version = 1, exportSchema = false)
abstract class EncryptedVaultDb : RoomDatabase() {
    abstract fun vaultDao(): VaultDao

    companion object {
        fun open(context: Context, secretStore: KeystoreSecretStore): EncryptedVaultDb {
            System.loadLibrary("sqlcipher")
            val passphrase = secretStore.getOrCreateDatabasePassphrase()
            return Room.databaseBuilder(context, EncryptedVaultDb::class.java, "shelldeck_vault.db")
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .build()
        }
    }
}

/**
 * Android Keystore-backed secret store for SSH credentials, private keys, and SQLCipher DB key.
 */
class KeystoreSecretStore(context: Context) {
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs = EncryptedSharedPreferences.create(
        context,
        "shelldeck_keystore_secrets",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun saveHostPassword(hostId: String, password: String) {
        prefs.edit().putString("pwd_$hostId", password).apply()
    }

    fun getHostPassword(hostId: String): String? = prefs.getString("pwd_$hostId", null)

    fun getOrCreateDatabasePassphrase(): ByteArray {
        val existing = prefs.getString("sqlcipher_key_hex", null)
        if (existing != null) return existing.toByteArray(Charsets.UTF_8)
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val hex = raw.joinToString("") { "%02x".format(it) }
        prefs.edit().putString("sqlcipher_key_hex", hex).apply()
        return hex.toByteArray(Charsets.UTF_8)
    }
}

/**
 * Host & Snippet Injection Bridge: safely builds connection/snippet commands
 * and writes them directly into an active Termux TerminalSession.
 */
class HostSnippetBridge {
    fun connectHostInSession(host: HostEntity, session: TerminalSession, keyFilePath: String? = null) {
        val cmd = when (host.protocol.uppercase()) {
            "LOCAL" -> host.startupCommand.orEmpty()
            "MOSH" -> "mosh --ssh=\"ssh -p ${host.port}\" ${shellQuote(host.username)}@${shellQuote(host.hostname)}"
            "TELNET" -> "telnet ${shellQuote(host.hostname)} ${host.port}"
            else -> buildString {
                append("ssh ")
                if (!keyFilePath.isNullOrBlank()) append("-i ${shellQuote(keyFilePath)} ")
                append("-p ${host.port} ${shellQuote(host.username)}@${shellQuote(host.hostname)}")
                if (!host.startupCommand.isNullOrBlank()) {
                    append(" -t ${shellQuote(host.startupCommand)}")
                }
            }
        }
        if (cmd.isNotBlank()) {
            session.write("$cmd\n")
        }
    }

    fun injectSnippet(snippet: SnippetEntity, session: TerminalSession) {
        val payload = if (snippet.autoExecute) "${snippet.command}\n" else snippet.command
        session.write(payload)
    }

    private fun shellQuote(arg: String): String = "'${arg.replace("'", "'\"'\"'")}'"
}
