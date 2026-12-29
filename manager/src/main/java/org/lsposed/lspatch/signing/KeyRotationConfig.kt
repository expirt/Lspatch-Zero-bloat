package org.lsposed.lspatch.signing

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.lsposed.patch.KeystoreSpec
import java.io.File
import java.util.UUID

/**
 * Persistent global signing key & uncapped APK v3 key-rotation configuration used across LSPatch.
 *
 * When enabled, every app patched, retargeted, or unpatched in LSPatch automatically signs
 * with the configured global keystore (supporting BKS v1/v2, JKS, PKCS12, and `.keystore`),
 * and automatically attaches the v3 rotation lineage when a lineage file is present.
 */
class KeyRotationConfig private constructor(private val context: Context) {

    data class ChainKeyItem(
        val id: String,
        val fileName: String,
        val alias: String,
        val password: String,
        val format: String,
        val sha1: String,
    )

    private val gson = Gson()
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val dir: File
        get() = File(context.applicationContext.filesDir, "key_rotation").apply {
            if (!exists()) mkdirs()
        }

    val primaryKeystoreFile: File get() = File(dir, "primary.ks")
    val oldKeystoreFile: File get() = File(dir, "old.ks")
    val lineageFile: File get() = File(dir, "signing.lineage")

    fun chainFile(id: String): File = File(dir, "chain_$id.ks")

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _summary = MutableStateFlow(prefs.getString(KEY_SUMMARY, "") ?: "")
    val summary: StateFlow<String> = _summary.asStateFlow()

    private val _chain = MutableStateFlow(loadChain())
    val chain: StateFlow<List<ChainKeyItem>> = _chain.asStateFlow()

    var primaryName: String
        get() = prefs.getString(KEY_PRIMARY_NAME, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PRIMARY_NAME, v).apply()

    var primaryAlias: String
        get() = prefs.getString(KEY_PRIMARY_ALIAS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PRIMARY_ALIAS, v).apply()

    var primaryPass: String
        get() = prefs.getString(KEY_PRIMARY_PASS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PRIMARY_PASS, v).apply()

    var primaryFormat: String
        get() = prefs.getString(KEY_PRIMARY_FORMAT, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PRIMARY_FORMAT, v).apply()

    var pendingOldAlias: String
        get() = prefs.getString(KEY_PENDING_OLD_ALIAS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PENDING_OLD_ALIAS, v).apply()

    var pendingOldPass: String
        get() = prefs.getString(KEY_PENDING_OLD_PASS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PENDING_OLD_PASS, v).apply()

    /** Saves the final keystore file bytes immediately even before password validation. */
    fun savePrimaryFileOnly(bytes: ByteArray, fileName: String) {
        primaryKeystoreFile.writeBytes(bytes)
        primaryName = fileName
    }

    /** Adds an old keystore file immediately even before password validation. */
    fun addChainKeyRaw(bytes: ByteArray, fileName: String, alias: String, pass: String): ChainKeyItem {
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        chainFile(id).writeBytes(bytes)
        val item = ChainKeyItem(
            id = id,
            fileName = fileName,
            alias = alias,
            password = pass,
            format = guessFormatFromName(fileName),
            sha1 = "",
        )
        saveChain(_chain.value + item)
        return item
    }

    fun updateChainKey(id: String, alias: String, pass: String, format: String? = null, sha1: String? = null) {
        val next = _chain.value.map { item ->
            if (item.id == id) {
                item.copy(
                    alias = alias,
                    password = pass,
                    format = format ?: item.format,
                    sha1 = sha1 ?: item.sha1,
                )
            } else item
        }
        saveChain(next)
    }

    private fun guessFormatFromName(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".bks") -> "BKS"
            lower.endsWith(".jks") -> "JKS"
            lower.endsWith(".p12") || lower.endsWith(".pfx") -> "PKCS12"
            else -> "AUTO"
        }
    }

    var oldName: String
        get() = prefs.getString(KEY_OLD_NAME, "") ?: ""
        set(v) = prefs.edit().putString(KEY_OLD_NAME, v).apply()

    var oldAlias: String
        get() = prefs.getString(KEY_OLD_ALIAS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_OLD_ALIAS, v).apply()

    var oldPass: String
        get() = prefs.getString(KEY_OLD_PASS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_OLD_PASS, v).apply()

    private fun loadChain(): List<ChainKeyItem> {
        val raw = prefs.getString(KEY_CHAIN_JSON, null) ?: return emptyList()
        return runCatching {
            val type = object : TypeToken<List<ChainKeyItem>>() {}.type
            gson.fromJson<List<ChainKeyItem>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun saveChain(list: List<ChainKeyItem>) {
        _chain.value = list
        prefs.edit().putString(KEY_CHAIN_JSON, gson.toJson(list)).apply()
    }

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    }

    fun updateSummary(text: String) {
        _summary.value = text
        prefs.edit().putString(KEY_SUMMARY, text).apply()
    }

    fun savePrimaryKeystore(bytes: ByteArray, fileName: String, alias: String, pass: String): KeyRotationEngine.LoadedSigner {
        val signer = KeyRotationEngine.loadSigner(bytes, "", pass, alias, pass)
        primaryKeystoreFile.writeBytes(bytes)
        primaryName = fileName
        primaryAlias = signer.alias
        primaryPass = pass
        primaryFormat = signer.format
        return signer
    }

    fun saveOldKeystore(bytes: ByteArray, fileName: String, alias: String, pass: String): KeyRotationEngine.LoadedSigner {
        val signer = KeyRotationEngine.loadSigner(bytes, "", pass, alias, pass)
        oldKeystoreFile.writeBytes(bytes)
        oldName = fileName
        oldAlias = signer.alias
        oldPass = pass
        return signer
    }

    fun clearOldKeystore() {
        if (oldKeystoreFile.exists()) oldKeystoreFile.delete()
        oldName = ""
        oldAlias = ""
        oldPass = ""
    }

    /** Adds a key to the uncapped rotation chain (unlimited length). */
    fun addChainKey(bytes: ByteArray, fileName: String, alias: String, pass: String): ChainKeyItem {
        val signer = KeyRotationEngine.loadSigner(bytes, "", pass, alias, pass)
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        chainFile(id).writeBytes(bytes)
        val item = ChainKeyItem(
            id = id,
            fileName = fileName,
            alias = signer.alias,
            password = pass,
            format = signer.format,
            sha1 = KeyRotationEngine.formatDigest(signer.cert.encoded, "SHA-1"),
        )
        saveChain(_chain.value + item)
        return item
    }

    fun removeChainKey(id: String) {
        chainFile(id).delete()
        saveChain(_chain.value.filterNot { it.id == id })
    }

    fun clearChain() {
        for (item in _chain.value) {
            chainFile(item.id).delete()
        }
        saveChain(emptyList())
    }

    fun saveLineage(bytes: ByteArray) {
        lineageFile.writeBytes(bytes)
        updateSummary(KeyRotationEngine.describeLineage(bytes))
    }

    fun clearLineage() {
        if (lineageFile.exists()) lineageFile.delete()
        updateSummary("")
    }

    fun resetToBuiltIn() {
        setEnabled(false)
        if (primaryKeystoreFile.exists()) primaryKeystoreFile.delete()
        primaryName = ""
        primaryAlias = ""
        primaryPass = ""
        primaryFormat = ""
        clearOldKeystore()
        clearChain()
        clearLineage()
    }

    fun hasPrimary(): Boolean = primaryKeystoreFile.exists() && primaryKeystoreFile.length() > 0L
    fun hasOld(): Boolean = oldKeystoreFile.exists() && oldKeystoreFile.length() > 0L
    fun hasLineage(): Boolean = lineageFile.exists() && lineageFile.length() > 0L
    fun hasActiveGlobalKey(): Boolean = _enabled.value && hasPrimary()
    fun hasActiveLineageRotation(): Boolean = _enabled.value && hasPrimary() && hasLineage()

    /**
     * Returns the effective global [KeystoreSpec] when enabled, otherwise falls back to [fallback].
     */
    fun effectiveKeystoreSpec(fallback: KeystoreSpec): KeystoreSpec {
        return if (hasActiveGlobalKey()) {
            KeystoreSpec.of(primaryKeystoreFile, primaryPass, primaryAlias, primaryPass)
        } else {
            fallback
        }
    }

    /**
     * Builds an uncapped v3 lineage from the chain keys (#1 -> #2 -> ... -> #N),
     * automatically setting the oldest key as previous signer and the newest as global primary!
     */
    fun buildUncappedLineageFromChain(): String {
        val items = _chain.value
        require(items.size >= 2) { "Add at least 2 keys to the rotation chain" }
        val signers = items.map { item ->
            val f = chainFile(item.id)
            require(f.exists()) { "Missing keystore file for ${item.fileName}" }
            KeyRotationEngine.loadSigner(f.readBytes(), item.format, item.password, item.alias, item.password)
        }
        KeyRotationEngine.createLineageChain(signers, lineageFile)

        // Promote first key to old (for v1+v2 alongside v3) and last key to active global primary
        val first = items.first()
        val last = items.last()
        oldKeystoreFile.writeBytes(chainFile(first.id).readBytes())
        oldName = first.fileName
        oldAlias = first.alias
        oldPass = first.password

        primaryKeystoreFile.writeBytes(chainFile(last.id).readBytes())
        primaryName = last.fileName
        primaryAlias = last.alias
        primaryPass = last.password
        primaryFormat = last.format

        val desc = KeyRotationEngine.describeLineage(lineageFile.readBytes())
        updateSummary(desc)
        return desc
    }

    /**
     * Extends an existing imported `.lineage` with the current chain keys (append-only, uncapped).
     * Requires the current primary keystore to match the last signer currently inside the lineage.
     */
    fun extendExistingLineageWithChain(): String {
        require(hasLineage()) { "Import or build a .lineage first" }
        require(hasPrimary()) { "Set the current last signer as Primary Keystore first" }
        val items = _chain.value
        require(items.isNotEmpty()) { "Add at least 1 new key to the chain to append" }

        val currentLast = KeyRotationEngine.loadSigner(
            primaryKeystoreFile.readBytes(), primaryFormat, primaryPass, primaryAlias, primaryPass
        )
        val newSigners = items.map { item ->
            val f = chainFile(item.id)
            require(f.exists()) { "Missing keystore file for ${item.fileName}" }
            KeyRotationEngine.loadSigner(f.readBytes(), item.format, item.password, item.alias, item.password)
        }
        KeyRotationEngine.extendLineageChain(lineageFile.readBytes(), currentLast, newSigners, lineageFile)

        val newest = items.last()
        primaryKeystoreFile.writeBytes(chainFile(newest.id).readBytes())
        primaryName = newest.fileName
        primaryAlias = newest.alias
        primaryPass = newest.password
        primaryFormat = newest.format

        val desc = KeyRotationEngine.describeLineage(lineageFile.readBytes())
        updateSummary(desc)
        return desc
    }

    fun signAndVerifyApk(inputApk: File, outputApk: File): String {
        require(hasPrimary()) { "Primary keystore is not configured" }
        val req = KeyRotationEngine.SignRequest()
        req.inputApk = inputApk
        req.outputApk = outputApk
        req.primarySigner = KeyRotationEngine.loadSigner(
            primaryKeystoreFile.readBytes(), primaryFormat, primaryPass, primaryAlias, primaryPass
        )
        if (hasOld()) {
            req.oldSigner = KeyRotationEngine.loadSigner(
                oldKeystoreFile.readBytes(), "", oldPass, oldAlias, oldPass
            )
        }
        if (hasLineage()) {
            req.lineageBytes = lineageFile.readBytes()
        }
        return KeyRotationEngine.signAndVerify(req)
    }

    /**
     * When global rotation lineage is enabled, re-signs each produced APK with the full v3
     * lineage chain (v1+v2+v3 if oldest signer present, else v3-only for Android 9+).
     */
    fun applyIfEnabled(apks: List<File>, onLog: ((String) -> Unit)? = null) {
        if (!hasActiveLineageRotation()) return
        for (apk in apks) {
            val tmp = File(apk.parentFile, apk.name + ".kr_tmp")
            try {
                onLog?.invoke("Applying global v3 key rotation lineage to ${apk.name}…")
                val report = signAndVerifyApk(apk, tmp)
                if (tmp.exists() && tmp.length() > 0L) {
                    if (apk.exists()) apk.delete()
                    if (!tmp.renameTo(apk)) {
                        tmp.copyTo(apk, overwrite = true)
                        tmp.delete()
                    }
                    onLog?.invoke(report)
                }
            } catch (t: Throwable) {
                if (tmp.exists()) tmp.delete()
                throw IllegalStateException("Key rotation failed for ${apk.name}: ${t.message}", t)
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "lspatch_key_rotation"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_SUMMARY = "summary"
        private const val KEY_CHAIN_JSON = "chain_json"
        private const val KEY_PRIMARY_NAME = "primary_name"
        private const val KEY_PRIMARY_ALIAS = "primary_alias"
        private const val KEY_PRIMARY_PASS = "primary_pass"
        private const val KEY_PRIMARY_FORMAT = "primary_format"
        private const val KEY_PENDING_OLD_ALIAS = "pending_old_alias"
        private const val KEY_PENDING_OLD_PASS = "pending_old_pass"
        private const val KEY_OLD_NAME = "old_name"
        private const val KEY_OLD_ALIAS = "old_alias"
        private const val KEY_OLD_PASS = "old_pass"

        @Volatile
        private var instance: KeyRotationConfig? = null

        fun getInstance(context: Context): KeyRotationConfig =
            instance ?: synchronized(this) {
                instance ?: KeyRotationConfig(context).also { instance = it }
            }
    }
}
