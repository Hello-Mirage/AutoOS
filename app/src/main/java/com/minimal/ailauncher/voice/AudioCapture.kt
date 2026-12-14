package com.minimal.ailauncher.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures 16 kHz mono 16-bit PCM audio and converts it to normalized FloatArray [-1f, 1f]
 * for Whisper on-device transcription.
 */
class AudioCapture {

    private var audioRecord: AudioRecord? = null
    private var recordJob: Job? = null
    private val isRecording = AtomicBoolean(false)
    private val samples = ArrayList<Float>(SAMPLE_RATE * 10)

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope): Boolean {
        if (isRecording.get()) return false

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }

        synchronized(samples) {
            samples.clear()
        }
        audioRecord = recorder
        isRecording.set(true)
        recorder.startRecording()

        recordJob = scope.launch(Dispatchers.IO) {
            val shortBuf = ShortArray(minBuf / 2)
            while (isActive && isRecording.get()) {
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                if (read > 0) {
                    synchronized(samples) {
                        if (samples.size < MAX_SAMPLES) {
                            for (i in 0 until read) {
                                samples.add(shortBuf[i] / 32768.0f)
                            }
                        }
                    }
                }
            }
        }
        return true
    }

    fun stopAndGetSamples(): FloatArray {
        isRecording.set(false)
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        recordJob?.cancel()
        recordJob = null

        synchronized(samples) {
            val out = FloatArray(samples.size)
            for (i in samples.indices) {
                out[i] = samples[i]
            }
            samples.clear()
            return out
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val MAX_SAMPLES = SAMPLE_RATE * 30 // 30 seconds cap
    }
}
