package com.example.fyp3d.arcoreprobe

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * JSON-Lines log in APP-PRIVATE storage (Context.filesDir/probe_logs).
 * No storage permission, no network, no images -- numbers only.
 *
 * Every record carries:
 *   "type"       record kind
 *   "uptime_ns"  SystemClock.elapsedRealtimeNanos() when the record was made
 *                (device clock; never compared with any laptop clock)
 * Writes happen on one background thread so the GL thread never blocks on I/O.
 *
 * Retrieve (debug build only):
 *   adb exec-out run-as com.example.fyp3d.arcoreprobe cat files/probe_logs/<name>.jsonl > <name>.jsonl
 */
class ProbeLog(context: Context) {

    val file: File
    private val writer: BufferedWriter
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "probe-log").apply { isDaemon = true } }
    @Volatile private var closed = false

    init {
        val dir = File(context.filesDir, "probe_logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        file = File(dir, "probe_$stamp.jsonl")
        writer = BufferedWriter(FileWriter(file, true), 1 shl 16)
    }

    /** Build and enqueue one record. [fill] runs on the caller's thread. */
    fun record(type: String, flush: Boolean = false, fill: JSONObject.() -> Unit = {}) {
        if (closed) return
        val o = JSONObject()
        o.put("type", type)
        o.put("uptime_ns", SystemClock.elapsedRealtimeNanos())
        o.fill()
        val line = o.toString()
        io.execute {
            try {
                writer.write(line); writer.newLine()
                if (flush) writer.flush()
            } catch (_: Exception) { /* logging must never crash the probe */ }
        }
    }

    fun flush() {
        if (closed) return
        io.execute { try { writer.flush() } catch (_: Exception) {} }
    }

    fun close() {
        if (closed) return
        closed = true
        io.execute { try { writer.flush(); writer.close() } catch (_: Exception) {} }
        io.shutdown()
    }
}
