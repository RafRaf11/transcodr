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
    data class Running(val progress: Float, val fps: Float, val etaSec: Long?) : JobState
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
    /** Encoder test: 2 s in every Engine.Mode, each saved separately. */
    val test: Boolean = false,
    val preset: Preset = Preset.PHONE,
    /** Set when converted with free codec/resolution choice instead of a preset. */
    val custom: Custom? = null,
    /** Trim range in seconds; null = whole clip. */
    val trim: ClosedFloatingPointRange<Double>? = null,
) {
    /** The clip as it will be converted: duration shortened to the trim. */
    val effectiveInfo: ClipInfo? get() = info?.let { i -> trim?.let { i.copy(durationSec = it.endInclusive - it.start) } ?: i }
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

    fun setState(id: Long, state: JobState) = update(id) { it.copy(state = state) }

    fun remove(id: Long) = _all.update { list -> list.filterNot { it.id == id } }

    fun nextQueued(): Job? = _all.value.firstOrNull { it.state == JobState.Queued }
}
