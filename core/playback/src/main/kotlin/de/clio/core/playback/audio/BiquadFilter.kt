package de.clio.core.playback.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Peaking equalizer filter. */
internal class BiquadFilter(
  val frequency: Int,
  channelCount: Int,
) {

  private var b0 = 1F
  private var b1 = 0F
  private var b2 = 0F
  private var a1 = 0F
  private var a2 = 0F

  private val x1 = FloatArray(channelCount)
  private val x2 = FloatArray(channelCount)
  private val y1 = FloatArray(channelCount)
  private val y2 = FloatArray(channelCount)

  fun setGain(
    gainDb: Int,
    sampleRate: Int,
  ) {
    val a = 10.0.pow(gainDb / 40.0)
    val w0 = 2.0 * PI * frequency / sampleRate
    val alpha = sin(w0) / (2.0 * Q)
    val a0 = 1.0 + alpha / a
    b0 = ((1.0 + alpha * a) / a0).toFloat()
    b1 = (-2.0 * cos(w0) / a0).toFloat()
    b2 = ((1.0 - alpha * a) / a0).toFloat()
    a1 = b1
    a2 = ((1.0 - alpha / a) / a0).toFloat()
  }

  fun process(
    x: Float,
    channel: Int,
  ): Float {
    val y = b0 * x + b1 * x1[channel] + b2 * x2[channel] - a1 * y1[channel] - a2 * y2[channel]
    x2[channel] = x1[channel]
    x1[channel] = x
    y2[channel] = y1[channel]
    y1[channel] = y
    return y
  }

  private companion object {
    const val Q = 1.2
  }
}
