package de.clio.core.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import de.clio.core.data.EqualizerSetting
import de.clio.core.playback.misc.Decibel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Equalizer, volume boost and limiter in one processor, so that nothing clips between the stages.
 *
 * It stays active even without any effect: the audio sink only picks up changes of [isActive] when it is flushed, so an inactive processor
 * would ignore changes made during playback.
 */
@SingleIn(AppScope::class)
@Inject
class AudioEffectsProcessor : BaseAudioProcessor() {

  @Volatile
  private var setting: EqualizerSetting = EqualizerSetting.Flat

  @Volatile
  private var targetGain: Float = 1F

  // only touched by the audio thread
  private var appliedSetting: EqualizerSetting? = null
  private var filters: List<BiquadFilter> = emptyList()
  private var currentGain = 1F
  private var gainSmoothing = 1F
  private var limiter: LookaheadLimiter? = null
  private var frame = FloatArray(0)

  fun setEqualizer(newSetting: EqualizerSetting) {
    setting = newSetting
  }

  fun getEqualizer(): EqualizerSetting = setting

  fun setGain(gain: Decibel) {
    targetGain = 10F.pow(gain.value.coerceAtLeast(0F) / 20F)
  }

  override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
    if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
      throw UnhandledAudioFormatException(inputAudioFormat)
    }
    return inputAudioFormat
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val limiter = limiter ?: return
    val channelCount = frame.size
    val frameCount = inputBuffer.remaining() / (2 * channelCount)
    if (frameCount == 0) return

    applySetting()
    inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
    val output = replaceOutputBuffer(limiter.outputFrames(frameCount) * 2 * channelCount)
    val target = targetGain
    repeat(frameCount) {
      currentGain += (target - currentGain) * gainSmoothing
      for (channel in 0 until channelCount) {
        var sample = inputBuffer.short.toFloat()
        for (i in filters.indices) {
          sample = filters[i].process(sample, channel)
        }
        frame[channel] = sample * currentGain
      }
      if (limiter.process(frame)) {
        output.putFrame()
      }
    }
    output.flip()
  }

  override fun onQueueEndOfStream() {
    val limiter = limiter ?: return
    val pending = limiter.pendingFrames
    if (pending == 0) return

    val output = replaceOutputBuffer(pending * 2 * frame.size)
    frame.fill(0F)
    var remaining = pending
    while (remaining > 0) {
      if (limiter.process(frame)) {
        output.putFrame()
        remaining--
      }
      frame.fill(0F)
    }
    output.flip()
    limiter.reset()
  }

  @Deprecated("Deprecated in Java")
  @Suppress("DEPRECATION")
  override fun onFlush() {
    val sampleRate = inputAudioFormat.sampleRate
    val channelCount = inputAudioFormat.channelCount
    if (sampleRate <= 0 || channelCount <= 0) return

    frame = FloatArray(channelCount)
    limiter = LookaheadLimiter(sampleRate, channelCount)
    gainSmoothing = (1F / (GAIN_RAMP_SECONDS * sampleRate)).coerceAtMost(1F)
    currentGain = targetGain
    appliedSetting = null
    filters = emptyList()
  }

  override fun onReset() {
    limiter = null
    appliedSetting = null
    filters = emptyList()
  }

  private fun ByteBuffer.putFrame() {
    for (sample in frame) {
      putShort(sample.roundToInt().coerceIn(-32768, 32767).toShort())
    }
  }

  private fun applySetting() {
    val setting = setting
    if (setting === appliedSetting) return
    appliedSetting = setting

    val sampleRate = inputAudioFormat.sampleRate
    val previous = filters.associateBy { it.frequency }
    filters = BAND_FREQUENCIES.zip(setting.bands)
      .filter { (frequency, gainDb) -> gainDb != 0 && frequency < sampleRate / 2 }
      .map { (frequency, gainDb) ->
        (previous[frequency] ?: BiquadFilter(frequency, frame.size)).also { it.setGain(gainDb, sampleRate) }
      }
  }

  private companion object {
    val BAND_FREQUENCIES = listOf(31, 63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    const val GAIN_RAMP_SECONDS = 0.02F
  }
}
