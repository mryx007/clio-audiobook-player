package de.clio.core.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import de.clio.core.data.EqualizerPreset
import de.clio.core.data.EqualizerSetting
import de.clio.core.playback.misc.Decibel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Suppress("DEPRECATION")
class AudioEffectsProcessorTest {

  private val processor = AudioEffectsProcessor()

  @Test
  fun `audio passes unchanged without effects`() {
    configure()
    val input = sine(frequency = 440, amplitude = 20_000)

    assertTrue(processor.isActive)
    assertContentEquals(expected = input, actual = process(input) + drain())
  }

  @Test
  fun `boost set during playback applies without a flush`() {
    configure()
    val input = sine(frequency = 440, amplitude = 1000)
    val _ = process(input)

    processor.setGain(Decibel(12F))
    val _ = process(input)

    assertEquals(expected = 12.0, actual = levelChangeDb(input, process(input)), absoluteTolerance = 0.2)
  }

  @Test
  fun `equalizer set during playback applies without a flush`() {
    configure()
    val input = sine(frequency = 2000, amplitude = 1000)
    val _ = process(input)

    processor.setEqualizer(EqualizerSetting.VocalClarity)
    val _ = process(input)

    assertTrue(levelChangeDb(input, process(input)) > 6)
  }

  @Test
  fun `maximum boost on loud audio stays clean`() {
    processor.setGain(Decibel(18F))
    configure()
    val input = sine(frequency = 440, amplitude = 25_000)
    val _ = process(input)

    val output = process(input)

    assertTrue(output.maxOf { abs(it.toInt()) } <= 32_700)
    assertTrue(distortion(output, frequency = 440) < 0.01)
  }

  @Test
  fun `sudden peak after silence is not clipped`() {
    processor.setGain(Decibel(18F))
    configure()
    val input = ShortArray(4000) + sine(frequency = 440, amplitude = 32_000)

    val output = process(input) + drain()

    assertEquals(expected = input.size, actual = output.size)
    assertTrue(output.maxOf { abs(it.toInt()) } <= 32_700)
  }

  @Test
  fun `every preset differs audibly from the others`() {
    val frequencies = listOf(125, 250, 1000, 2000, 4000, 8000)
    val levels = EqualizerPreset.entries.associateWith { preset ->
      frequencies.map { frequency ->
        val effects = AudioEffectsProcessor()
        effects.setEqualizer(preset.setting)
        configure(effects)
        val input = sine(frequency = frequency, amplitude = 1000)
        val _ = process(input, effects)
        levelChangeDb(input, process(input, effects))
      }
    }

    for ((first, firstLevels) in levels) {
      for ((second, secondLevels) in levels) {
        if (first == second) continue
        val largestDifference = firstLevels.zip(secondLevels).maxOf { (a, b) -> abs(a - b) }
        assertTrue(largestDifference >= 6, "$first and $second differ by only $largestDifference dB")
      }
    }
  }

  @Test
  fun `previous preset values are upgraded`() {
    assertEquals(
      expected = EqualizerSetting.VocalClarity,
      actual = EqualizerSetting.fromString("-8,-6,0,-3,0,4,7,6,2,0"),
    )
  }

  @Test
  fun `setting serialization and deserialization`() {
    val setting = EqualizerSetting(listOf(-12, -6, 0, 3, 6, 9, 12, -3, 0, 1))

    assertEquals(expected = setting, actual = EqualizerSetting.fromString(setting.serialize()))
  }

  private fun configure(effects: AudioEffectsProcessor = processor) {
    effects.configure(AudioProcessor.AudioFormat(SAMPLE_RATE, 1, C.ENCODING_PCM_16BIT))
    effects.flush()
  }

  private fun process(
    input: ShortArray,
    effects: AudioEffectsProcessor = processor,
  ): ShortArray {
    val buffer = ByteBuffer.allocateDirect(input.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    buffer.asShortBuffer().put(input)
    effects.queueInput(buffer)
    return effects.output.toShorts()
  }

  private fun drain(): ShortArray {
    processor.queueEndOfStream()
    return processor.output.toShorts()
  }

  private fun ByteBuffer.toShorts(): ShortArray {
    val shorts = order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return ShortArray(shorts.remaining()).also { shorts.get(it) }
  }

  private fun sine(
    frequency: Int,
    amplitude: Int,
  ) = ShortArray(SAMPLE_RATE) { (amplitude * sin(2 * PI * frequency * it / SAMPLE_RATE)).roundToInt().toShort() }

  private fun rms(samples: ShortArray) = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)

  private fun levelChangeDb(
    input: ShortArray,
    output: ShortArray,
  ) = 20 * log10(rms(output) / rms(input))

  // share of the signal that is not the original tone
  private fun distortion(
    samples: ShortArray,
    frequency: Int,
  ): Double {
    val phase = samples.indices.map { 2 * PI * frequency * it / SAMPLE_RATE }
    val sinPart = samples.indices.sumOf { samples[it] * sin(phase[it]) } * 2 / samples.size
    val cosPart = samples.indices.sumOf { samples[it] * kotlin.math.cos(phase[it]) } * 2 / samples.size
    val tone = sqrt((sinPart * sinPart + cosPart * cosPart) / 2)
    val total = rms(samples)
    return sqrt((total * total - tone * tone).coerceAtLeast(0.0)) / total
  }

  private companion object {
    const val SAMPLE_RATE = 44_100
  }
}
