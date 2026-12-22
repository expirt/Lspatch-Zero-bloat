package org.lsposed.lspatch.gg

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.AssetManager
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import dalvik.system.DexClassLoader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.zip.ZipFile
import org.lsposed.lspatch.R
import org.lsposed.lspatch.share.Constants
import org.lsposed.lspatch.share.memedit.IMemEditRegistry
import org.lsposed.lspatch.share.memedit.IMemEditRegistryListener
import org.lsposed.lspatch.share.memedit.MemEditTargetInfo
import org.lsposed.lspatch.ui.activity.MainActivity

/**
 * Isolated `:gg` foreground service inside Manager (`org.expirt.lspatch:gg`).
 *
 * <p>Hosts literal GameGuardian 101.4 from `assets/lspatch/gg.apk` with authentic
 * `SYSTEM_ALERT_WINDOW` overlays and bridges GG's daemon stream to running target apps
 * registered in [org.lsposed.lspatch.manager.MemEditBridgeRegistry].</p>
 */
class GgOverlayService : Service() {

    companion object {
        const val ACTION_START = "org.lsposed.lspatch.action.GG_START"
        const val ACTION_STOP = "org.lsposed.lspatch.action.GG_STOP"

        private const val TAG = "LSPatch-GgHost"
        private const val CHANNEL_ID = "lspatch_gg_bridge"
        private const val NOTIF_ID = 0x16
        private const val GG_ASSET = "assets/lspatch/gg.apk"
    }

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LspGgBootstrap").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var started = false

    @Volatile
    private var registry: IMemEditRegistry? = null

    @Volatile
    private var bridgeMux: GgBridgeMux? = null

    @Volatile
    private var ggBridgeClass: Class<*>? = null

    @Volatile
    private var targetCount = 0

    private val registryListener = object : IMemEditRegistryListener.Stub() {
        override fun onTargetsChanged(targets: MutableList<MemEditTargetInfo>?) {
            targetCount = targets?.size ?: 0
            mainHandler.post { updateForegroundNotification() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW permission not granted; stopping GG overlay service")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            worker.execute { bootstrapGg() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { registry?.unregisterListener(registryListener) }
        runCatching { bridgeMux?.close() }
        runCatching {
            ggBridgeClass?.getMethod("stopBridge")?.invoke(null)
        }
        bridgeMux = null
        registry = null
        worker.shutdown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
        // Exit only the isolated :gg process when overlay shuts down so GG's static UI state resets cleanly.
        Process.killProcess(Process.myPid())
    }

    private fun bootstrapGg() {
        val reg = fetchRegistryWithRetry()
        if (reg == null) {
            Log.e(TAG, "Could not obtain IMemEditRegistry from Manager main process")
            mainHandler.post { stopSelf() }
            return
        }
        registry = reg
        runCatching { reg.registerListener(registryListener) }
        runCatching { targetCount = reg.listTargets().size }
        mainHandler.post { updateForegroundNotification() }

        val ggApk = extractGgApk()
        if (ggApk == null || !ggApk.exists()) {
            Log.e(TAG, "Failed extracting $GG_ASSET from Manager APK")
            mainHandler.post { stopSelf() }
            return
        }

        try {
            val optDir = File(codeCacheDir, "lsp_gg_host_opt").apply { mkdirs() }
            val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
            val addAssetPath = AssetManager::class.java.getDeclaredMethod("addAssetPath", String::class.java).apply {
                isAccessible = true
            }
            val cookie = addAssetPath.invoke(am, ggApk.absolutePath) as Int
            if (cookie == 0) {
                Log.e(TAG, "AssetManager.addAssetPath returned 0 for ${ggApk.absolutePath}")
                mainHandler.post { stopSelf() }
                return
            }

            val hostRes = resources
            @Suppress("DEPRECATION")
            val ggRes = Resources(am, hostRes.displayMetrics, hostRes.configuration)
            val ggCl = DexClassLoader(ggApk.absolutePath, optDir.absolutePath, null, javaClass.classLoader)
            val themeId = ggRes.getIdentifier("FixTheme", "style", "catch_.me_.if_.you_.can_")
            val ggContext = GgHostContext(this, ggApk.absolutePath, am, ggRes, ggCl, themeId)

            val mux = GgBridgeMux(
                registry = reg,
                is64Bit = Process.is64Bit(),
                onExit = Runnable { mainHandler.post { stopSelf() } },
            )
            mux.start()
            bridgeMux = mux

            val bridgeCls = ggCl.loadClass("android.ext.LspBridge")
            ggBridgeClass = bridgeCls
            val startBridge = bridgeCls.getMethod(
                "startBridge",
                android.content.Context::class.java,
                String::class.java,
                InputStream::class.java,
                OutputStream::class.java,
                Boolean::class.javaPrimitiveType,
                Runnable::class.java,
            )

            mainHandler.post {
                runCatching {
                    startBridge.invoke(
                        null,
                        ggContext,
                        ggApk.absolutePath,
                        mux.inputStream,
                        mux.outputStream,
                        Process.is64Bit(),
                        Runnable { stopSelf() },
                    )
                    Log.i(TAG, "Started literal GameGuardian overlay bridge in :gg process")
                }.onFailure { t ->
                    Log.e(TAG, "LspBridge.startBridge invocation failed", t)
                    stopSelf()
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed bootstrapping GG in :gg host", t)
            mainHandler.post { stopSelf() }
        }
    }

    private fun fetchRegistryWithRetry(): IMemEditRegistry? {
        val uri = Uri.parse("content://$packageName${Constants.MANAGER_CONFIG_AUTHORITY_SUFFIX}")
        repeat(5) { attempt ->
            val bundle = runCatching { contentResolver.call(uri, "getMemEditRegistry", null, null) }.getOrNull()
            val binder = bundle?.getBinder("registry")
            if (binder != null) {
                return IMemEditRegistry.Stub.asInterface(binder)
            }
            if (attempt < 4) Thread.sleep(200)
        }
        return null
    }

    private fun extractGgApk(): File? {
        val dir = File(noBackupFilesDir, "lspatch/gg_host").apply { mkdirs() }
        val outFile = File(dir, "gg.apk")
        val metaFile = File(dir, "gg.apk.meta")
        return runCatching {
            ZipFile(applicationInfo.sourceDir).use { zip ->
                val entry = zip.getEntry(GG_ASSET) ?: return@use null
                val stamp = "${entry.size}:${entry.crc}"
                val prevStamp = if (metaFile.exists()) runCatching { metaFile.readText().trim() }.getOrNull() else null
                if (outFile.exists() && stamp == prevStamp) {
                    outFile.setReadOnly()
                    return@use outFile
                }
                val tmp = File(dir, "gg.apk.tmp")
                if (outFile.exists()) outFile.setWritable(true)
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(tmp).use { output ->
                        input.copyTo(output, bufferSize = 32768)
                    }
                }
                tmp.setReadable(true, false)
                tmp.setReadOnly()
                if (outFile.exists()) outFile.delete()
                if (!tmp.renameTo(outFile)) return@use null
                outFile.setReadOnly()
                metaFile.writeText(stamp)
                outFile
            }
        }.onFailure {
            Log.e(TAG, "Failed extracting gg.apk", it)
        }.getOrNull()
    }

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateForegroundNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, GgOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = if (targetCount > 0) {
            "$targetCount bridged app(s) available"
        } else {
            "Waiting for a Live Memory Editor app"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("GameGuardian Bridge")
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(openIntent)
            .addAction(0, "Stop Overlay", stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setShowWhen(false)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GameGuardian Bridge Overlay",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }
}
