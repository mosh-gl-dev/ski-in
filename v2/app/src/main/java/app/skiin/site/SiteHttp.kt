package app.skiin.site

import android.content.Context
import app.skiin.net.Api
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * The public calls of the site channel (spec 12, "ערוץ האתר", "עדכון מפה לאתר"): no account, no id of the phone,
 * no token and no cookie, to the same server as [Api]. Blocking: call off the main thread. Failures are [Api.Fail],
 * with [Api.OFFLINE] (status 0) when the server did not answer.
 */
object SiteHttp {
    private const val CONNECT_MS = 10_000
    /** The server pings every 20 s; a line silent for 50 s is given up, as the group line. */
    private const val STREAM_READ_MS = 50_000
    private const val READ_MS = 30_000

    private fun open(ctx: Context, path: String, readMs: Int): HttpURLConnection {
        val b = Api.base(ctx)
        if (b.isEmpty()) throw Api.Fail(0, Api.OFFLINE)
        val c = try {
            URL(b + path).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw Api.Fail(0, Api.OFFLINE)
        }
        c.requestMethod = "GET"
        c.connectTimeout = CONNECT_MS
        c.readTimeout = readMs
        c.useCaches = false
        // Android's default user agent names the phone model and its build: nothing of the phone goes on these calls
        c.setRequestProperty("User-Agent", "SkiIn")
        return c
    }

    /** A GET whose answer is JSON text. */
    fun getText(ctx: Context, path: String): String {
        val c = open(ctx, path, READ_MS)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw fail(c, code)
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: IOException) {
            throw Api.Fail(0, Api.OFFLINE)
        } finally {
            c.disconnect()
        }
    }

    /**
     * The site channel: [onEvent] gets each event's name and its data text; [onPing] each ": ping" line, which says
     * the state is still current. Ends when the server ends the line; a dropped connection throws [Api.Fail] with
     * [Api.OFFLINE]. [opened] gets a function that closes the connection at once (a cancelled holder).
     */
    fun stream(
        ctx: Context, path: String, stop: () -> Boolean, opened: (close: () -> Unit) -> Unit,
        onPing: () -> Unit, onEvent: (String, String) -> Unit,
    ) {
        val c = open(ctx, path, STREAM_READ_MS)
        opened { c.disconnect() }
        try {
            val code = c.responseCode
            if (code != 200) throw fail(c, code)
            BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                var ev = ""
                val data = StringBuilder()
                while (!stop()) {
                    val line = r.readLine() ?: return
                    when {
                        line.isEmpty() -> {
                            if (data.isNotEmpty()) onEvent(ev, data.toString())
                            ev = ""
                            data.setLength(0)
                        }
                        line.startsWith(":") -> onPing()
                        line.startsWith("event:") -> ev = line.substring(6).trim()
                        line.startsWith("data:") -> {
                            if (data.isNotEmpty()) data.append('\n')
                            data.append(line.substring(5).removePrefix(" "))
                        }
                    }
                }
            }
        } catch (e: IOException) {
            throw Api.Fail(0, Api.OFFLINE)
        } finally {
            c.disconnect()
        }
    }

    private fun fail(c: HttpURLConnection, code: Int): Api.Fail {
        val text = try {
            c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (_: IOException) {
            ""
        }
        val err = Regex("\"error\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1) ?: "http_$code"
        return Api.Fail(code, err)
    }
}
