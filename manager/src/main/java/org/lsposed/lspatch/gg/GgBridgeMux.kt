package org.lsposed.lspatch.gg

import android.os.Process
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import org.lsposed.lspatch.share.memedit.IMemEditAgent
import org.lsposed.lspatch.share.memedit.IMemEditCallback
import org.lsposed.lspatch.share.memedit.IMemEditRegistry
import org.lsposed.lspatch.share.memedit.MemEditTargetInfo

/**
 * Bridges GameGuardian's binary {@code InOut} stream in `:gg` to whichever bridged target
 * app (`IMemEditAgent`) the user selects in GG's process selector.
 */
class GgBridgeMux(
    private val registry: IMemEditRegistry,
    private val is64Bit: Boolean,
    private val onExit: Runnable,
) {

    companion object {
        private const val TAG = "LSPatch-GgMux"
        private const val BINDER_CHUNK_BYTES = 192 * 1024
        private const val FLAG_FIRST = 1
        private const val FLAG_LAST = 2
        private val EOF_SENTINEL = ByteArray(0)
    }

    private val queue = LinkedBlockingQueue<ByteArray>()
    private val router = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LspGgBridgeRouter").apply { isDaemon = true }
    }

    @Volatile
    private var closed = false

    @Volatile
    private var activePid = 0

    @Volatile
    private var activeAgent: IMemEditAgent? = null

    @Volatile
    private var activeDeath: android.os.IBinder.DeathRecipient? = null

    @Volatile
    private var lastConfigPacket: ByteArray? = null

    val inputStream: InputStream = MuxInputStream()
    val outputStream: OutputStream = MuxOutputStream()

    private val activeCallback = object : IMemEditCallback.Stub() {
        override fun onDaemonBytes(data: ByteArray?, flags: Int) {
            if (!closed && data != null && data.isNotEmpty()) {
                queue.offer(data)
            }
        }

        override fun onDaemonClosed(reason: String?) {
            Log.i(TAG, "Remote MemEditDaemon session closed: $reason")
        }
    }

    fun start() {
        val ptrSize = (if (is64Bit) 8 else 4).toByte()
        enqueueFrame(
            ByteArrayOutputStream(7).apply {
                write(ptrSize.toInt())
                write(4)
                writeIntLe(Process.myPid())
                write(3)
            }.toByteArray()
        )
        val ver = "101.4".toByteArray(StandardCharsets.US_ASCII)
        enqueueFrame(
            ByteArrayOutputStream(ver.size + 3).apply {
                write(0)
                write(ver.size)
                write(ver)
                write(3)
            }.toByteArray()
        )
    }

    fun close() {
        if (closed) return
        closed = true
        router.execute {
            unlinkActiveDeath()
            runCatching { activeAgent?.closeSession() }
            activeAgent = null
            activePid = 0
        }
        router.shutdown()
        queue.offer(EOF_SENTINEL)
    }

    private fun unlinkActiveDeath() {
        val agent = activeAgent
        val death = activeDeath
        activeDeath = null
        if (agent != null && death != null) {
            runCatching { agent.asBinder().unlinkToDeath(death, 0) }
        }
    }

    private fun handleOutgoingPacket(pkt: ByteArray) {
        if (closed || pkt.size < 2) return
        val cmd = pkt[0].toInt() and 0xFF
        val seq = pkt[1]
        when (cmd) {
            45 -> { // Exit GG daemon
                close()
                onExit.run()
            }
            51, 56 -> { // Process list -> case 24
                sendProcessList(seq)
            }
            37 -> { // Select target process
                if (pkt.size >= 6) {
                    val targetPid = ByteBuffer.wrap(pkt, 2, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    selectTarget(targetPid, pkt)
                }
            }
            47 -> { // Init pids at boot
                val agent = activeAgent
                if (agent != null) {
                    forwardChunked(agent, pkt)
                } else {
                    sendEmptyMaps(seq)
                }
            }
            54 -> { // Config (region mask / freeze interval)
                lastConfigPacket = pkt.copyOf()
                activeAgent?.let { forwardChunked(it, pkt) }
            }
            48 -> { // Temp path (no-op on headless MemEditDaemon)
            }
            else -> {
                val agent = activeAgent
                if (agent != null) {
                    forwardChunked(agent, pkt)
                } else if (cmd == 58) {
                    sendEmptyMaps(seq)
                } else {
                    sendStatus(seq, 18)
                }
            }
        }
    }

    private fun selectTarget(targetPid: Int, selectPacket: ByteArray) {
        if (activePid != targetPid || activeAgent == null) {
            unlinkActiveDeath()
            runCatching { activeAgent?.closeSession() }
            activeAgent = null
            activePid = 0

            val next = runCatching { registry.acquireAgent(targetPid) }.getOrNull()
            if (next == null) {
                Log.w(TAG, "Target pid=$targetPid unavailable in registry")
                sendStatus(selectPacket[1], 18)
                return
            }
            val opened = runCatching { next.openSession(activeCallback) }.getOrDefault(false)
            if (!opened) {
                Log.w(TAG, "Failed openSession on target pid=$targetPid")
                sendStatus(selectPacket[1], 18)
                return
            }
            val death = android.os.IBinder.DeathRecipient {
                if (!closed && activePid == targetPid) {
                    Log.i(TAG, "Captured target pid=$targetPid exited; closing GG overlay")
                    close()
                    onExit.run()
                }
            }
            runCatching { next.asBinder().linkToDeath(death, 0) }
            activeDeath = death
            activeAgent = next
            activePid = targetPid
            lastConfigPacket?.let { cfg ->
                forwardChunked(next, cfg)
            }
        }
        activeAgent?.let { forwardChunked(it, selectPacket) }
    }

    private fun sendProcessList(seq: Byte) {
        val targets: List<MemEditTargetInfo> = runCatching { registry.listTargets() }.getOrElse { emptyList() }
        val body = ByteArrayOutputStream(256)
        body.write(24)
        body.write(seq.toInt() and 0xFF)
        for (t in targets) {
            val pkg = (t.packageName ?: "unknown").toByteArray(StandardCharsets.UTF_8)
            body.writeIntLe(t.pid)
            body.writeIntLe(t.uid)
            body.write(if (t.is64Bit) 1 else 0)
            body.writeIntLe(0)
            body.writeIntLe(t.rssKb)
            body.writeIntLe(0) // tracerPid = 0
            body.writeIntLe(pkg.size)
            body.write(pkg)
        }
        body.writeIntLe(0)
        body.write(3)
        enqueueFrame(body.toByteArray())
    }

    private fun sendEmptyMaps(seq: Byte) {
        val body = ByteArrayOutputStream(8)
        body.write(29)
        body.write(seq.toInt() and 0xFF)
        body.writeIntLe(0)
        body.write(3)
        enqueueFrame(body.toByteArray())
    }

    private fun sendStatus(seq: Byte, code: Int) {
        val body = ByteArrayOutputStream(8)
        body.write(28)
        body.write(seq.toInt() and 0xFF)
        body.writeIntLe(code)
        body.write(0) // paramCount = 0
        body.write(3)
        enqueueFrame(body.toByteArray())
    }

    private fun forwardChunked(agent: IMemEditAgent, pkt: ByteArray) {
        try {
            var off = 0
            while (off < pkt.size) {
                val n = minOf(BINDER_CHUNK_BYTES, pkt.size - off)
                val slice = if (off == 0 && n == pkt.size) pkt else pkt.copyOfRange(off, off + n)
                val flags = (if (off == 0) FLAG_FIRST else 0) or
                    (if (off + n >= pkt.size) FLAG_LAST else 0)
                agent.sendToDaemon(slice, flags)
                off += n
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Forward packet failed (pid=$activePid); dropping active agent", t)
            activeAgent = null
            activePid = 0
            val cmd = pkt[0].toInt() and 0xFF
            if (cmd != 54) {
                sendStatus(pkt[1], 18)
            }
        }
    }

    private fun enqueueFrame(bodyWithEtx: ByteArray) {
        if (closed) return
        val len = bodyWithEtx.size
        val framed = ByteArray(5 + len)
        framed[0] = 2
        framed[1] = (len and 0xFF).toByte()
        framed[2] = ((len ushr 8) and 0xFF).toByte()
        framed[3] = ((len ushr 16) and 0xFF).toByte()
        framed[4] = ((len ushr 24) and 0xFF).toByte()
        System.arraycopy(bodyWithEtx, 0, framed, 5, len)
        queue.offer(framed)
    }

    private fun ByteArrayOutputStream.writeIntLe(v: Int) {
        write(v and 0xFF)
        write((v ushr 8) and 0xFF)
        write((v ushr 16) and 0xFF)
        write((v ushr 24) and 0xFF)
    }

    private inner class MuxOutputStream : OutputStream() {
        override fun write(b: Int) {
            // InOut writes complete packet buffers via write(byte[], off, len).
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed || len <= 0) return
            val copy = b.copyOfRange(off, off + len)
            router.execute { handleOutgoingPacket(copy) }
        }
    }

    private inner class MuxInputStream : InputStream() {
        private var current: ByteArray? = null
        private var pos = 0

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n < 0) -1 else (single[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (current == null || pos >= current!!.size) {
                val next = try {
                    queue.take()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw EOFException("interrupted")
                }
                if (next === EOF_SENTINEL || next.isEmpty()) {
                    return -1
                }
                current = next
                pos = 0
            }
            val cur = current!!
            val avail = cur.size - pos
            val n = minOf(len, avail)
            System.arraycopy(cur, pos, b, off, n)
            pos += n
            return n
        }
    }
}
