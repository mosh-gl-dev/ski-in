package app.skiin.rec

import app.skiin.core.rec.Fix
import app.skiin.core.rec.MinuteRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the screens show about the recording. The service is the only writer. */
data class RecStatus(
    val running: Boolean = false,
    val startedMs: Long = 0,
    val lastFix: Fix? = null,
    val satsUsed: Int = 0,
    val satsSeen: Int = 0,
    val pressureHpa: Float? = null,
    val hasBarometer: Boolean = true,
    val minutes: List<MinuteRow> = emptyList(),
    val file: String = "",
)

object RecState {
    private val flow = MutableStateFlow(RecStatus())
    val status: StateFlow<RecStatus> get() = flow

    internal fun set(s: RecStatus) {
        flow.value = s
    }
}
