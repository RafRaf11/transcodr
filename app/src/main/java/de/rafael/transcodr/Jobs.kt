package de.rafael.transcodr

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

sealed interface JobState {
    data object Probing : JobState
    data class ProbeFailed(val message: String) : JobState
    data object Ready : JobState
    data object Queued : JobState
    data class Running(val progress: Float, val fps: Float, val etaSec: Long?, val paused: Boolean = false) : JobState
    data object Saving : JobState
    data class Done(val output: Uri, val sizeBytes: Long, val tookSec: Long, val check: String?) : JobState
    data class Failed(val message: String) : JobState
    data object Cancelled : JobState
}

data class Job(
    val id: Long,
    val uri: Uri,
    val name: String,
    val info: ClipInfo? = null,
    val state: JobState = JobState.Probing,
    val preset: Preset = Preset.PHONE,
    /** Set when converted with free codec/resolution choice instead of a preset. */
    val custom: Custom? = null,
    /** Trim range in seconds; null = whole clip. */
    val trim: ClosedFloatingPointRange<Double>? = null,
    val effects: Effects = Effects(),
    /** Added by auto mode (not by the user). */
    val auto: Boolean = false,
    /** The question about slow motion was answered (or never needs asking: auto mode). */
    val slowMoAsked: Boolean = false,
    /** The original was moved to the bin after converting. */
    val originalTrashed: Boolean = false,
) {
    /** Seconds of the source that get decoded. */
    val sourceSeconds: Double? get() = info?.let { i -> trim?.let { it.endInclusive - it.start } ?: i.durationSec }

    /**
     * The clip as the output will be: trimmed, cropped to 9:16, slowed down
     * (all frames at fps/factor, no sound), and SDR after a colour fix.
     */
    val effectiveInfo: ClipInfo? get() = info?.let { effects.applyTo(it, sourceSeconds!!) }
    /** The clip is waiting for an answer to "4× slow motion?". */
    val asksSlowMo: Boolean get() = !slowMoAsked && !auto && state == JobState.Ready && effects.slowMo == 1 &&
        info?.let { Effects.asksSlowMo(it.fps) } == true
    val trimStart: Double get() = trim?.start ?: 0.0
    fun spec(): OutputSpec? = effectiveInfo?.let { i -> custom?.let { CustomSpecs.spec(it, i) } ?: Presets.spec(preset, i) }
    val targetLabel: String get() = custom?.label ?: preset.label
    val suffix: String get() = custom?.suffix ?: preset.suffix
}

/** In-memory queue shared by the UI and the service (same process). */
object Jobs {
    private val nextId = AtomicLong(1)
    private val _all = MutableStateFlow<List<Job>>(emptyList())
    val all: StateFlow<List<Job>> = _all

    fun add(uri: Uri, name: String): Job? {
        if (_all.value.any { it.uri == uri }) return null
        val job = Job(nextId.getAndIncrement(), uri, name)
        _all.update { it + job }
        return job
    }

    fun get(id: Long): Job? = _all.value.firstOrNull { it.id == id }

    fun update(id: Long, f: (Job) -> Job) =
        _all.update { list -> list.map { if (it.id == id) f(it) else it } }

    /** The answer to the slow motion question for these clips. */
    fun answerSlowMo(ids: Collection<Long>, slow: Boolean) = ids.forEach { id ->
        update(id) { j ->
            j.copy(slowMoAsked = true, effects = if (slow) j.effects.copy(slowMo = Effects.ASK_FACTOR) else j.effects)
        }
    }

    fun setState(id: Long, state: JobState) = update(id) { it.copy(state = state) }

    fun remove(id: Long) = _all.update { list -> list.filterNot { it.id == id } }

    fun nextQueued(): Job? = _all.value.firstOrNull { it.state == JobState.Queued }

    /** Atomically takes the next queued job (marks it running), so parallel workers never share one. */
    @Synchronized
    fun claimNext(): Job? {
        val job = nextQueued() ?: return null
        setState(job.id, JobState.Running(0f, 0f, null))
        return get(job.id)
    }
}
