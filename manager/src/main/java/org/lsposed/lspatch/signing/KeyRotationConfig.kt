package org.lsposed.lspatch.signing

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Persistent universal key-rotation configuration used across LSPatch.
 * Keystore and lineage files are stored privately inside [Context.getFilesDir]/key_rotation.
 */
class KeyRotationConfig private constructor(private val context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val dir: File
        get() = File(context.applicationContext.filesDir, "key_rotation").apply {
            if (!exists()) mkdirs()
        }

    val primaryKeystoreFile: File get() = File(dir, "primary.ks")
    val oldKeystoreFile: File get() = File(dir, "old.ks")
    val lineageFile: File get() = File(dir, "signing.lineage")

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _summary = MutableStateFlow(prefs.getString(KEY_SUMMARY, "") ?: "")
    val summary: StateFlow<String> = _summary.asStateFlow()

    var primaryName: String
        get() = prefs.getString(KEY_PRIMARY_NAME, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PRIMARY_NAME, v).apply()

    var primaryAlias: String
        get() = prefs.getString(KEY_PRIMARY_ALIAS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PRIMARY_ALIAS, v).apply()

    var primaryPass: String
        get() = prefs.getString(KEY_PRIMARY_PASS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_PRIMARY_PASS, v).apply()

    var oldName: String
        get() = prefs.getString(KEY_OLD_NAME, "") ?: ""
        set(v) = prefs.edit().putString(KEY_OLD_NAME, v).apply()

    var oldAlias: String
        get() = prefs.getString(KEY_OLD_ALIAS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_OLD_ALIAS, v).apply()

    var oldPass: String
        get() = prefs.getString(KEY_OLD_PASS, "") ?: ""
        set(v) = prefs.edit().putString(KEY_OLD_PASS, v).apply()

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    }

    fun updateSummary(text: String) {
        _summary.value = text
        prefs.edit().putString(KEY_SUMMARY, text).apply()
    }

    fun savePrimaryKeystore(bytes: ByteArray, fileName: String) {
        primaryKeystoreFile.writeBytes(bytes)
        primaryName = fileName
    }

    fun saveOldKeystore(bytes: ByteArray, fileName: String) {
        oldKeystoreFile.writeBytes(bytes)
        oldName = fileName
    }

    fun clearOldKeystore() {
        if (oldKeystoreFile.exists()) oldKeystoreFile.delete()
        oldName = ""
        oldAlias = ""
        oldPass = ""
    }

    fun saveLineage(bytes: ByteArray) {
        lineageFile.writeBytes(bytes)
        updateSummary(KeyRotationEngine.describeLineage(bytes))
    }

    fun clearLineage() {
        if (lineageFile.exists()) lineageFile.delete()
        updateSummary("")
    }

    fun hasPrimary(): Boolean = primaryKeystoreFile.exists() && primaryKeystoreFile.length() > 0L
    fun hasOld(): Boolean = oldKeystoreFile.exists() && oldKeystoreFile.length() > 0L
    fun hasLineage(): Boolean = lineageFile.exists() && lineageFile.length() > 0L

    fun hasActiveRotation(): Boolean = _enabled.value && hasPrimary()

    fun generateLineageFromConfigured(): String {
        require(hasOld() && hasPrimary()) { "Both old and primary keystores are required" }
        val oldSigner = KeyRotationEngine.loadSigner(
            oldKeystoreFile.readBytes(), "", oldPass, oldAlias, oldPass
        )
        val newSigner = KeyRotationEngine.loadSigner(
            primaryKeystoreFile.readBytes(), "", primaryPass, primaryAlias, primaryPass
        )
        KeyRotationEngine.createLineageChain(listOf(oldSigner, newSigner), lineageFile)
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
            primaryKeystoreFile.readBytes(), "", primaryPass, primaryAlias, primaryPass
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
     * When universal rotation is enabled, re-signs each produced APK in-place using the
     * configured primary signer (+ optional old signer & v3 lineage) and verifies it.
     */
    fun applyIfEnabled(apks: List<File>, onLog: ((String) -> Unit)? = null) {
        if (!hasActiveRotation()) return
        for (apk in apks) {
            val tmp = File(apk.parentFile, apk.name + ".kr_tmp")
            try {
                onLog?.invoke("Applying universal key rotation to ${apk.name}…")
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
        private const val KEY_PRIMARY_NAME = "primary_name"
        private const val KEY_PRIMARY_ALIAS = "primary_alias"
        private const val KEY_PRIMARY_PASS = "primary_pass"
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
