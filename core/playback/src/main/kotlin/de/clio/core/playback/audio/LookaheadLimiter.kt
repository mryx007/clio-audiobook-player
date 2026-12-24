package de.clio.core.playback.audio

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Keeps peaks within the 16 bit range by lowering the volume ahead of them, instead of cutting the waveform off.
 *
 * The output is delayed by the look ahead time.
 */
internal class LookaheadLimiter(
  sampleRate: Int,
  private val channelCount: Int,
) {

  private val window = max(1, sampleRate * LOOKAHEAD_MS / 1000)
  private val release = 1F - exp(-1000F / (RELEASE_MS * sampleRate))

  private val delayed = FloatArray(window * channelCount)
  private val gains = FloatArray(window) { 1F }
  private var gainSum = window.toDouble()

  // monotonic queue, holding the minimum of the required gains within the window at its head
  private val minGains = FloatArray(window)
  private val minPositions = LongArray(window)
  private var head = 0
  private var size = 0

  private var position = 0L
  private var heldGain = 1F

  var pendingFrames = 0
    private set

  fun outputFrames(inputFrames: Int): Int = max(0, pendingFrames + inputFrames - (window - 1))

  /**
   * Feeds a frame. Returns true if [frame] now contains an output frame.
   */
  fun process(frame: FloatArray): Boolean {
    var peak = 0F
    for (sample in frame) {
      peak = max(peak, abs(sample))
    }
    val required = if (peak > CEILING) CEILING / peak else 1F

    if (size > 0 && minPositions[head] <= position - window) {
      head = (head + 1) % window
      size--
    }
    while (size > 0 && minGains[(head + size - 1) % window] >= required) {
      size--
    }
    val tail = (head + size) % window
    minGains[tail] = required
    minPositions[tail] = position
    size++

    val minimum = minGains[head]
    heldGain = if (minimum < heldGain) minimum else heldGain + (minimum - heldGain) * release

    val slot = (position % window).toInt()
    gainSum += heldGain - gains[slot]
    gains[slot] = heldGain
    val gain = (gainSum / window).toFloat()

    frame.copyInto(delayed, slot * channelCount)
    position++
    pendingFrames++
    if (pendingFrames < window) return false

    val oldest = (position % window).toInt() * channelCount
    for (channel in 0 until channelCount) {
      frame[channel] = delayed[oldest + channel] * gain
    }
    pendingFrames--
    return true
  }

  fun reset() {
    gains.fill(1F)
    gainSum = window.toDouble()
    head = 0
    size = 0
    position = 0L
    heldGain = 1F
    pendingFrames = 0
  }

  private companion object {
    const val CEILING = 32_700F
    const val LOOKAHEAD_MS = 5
    const val RELEASE_MS = 150F
  }
}
