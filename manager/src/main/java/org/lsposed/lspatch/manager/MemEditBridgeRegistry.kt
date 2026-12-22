package org.lsposed.lspatch.manager

import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.RemoteCallbackList
import android.provider.Settings
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.lsposed.lspatch.config.Configs
import org.lsposed.lspatch.gg.GgOverlayService
import org.lsposed.lspatch.lspApp
import org.lsposed.lspatch.share.memedit.IMemEditAgent
import org.lsposed.lspatch.share.memedit.IMemEditRegistry
import org.lsposed.lspatch.share.memedit.IMemEditRegistryListener
import org.lsposed.lspatch.share.memedit.MemEditTargetInfo

/**
 * Main-process registry keeping track of running `liveMemoryEditor`-enabled patched apps
 * that registered an [IMemEditAgent] binder, and serving them to the isolated `:gg` overlay host.
 */
object MemEditBridgeRegistry : IMemEditRegistry.Stub() {

    private const val TAG = "LSPatch-MemBridge"

    private class Entry(
        val info: MemEditTargetInfo,
        val agent: IMemEditAgent,
        val binder: IBinder,
        val death: IBinder.DeathRecipient,
    )

    private val entries = ConcurrentHashMap<Int, Entry>()
    private val listeners = object : RemoteCallbackList<IMemEditRegistryListener>() {
        override fun onCallbackDied(callback: IMemEditRegistryListener?) {
            updateOverlayRunningState()
        }
    }

    private val _targetsFlow = MutableStateFlow<List<MemEditTargetInfo>>(emptyList())
    val targetsFlow: StateFlow<List<MemEditTargetInfo>> = _targetsFlow.asStateFlow()

    private val _overlayRunningFlow = MutableStateFlow(false)
    val overlayRunningFlow: StateFlow<Boolean> = _overlayRunningFlow.asStateFlow()

    fun registerAgent(
        callingUid: Int,
        callingPid: Int,
        providedInfo: MemEditTargetInfo?,
        binder: IBinder?,
    ): Boolean {
        if (binder == null) return false
        val uidPackages = runCatching { lspApp.packageManager.getPackagesForUid(callingUid) }.getOrNull()
        val verifiedPkg = providedInfo?.packageName?.takeIf { uidPackages?.contains(it) == true }
            ?: uidPackages?.firstOrNull()
            ?: providedInfo?.packageName
            ?: return false

        val pid = if (callingPid > 0) callingPid else (providedInfo?.pid ?: 0)
        if (pid <= 0) return false

        val verifiedInfo = MemEditTargetInfo(
            pid,
            callingUid,
            verifiedPkg,
            providedInfo?.label?.takeIf { it.isNotBlank() } ?: verifiedPkg,
            providedInfo?.is64Bit ?: true,
            providedInfo?.rssKb ?: 65536,
        )

        val agent = IMemEditAgent.Stub.asInterface(binder) ?: return false
        val previous = entries.remove(pid)
        if (previous != null) {
            runCatching { previous.binder.unlinkToDeath(previous.death, 0) }
        }

        val death = IBinder.DeathRecipient {
            val current = entries[pid]
            if (current != null && current.binder === binder) {
                entries.remove(pid, current)
                Log.i(TAG, "Bridged target exited: ${verifiedInfo.packageName} (pid=$pid)")
                publishTargets()
            }
        }

        val linked = runCatching { binder.linkToDeath(death, 0) }.isSuccess
        if (!linked) {
            Log.w(TAG, "Agent binder already dead for $verifiedPkg (pid=$pid)")
            return false
        }

        entries[pid] = Entry(verifiedInfo, agent, binder, death)
        Log.i(TAG, "Registered bridged target: $verifiedPkg (pid=$pid, uid=$callingUid, 64bit=${verifiedInfo.is64Bit})")
        publishTargets()

        if (Configs.ggAutoStart && Settings.canDrawOverlays(lspApp) && !_overlayRunningFlow.value) {
            startOverlayService()
        }
        return true
    }

    override fun listTargets(): List<MemEditTargetInfo> {
        return entries.values
            .map { it.info }
            .sortedBy { it.pid }
    }

    override fun acquireAgent(pid: Int): IMemEditAgent? {
        return entries[pid]?.agent
    }

    override fun registerListener(listener: IMemEditRegistryListener?) {
        if (listener == null) return
        synchronized(listeners) {
            listeners.register(listener)
            updateOverlayRunningState()
        }
        val snapshot = listTargets()
        runCatching { listener.onTargetsChanged(snapshot) }
    }

    override fun unregisterListener(listener: IMemEditRegistryListener?) {
        if (listener == null) return
        synchronized(listeners) {
            listeners.unregister(listener)
            updateOverlayRunningState()
        }
    }

    fun startOverlayService() {
        val intent = Intent(lspApp, GgOverlayService::class.java)
            .setAction(GgOverlayService.ACTION_START)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                lspApp.startForegroundService(intent)
            } else {
                lspApp.startService(intent)
            }
        }.onFailure {
            Log.w(TAG, "Failed starting GgOverlayService", it)
        }
    }

    fun stopOverlayService() {
        val intent = Intent(lspApp, GgOverlayService::class.java)
            .setAction(GgOverlayService.ACTION_STOP)
        runCatching { lspApp.stopService(intent) }
            .onFailure { Log.w(TAG, "Failed stopping GgOverlayService", it) }
    }

    private fun updateOverlayRunningState() {
        _overlayRunningFlow.value = listeners.registeredCallbackCount > 0
    }

    private fun publishTargets() {
        val list = listTargets()
        _targetsFlow.value = list
        synchronized(listeners) {
            val n = listeners.beginBroadcast()
            try {
                for (i in 0 until n) {
                    runCatching { listeners.getBroadcastItem(i).onTargetsChanged(list) }
                }
            } finally {
                listeners.finishBroadcast()
            }
            updateOverlayRunningState()
        }
    }
}
