package app.skiin.weather

import android.content.Context
import android.util.Log
import app.skiin.core.weather.Forecast
import app.skiin.core.weather.WeatherJson
import app.skiin.core.weather.WeatherRules
import app.skiin.net.Api
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The weather of a site, from our server only (`GET /v1/sites/<site>/weather`, no account, v2/server/README.md):
 * the phone never asks a weather service itself, so no third party sees it or its position (spec 12). Only the
 * site id leaves the phone.
 *
 * An answer is asked at most once in [WeatherRules.FRESH_MS] per site ("לכל היותר פעם ב-30 דקות"), and the last one
 * is kept as the server's body in `weather/<site>.body` (an HTTP body as it came, like the community copy), so a
 * screen opened without signal still shows it with its age until it is 3 hours old.
 */
object WeatherRepo {
    private val memory = ConcurrentHashMap<String, Forecast>()
    private val askedAt = ConcurrentHashMap<String, Long>()

    private fun file(ctx: Context, site: String) = File(File(ctx.applicationContext.filesDir, "weather").also { it.mkdirs() }, "$site.body")

    /** The copy the phone has, without asking. Blocking (a small file). */
    fun kept(ctx: Context, site: String): Forecast? = memory[site] ?: runCatching {
        file(ctx, site).takeIf { it.isFile }?.readText()?.let(WeatherJson::forecast)?.also { memory[site] = it }
    }.getOrNull()

    /**
     * The weather of [site]: the server's answer when it is due and reachable, else the copy kept. Null when there is
     * neither. Blocking: call off the main thread.
     */
    fun get(ctx: Context, site: String, nowMs: Long = System.currentTimeMillis()): Forecast? {
        val have = kept(ctx, site)
        val last = askedAt[site] ?: 0L
        if (have != null && nowMs - last < WeatherRules.FRESH_MS) return have
        if (Api.base(ctx).isEmpty()) return have
        askedAt[site] = nowMs
        return try {
            val body = Api.anonymous(ctx, "GET", "/v1/sites/$site/weather").toString()
            val f = WeatherJson.forecast(body) ?: return have
            memory[site] = f
            runCatching { file(ctx, site).writeText(body) }
            f
        } catch (f: Api.Fail) {
            askedAt[site] = nowMs - WeatherRules.FRESH_MS + WeatherRules.RETRY_MS     // no signal: ask again a minute later
            have
        } catch (e: Exception) {
            Log.w("SkiIn", "weather: ${e.javaClass.simpleName}")
            have
        }
    }
}
