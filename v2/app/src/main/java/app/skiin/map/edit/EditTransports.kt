package app.skiin.map.edit

import android.content.Context
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.edit.EditClient
import app.skiin.core.sitedoc.ops.edit.EditConst as CoreConst
import app.skiin.core.sitedoc.ops.edit.EditResult
import app.skiin.core.sitedoc.ops.edit.EditTransport
import app.skiin.core.sitedoc.ops.edit.Unreach
import app.skiin.net.Api
import org.json.JSONObject

/**
 * Where the AI edit goes. Normally the Ski-In server (v2/server: POST /v1/edit with this app's account, through
 * [Api], so the token, the base URL and the account made on first use are Api's). Debug builds can be pointed at
 * the PC harness instead (tools/ai/edit_harness.py serve, port 8787) with
 * `adb shell am broadcast -a app.skiin.EDIT_DEBUG --es cmd transport --es to harness` (or `server`); it takes
 * effect the next time the app starts.
 */
object EditTransports {
    private const val PREFS = "skiin.edit"
    private const val KEY = "transport"

    fun client(context: Context): EditClient {
        val ctx = context.applicationContext
        return if (useHarness(ctx)) EditClient(EditConst.BASE_URL)
        else EditClient(
            baseUrl = Api.base(ctx),
            // the client's own deadline must cover Api's connect (10 s) + the edit read (Api.EDIT_READ_MS)
            connectTimeoutMs = 10_000,
            readTimeoutMs = Api.EDIT_READ_MS,
            transport = ApiTransport(ctx),
            editPath = CoreConst.SERVER_EDIT_PATH,
            submitPath = CoreConst.SERVER_SUBMIT_PATH,
        )
    }

    fun useHarness(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "server") == "harness"

    /** Debug only (EditDebugHook): "harness" or "server". */
    fun set(ctx: Context, to: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, if (to == "harness") "harness" else "server").apply()
    }
}

/** One exchange through [Api.call]: the account's token, Api's base URL; Api's refusals become [EditResult]s. */
private class ApiTransport(private val ctx: Context) : EditTransport {
    override fun exchange(method: String, path: String, body: String?, readMs: Int): EditClient.Raw = try {
        // the model can take a while: /v1/edit gets Api's longer read timeout
        val j = Api.call(ctx, method, path, body?.let { JSONObject(it) }, if (path == CoreConst.SERVER_EDIT_PATH) Api.EDIT_READ_MS else Api.READ_MS)
        EditClient.Raw.Answer(DocJson.parseObj(j.toString()))
    } catch (f: Api.Fail) {
        EditClient.Raw.Failed(
            if (f.status == 0) EditResult.Unreachable(Unreach.NO_SERVER, f.code)
            else EditResult.HttpError(f.status, f.code, f.he)
        )
    } catch (e: SecurityException) {
        EditClient.Raw.Failed(EditResult.Unreachable(Unreach.NO_PERMISSION, e.toString()))
    } catch (e: Exception) {
        EditClient.Raw.Failed(EditResult.HttpError(200, e.javaClass.simpleName))
    }
}
