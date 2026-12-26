package app.skiin.map.edit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import app.skiin.BuildConfig

/**
 * DEBUG BUILDS ONLY: drive the AI map edit from the PC, for testing on a phone without typing Hebrew through adb
 * (adb `input text` cannot type it). Release builds register nothing.
 *
 *     adb shell am broadcast -a app.skiin.EDIT_DEBUG --es cmd say --es say64 <base64 of the UTF-8 words>
 *     adb shell am broadcast -a app.skiin.EDIT_DEBUG --es cmd accept      (also: reject, undo, cancel, dismiss)
 *     adb shell am broadcast -a app.skiin.EDIT_DEBUG --es cmd transport --es to harness   (or server; next app start)
 *     adb shell am broadcast -a app.skiin.EDIT_DEBUG --es cmd photo --es file <path the app can read>
 *         e.g. adb push board.jpg /sdcard/Android/data/app.skiin.next/files/board.jpg, then that path: the photo card
 *     adb shell am broadcast -a app.skiin.EDIT_DEBUG --es cmd sendphoto [--es say64 <base64 words>]
 *
 * Only while the map screen with EditMic is shown. Each command is logged under the tag "EditDebug".
 */
@Composable
internal fun EditDebugHook(model: EditMicModel) {
    if (!BuildConfig.DEBUG) return
    val context = LocalContext.current
    DisposableEffect(model, context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val cmd = i.getStringExtra("cmd") ?: return
                Log.i(TAG, "cmd=$cmd")
                when (cmd) {
                    "say" -> {
                        val words = i.getStringExtra("say64")?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }
                            ?: i.getStringExtra("say")
                        if (!words.isNullOrBlank()) model.say(words)
                    }
                    "photo" -> i.getStringExtra("file")?.let { path ->
                        val cr = c.applicationContext.contentResolver
                        model.photo { EditPhotoPrep.fromUri(cr, android.net.Uri.fromFile(java.io.File(path)), fromGallery = i.getBooleanExtra("gallery", false)) }
                    }
                    "sendphoto" -> model.sendPhoto(
                        i.getStringExtra("say64")?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) } ?: "",
                    )
                    "accept" -> model.accept()
                    "reject" -> model.reject()
                    "undo" -> model.undo()
                    "cancel" -> model.cancel()
                    "dismiss" -> model.dismiss()
                    "transport" -> EditTransports.set(c, i.getStringExtra("to") ?: "server")
                }
            }
        }
        // exported so that `adb shell am broadcast` (the shell user) reaches it; debug builds only
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
}

private const val TAG = "EditDebug"
private const val ACTION = "app.skiin.EDIT_DEBUG"
