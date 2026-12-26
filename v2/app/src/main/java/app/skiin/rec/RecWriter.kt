package app.skiin.rec

import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import app.skiin.core.Rules
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Appends recording lines to one file per local day, on its own thread. A line handed to [line]
 * reaches the disk within [Rules.FLUSH_MS]; nothing that was recorded is ever rewritten.
 */
class RecWriter(private val dir: File, private val header: (Long) -> String) {
    private val thread = HandlerThread("rec-writer").apply { start() }
    private val handler = Handler(thread.looper)
    private var out: BufferedWriter? = null
    private var day = ""
    private var dirty = false

    @Volatile
    var fileName: String = ""
        private set

    private val flusher = object : Runnable {
        override fun run() {
            flushNow()
            handler.postDelayed(this, Rules.FLUSH_MS)
        }
    }

    init {
        handler.postDelayed(flusher, Rules.FLUSH_MS)
    }

    /** Lines waiting for [release] or [drop]; null when lines go straight to the file. Touched on the writer thread only. */
    private var held: ArrayList<Pair<Long, String>>? = null

    fun line(timeMs: Long, text: String) {
        handler.post {
            val h = held
            if (h != null) h.add(timeMs to text) else write(timeMs, text)
        }
    }

    /** From now on lines are kept in memory and not written, until [release] or [drop]. */
    fun hold() {
        handler.post { if (held == null) held = ArrayList() }
    }

    /** Writes the lines that were held, in their order, and goes back to writing straight to the file. */
    fun release() {
        handler.post {
            val h = held ?: return@post
            held = null
            for ((t, s) in h) write(t, s)
        }
    }

    /** Throws the held lines away and goes back to writing straight to the file. */
    fun drop() {
        handler.post { held = null }
    }

    private fun write(timeMs: Long, text: String) {
        try {
            val w = writerFor(timeMs)
            w.write(text)
            w.write("\n")
            dirty = true
        } catch (t: Throwable) {
            Log.e("SkiIn", "recording write failed", t)
        }
    }

    /** Writes what is buffered and ends the thread. Lines handed in before the call are kept; lines still held are not. */
    fun close() {
        handler.post {
            handler.removeCallbacks(flusher)
            flushNow()
            try { out?.close() } catch (_: Throwable) {}
            out = null
            thread.quitSafely()
        }
    }

    private fun flushNow() {
        if (!dirty) return
        try { out?.flush() } catch (t: Throwable) { Log.e("SkiIn", "recording flush failed", t) }
        dirty = false
    }

    private fun writerFor(timeMs: Long): BufferedWriter {
        val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMs))
        out?.let { if (d == day) return it }
        try { out?.close() } catch (_: Throwable) {}
        dir.mkdirs()
        val f = File(dir, "$d.csv")
        val fresh = !f.exists() || f.length() == 0L
        val w = BufferedWriter(OutputStreamWriter(FileOutputStream(f, true), Charsets.UTF_8), 16 * 1024)
        if (fresh) {
            w.write(header(timeMs))
            w.write("\n")
        }
        out = w
        day = d
        fileName = f.name
        return w
    }
}
