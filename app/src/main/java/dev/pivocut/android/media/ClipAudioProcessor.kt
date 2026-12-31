package dev.pivocut.android.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

@UnstableApi
internal class ClipAudioProcessor(effects: ClipEffects, durationMs: Long, private val timelineOffsetMs: Long = 0L) : BaseAudioProcessor() {
    private data class Settings(val effects: ClipEffects, val durationMs: Long)
    private data class Seek(val positionMs: Long)

    @Volatile private var settings = Settings(effects.forDuration(durationMs), durationMs)
    @Volatile private var requestedSeek = Seek(0L)
    private var appliedSeek = requestedSeek
    private var frames = 0L

    init { require(effects.validationError() == null) { effects.validationError().orEmpty() } }

    fun update(effects: ClipEffects, durationMs: Long) {
        require(effects.validationError() == null) { effects.validationError().orEmpty() }
        settings = Settings(effects.forDuration(durationMs), durationMs)
    }

    fun seekTo(positionMs: Long) {
        requestedSeek = Seek(positionMs.coerceIn(0L, settings.durationMs))
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        appliedSeek = requestedSeek
        frames = 0L
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val seek = requestedSeek
        if (seek !== appliedSeek) {
            appliedSeek = seek
            frames = 0L
        }
        val current = settings
        val effect = current.effects
        val format = inputAudioFormat
        require(inputBuffer.remaining() % format.bytesPerFrame == 0) { "Audio must contain complete PCM frames." }
        inputBuffer.order(ByteOrder.nativeOrder())
        val output = replaceOutputBuffer(inputBuffer.remaining())
        while (inputBuffer.hasRemaining()) {
            val timeUs = (timelineOffsetMs + appliedSeek.positionMs) * 1_000L + frames * 1_000_000L / format.sampleRate
            val gain = effect.audioVolume * fadeFactor(timeUs, current.durationMs, effect.audioFadeIn, effect.audioFadeOut)
            repeat(format.channelCount) {
                if (format.encoding == C.ENCODING_PCM_FLOAT) {
                    output.putFloat((inputBuffer.float * gain).coerceIn(-1f, 1f))
                } else {
                    output.putShort((inputBuffer.short * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                }
            }
            frames++
        }
        output.flip()
    }
}
