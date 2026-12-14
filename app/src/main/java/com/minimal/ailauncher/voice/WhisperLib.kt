package com.minimal.ailauncher.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * JNI bridge to native whisper.cpp (libwhisper_jni.so).
 */
object WhisperLib {
    init {
        System.loadLibrary("whisper_jni")
    }

    external fun nativeInitContext(modelPath: String): Long
    external fun nativeFreeContext(contextPtr: Long)
    external fun nativeTranscribe(contextPtr: Long, audioData: FloatArray, numThreads: Int): String
}

/**
 * Thread-safe on-device Whisper transcription engine.
 */
class WhisperEngine {
    private val mutex = Mutex()
    private var contextPtr: Long = 0L
    private var loadedModelPath: String? = null

    suspend fun transcribe(modelFile: File, samples: FloatArray): String = withContext(Dispatchers.Default) {
        if (!modelFile.exists() || samples.isEmpty()) return@withContext ""

        mutex.withLock {
            if (loadedModelPath != modelFile.absolutePath || contextPtr == 0L) {
                if (contextPtr != 0L) {
                    WhisperLib.nativeFreeContext(contextPtr)
                    contextPtr = 0L
                }
                val ptr = WhisperLib.nativeInitContext(modelFile.absolutePath)
                if (ptr == 0L) return@withLock ""
                contextPtr = ptr
                loadedModelPath = modelFile.absolutePath
            }

            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            WhisperLib.nativeTranscribe(contextPtr, samples, threads).trim()
        }
    }

    suspend fun release() {
        mutex.withLock {
            if (contextPtr != 0L) {
                WhisperLib.nativeFreeContext(contextPtr)
                contextPtr = 0L
                loadedModelPath = null
            }
        }
    }
}
