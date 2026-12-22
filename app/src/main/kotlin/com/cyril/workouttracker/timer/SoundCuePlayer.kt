package com.cyril.workouttracker.timer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Synthesizes crisp PCM workout timer tones in memory on the media stream (`USAGE_MEDIA`)
 * so cues stay audible even in Vibrate/Silent mode and obey media volume buttons, while
 * requesting transient AudioFocus ducking (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) so
 * background music dips briefly without pausing playback.
 */
class SoundCuePlayer(context: Context) {

  private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val pcmCache = ConcurrentHashMap<SoundCueType, ShortArray>()
  private var activeJob: Job? = null

  private val audioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
    .build()

  private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
    .setAudioAttributes(audioAttributes)
    .setOnAudioFocusChangeListener { }
    .build()

  @Synchronized
  fun play(cue: SoundCueType) {
    if (cue == SoundCueType.NONE) return
    val previous = activeJob
    activeJob = scope.launch {
      try {
        previous?.cancelAndJoin()
        val pcm = pcmCache.getOrPut(cue) { synthesizeCuePcm(cue, SAMPLE_RATE) }
        if (pcm.isEmpty()) return@launch

        runWithAudioFocus(
          request = { audioManager.requestAudioFocus(focusRequest) },
          abandon = { audioManager.abandonAudioFocusRequest(focusRequest) }
        ) {
          playPcmBuffer(pcm)
          delay(40L)
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (err: Throwable) {
        Log.w(TAG, "Failed to play timer cue $cue", err)
      }
    }
  }

  @Synchronized
  fun release() {
    activeJob?.cancel()
    runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
  }

  private suspend fun playPcmBuffer(pcm: ShortArray) {
    val byteSize = pcm.size * 2
    val track = AudioTrack.Builder()
      .setAudioAttributes(audioAttributes)
      .setAudioFormat(
        AudioFormat.Builder()
          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
          .setSampleRate(SAMPLE_RATE)
          .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
          .build()
      )
      .setBufferSizeInBytes(byteSize)
      .setTransferMode(AudioTrack.MODE_STATIC)
      .build()

    try {
      val written = track.write(pcm, 0, pcm.size)
      if (written > 0) {
        track.play()
        delay((pcm.size * 1000L) / SAMPLE_RATE + 120L)
      }
    } finally {
      runCatching { track.stop() }
      track.release()
    }
  }

  private data class TonePart(val freqHz: Double, val durationMs: Int)

  companion object {
    const val SAMPLE_RATE = 44_100
    private const val TAG = "SoundCuePlayer"
    private const val LEAD_SILENCE_MS = 20
    private const val TAIL_SILENCE_MS = 160
    private const val AMPLITUDE = 0.85

    internal suspend fun runWithAudioFocus(
      request: () -> Unit,
      abandon: () -> Unit,
      play: suspend () -> Unit
    ) {
      currentCoroutineContext().ensureActive()
      request()
      try {
        play()
      } finally {
        runCatching { abandon() }
      }
    }

    fun synthesizeCuePcm(cue: SoundCueType, sampleRate: Int = SAMPLE_RATE): ShortArray {
      if (cue == SoundCueType.NONE || sampleRate <= 0) return ShortArray(0)
      val parts = when (cue) {
        SoundCueType.LOW_BEEP -> listOf(TonePart(freqHz = 660.0, durationMs = 120))
        SoundCueType.TEN_SEC_WARNING -> listOf(
          TonePart(freqHz = 784.0, durationMs = 95),
          TonePart(freqHz = 0.0, durationMs = 60),
          TonePart(freqHz = 784.0, durationMs = 95)
        )
        SoundCueType.HIGH_BEEP -> listOf(TonePart(freqHz = 1046.5, durationMs = 250))
        SoundCueType.HALFWAY -> listOf(
          TonePart(freqHz = 880.0, durationMs = 70),
          TonePart(freqHz = 0.0, durationMs = 55),
          TonePart(freqHz = 880.0, durationMs = 70)
        )
        SoundCueType.STAGE_TRANSITION -> listOf(
          TonePart(freqHz = 523.25, durationMs = 95),
          TonePart(freqHz = 0.0, durationMs = 35),
          TonePart(freqHz = 659.25, durationMs = 95),
          TonePart(freqHz = 0.0, durationMs = 35),
          TonePart(freqHz = 783.99, durationMs = 170)
        )
        SoundCueType.FINISH_BEEP -> listOf(
          TonePart(freqHz = 987.7, durationMs = 135),
          TonePart(freqHz = 0.0, durationMs = 65),
          TonePart(freqHz = 987.7, durationMs = 135),
          TonePart(freqHz = 0.0, durationMs = 65),
          TonePart(freqHz = 1318.5, durationMs = 320)
        )
        SoundCueType.NONE -> return ShortArray(0)
      }

      val leadSamples = (sampleRate * LEAD_SILENCE_MS) / 1000
      val tailSamples = (sampleRate * TAIL_SILENCE_MS) / 1000
      val partCounts = parts.map { (sampleRate * it.durationMs) / 1000 }
      val totalSamples = leadSamples + partCounts.sum() + tailSamples
      val pcm = ShortArray(totalSamples)

      var cursor = leadSamples
      parts.forEachIndexed { idx, part ->
        val partSamples = partCounts[idx]
        if (part.freqHz > 0.0 && partSamples > 0) {
          val rampSamples = ((sampleRate * 8) / 1000).coerceAtLeast(1).coerceAtMost(partSamples / 2)
          for (i in 0 until partSamples) {
            val angle = 2.0 * PI * i * part.freqHz / sampleRate
            val envelope = when {
              i < rampSamples -> i.toDouble() / rampSamples
              i >= partSamples - rampSamples -> (partSamples - 1 - i).toDouble() / rampSamples
              else -> 1.0
            }
            pcm[cursor + i] = (sin(angle) * envelope * Short.MAX_VALUE * AMPLITUDE).toInt().toShort()
          }
        }
        cursor += partSamples
      }

      return pcm
    }
  }
}
