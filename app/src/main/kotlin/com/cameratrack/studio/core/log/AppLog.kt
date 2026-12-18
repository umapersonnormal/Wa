package com.cameratrack.studio.core.log

import android.util.Log
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Application logger: Logcat + in-memory ring buffer (diagnostics screen) + rolling log file
 * (filesDir/logs/cameratrack.log, shareable from diagnostics). File I/O happens on a single
 * background thread; logging never blocks the caller.
 */
object AppLog {
    enum class Level { D, I, W, E }

    data class Entry(val timeMs: Long, val level: Level, val tag: String, val message: String)

    private const val CAPACITY = 1500
    private const val MAX_FILE_BYTES = 4L * 1024 * 1024
    private val ring = ArrayDeque<Entry>(CAPACITY)
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "AppLogWriter").apply { isDaemon = true } }
    private var logFile: File? = null
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    var lastError: Entry? = null
        private set

    fun init(dir: File) {
        dir.mkdirs()
        logFile = File(dir, "cameratrack.log")
        i("AppLog", "---- log started ----")
    }

    fun logFile(): File? = logFile

    fun d(tag: String, msg: String) = log(Level.D, tag, msg, null)
    fun i(tag: String, msg: String) = log(Level.I, tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = log(Level.W, tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = log(Level.E, tag, msg, t)

    private fun log(level: Level, tag: String, msg0: String, t: Throwable?) {
        val msg = if (t != null) "$msg0: ${t.javaClass.simpleName}: ${t.message}" else msg0
        when (level) {
            Level.D -> Log.d("CTS/$tag", msg)
            Level.I -> Log.i("CTS/$tag", msg)
            Level.W -> Log.w("CTS/$tag", msg, t)
            Level.E -> Log.e("CTS/$tag", msg, t)
        }
        val e = Entry(System.currentTimeMillis(), level, tag, msg)
        synchronized(ring) {
            if (ring.size >= CAPACITY) ring.removeFirst()
            ring.addLast(e)
        }
        if (level == Level.E) lastError = e
        val f = logFile ?: return
        val stack = t?.stackTraceToString()
        io.execute {
            try {
                if (f.length() > MAX_FILE_BYTES) {
                    val old = File(f.parentFile, "cameratrack.1.log")
                    old.delete(); f.renameTo(old)
                }
                FileWriter(f, true).use { w ->
                    w.write("${fmt.format(Date(e.timeMs))} ${e.level} ${e.tag}: ${e.message}\n")
                    if (stack != null) w.write(stack + "\n")
                }
            } catch (_: Exception) {
                // never let logging crash the app
            }
        }
    }

    fun snapshot(): List<Entry> = synchronized(ring) { ring.toList() }
}
