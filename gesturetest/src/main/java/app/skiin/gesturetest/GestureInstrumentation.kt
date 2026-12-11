package app.skiin.gesturetest

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.util.Log

/**
 * Entry point: `adb shell am instrument -w -r app.skiin.gesturetest/.GestureInstrumentation`.
 *
 * Arguments (`-e name value`):
 *  - only: run only the scenarios whose name contains this text
 *  - shots: 0 = no screenshots (default 1; they are written to /sdcard/Download/skiin_gesture)
 */
class GestureInstrumentation : Instrumentation() {

    private var only: String? = null
    private var shots = true

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        only = arguments?.getString("only")
        shots = arguments?.getString("shots") != "0"
        start()
    }

    override fun onStart() {
        val out = Bundle()
        var ok = false
        try {
            val t = GestureTests(this, only, shots)
            t.runAll()
            ok = t.failed == 0 && t.passed > 0
            out.putString("summary", "passed=${t.passed} failed=${t.failed}")
        } catch (e: Throwable) {
            Log.e(GestureTests.TAG, "harness crashed", e)
            out.putString("summary", "HARNESS ERROR: $e\n" + Log.getStackTraceString(e))
        }
        finish(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, out)
    }
}
