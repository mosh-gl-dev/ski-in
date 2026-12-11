package app.skiin.sync

import android.os.SystemClock
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Thin HttpURLConnection client (no extra HTTP library) for the SkiIn server (server/server.js).
 *
 * Server endpoints:
 * - POST /batch      body = gzip CSV in the data.CsvFormat line format (H, D, P, E, M records); 2xx = stored
 * - GET  /latest     JSON array of { deviceId, nickname, avatarJson, updatedMs, lat, lon, alt, bearing, timeMs }
 * - GET  /points?sinceId=N&limit=M&exclude=deviceId   CSV 'P' lines + headers X-Next-Id, X-More
 * - GET  /edits?sinceId=N&limit=M                     CSV 'M' lines + headers X-Next-Id, X-More
 * - GET  /config     JSON { projectId, applicationId, apiKey, senderId } (Firebase client config, may be empty)
 * - POST /token      JSON { deviceId, token, nickname } (FCM registration token)
 * - GET  /health     200 "ok" (no key needed)
 *
 * Every request carries the shared key in `X-Api-Key` and this device's id in `X-Device-Id`.
 * All calls are BLOCKING (call from a background thread only), use strict timeouts (15 s connect,
 * 15 s per read) and never throw: failures come back as a [Response] with code <= 0.
 */
class HttpBackend(baseUrl: String, private val apiKey: String, private val deviceId: String = "") {

    private val base: String = baseUrl.trim().trimEnd('/')

    /**
     * @param code HTTP status, or <= 0 for transport errors (then [body] holds the error text)
     * @param nextId value of the X-Next-Id header (-1 when absent)
     * @param more true when the server says there are more rows after [nextId]
     */
    data class Response(val code: Int, val body: String, val nextId: Long = -1L, val more: Boolean = false) {
        val ok: Boolean get() = code in 200..299

        /** Short human-readable description for status lines / the event log. */
        fun describe(): String = when {
            ok -> "HTTP $code"
            code > 0 -> "HTTP $code ${body.take(120)}".trim()
            else -> body.take(160)
        }
    }

    fun get(path: String): Response = request("GET", path, null, null)

    /** POSTs an already gzip-compressed CSV body (the server detects gzip by its magic bytes). */
    fun postGzip(path: String, gzipBody: ByteArray): Response = request("POST", path, gzipBody, "application/gzip")

    fun postJson(path: String, json: String): Response =
        request("POST", path, json.toByteArray(Charsets.UTF_8), "application/json; charset=utf-8")

    /**
     * Streaming GET for CSV answers: [onLine] is called for every line while the body is read, so large
     * answers never sit in memory. Aborts when the whole call takes longer than [maxTotalMs].
     * A failure in the middle returns a non-ok response (callers must then NOT advance their cursor).
     */
    fun getLines(path: String, maxTotalMs: Long = 60_000L, onLine: (String) -> Unit): Response {
        var conn: HttpURLConnection? = null
        try {
            conn = open("GET", path) ?: return Response(ERR_BAD_URL, "bad server url")
            val started = SystemClock.elapsedRealtime()
            val code = conn.responseCode
            if (code !in 200..299) {
                return Response(code, readText(conn.errorStream, MAX_TEXT_BYTES))
            }
            val nextId = conn.getHeaderField("X-Next-Id")?.trim()?.toLongOrNull() ?: -1L
            val more = conn.getHeaderField("X-More")?.trim() == "1"
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8), 32 * 1024).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    onLine(line)
                    if (SystemClock.elapsedRealtime() - started > maxTotalMs) {
                        return Response(ERR_TRANSPORT, "timeout: answer took too long")
                    }
                }
            }
            return Response(code, "", nextId, more)
        } catch (t: Throwable) {
            return Response(ERR_TRANSPORT, errorText(t))
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun request(method: String, path: String, body: ByteArray?, contentType: String?): Response {
        var conn: HttpURLConnection? = null
        try {
            conn = open(method, path) ?: return Response(ERR_BAD_URL, "bad server url")
            if (body != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream: InputStream? = if (code in 200..399) conn.inputStream else conn.errorStream
            val nextId = conn.getHeaderField("X-Next-Id")?.trim()?.toLongOrNull() ?: -1L
            val more = conn.getHeaderField("X-More")?.trim() == "1"
            return Response(code, readText(stream, MAX_TEXT_BYTES), nextId, more)
        } catch (t: Throwable) {
            return Response(ERR_TRANSPORT, errorText(t))
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    /** @return null when the base URL is not a usable http(s) URL */
    private fun open(method: String, path: String): HttpURLConnection? {
        if (!(base.startsWith("https://", ignoreCase = true) || base.startsWith("http://", ignoreCase = true))) return null
        val conn = URL(base + path).openConnection() as? HttpURLConnection ?: return null
        conn.requestMethod = method
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.useCaches = false
        // Never follow redirects: a redirected POST silently becomes a body-less GET, and a login /
        // interstitial page answering 200 must not look like "the server stored the batch".
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "SkiIn-Android")
        conn.setRequestProperty("Accept", "*/*")
        if (apiKey.isNotEmpty()) conn.setRequestProperty("X-Api-Key", apiKey)
        if (deviceId.isNotEmpty()) conn.setRequestProperty("X-Device-Id", deviceId)
        return conn
    }

    private fun readText(stream: InputStream?, maxBytes: Int): String {
        if (stream == null) return ""
        return try {
            stream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                while (out.size() < maxBytes) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun errorText(t: Throwable): String = "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()

    companion object {
        const val TIMEOUT_MS = 15_000
        const val ERR_TRANSPORT = -1
        const val ERR_BAD_URL = -2
        private const val MAX_TEXT_BYTES = 1024 * 1024

        @JvmStatic
        fun enc(s: String): String = try {
            URLEncoder.encode(s, "UTF-8")
        } catch (_: Throwable) {
            ""
        }
    }
}
