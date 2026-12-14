package com.minimal.ailauncher.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class WhisperModelSpec(
    val id: String,
    val displayName: String,
    val fileName: String,
    val sizeLabel: String,
    val downloadUrl: String
)

object WhisperModelManager {

    val AVAILABLE_MODELS = listOf(
        WhisperModelSpec(
            id = "tiny.en-q5_1",
            displayName = "Tiny English (Fastest)",
            fileName = "ggml-tiny.en-q5_1.bin",
            sizeLabel = "~32 MB",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.en-q5_1.bin"
        ),
        WhisperModelSpec(
            id = "tiny-q5_1",
            displayName = "Tiny Multilingual",
            fileName = "ggml-tiny-q5_1.bin",
            sizeLabel = "~32 MB",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin"
        ),
        WhisperModelSpec(
            id = "base.en-q5_1",
            displayName = "Base English (Higher Accuracy)",
            fileName = "ggml-base.en-q5_1.bin",
            sizeLabel = "~60 MB",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.en-q5_1.bin"
        )
    )

    fun getModelsDir(context: Context): File {
        return File(context.filesDir, "whisper").apply { mkdirs() }
    }

    fun getModelFile(context: Context, modelId: String): File {
        val spec = AVAILABLE_MODELS.firstOrNull { it.id == modelId } ?: AVAILABLE_MODELS.first()
        return File(getModelsDir(context), spec.fileName)
    }

    fun isModelDownloaded(context: Context, modelId: String): Boolean {
        val file = getModelFile(context, modelId)
        return file.exists() && file.length() > 1_000_000L
    }

    fun deleteModel(context: Context, modelId: String) {
        val file = getModelFile(context, modelId)
        if (file.exists()) {
            file.delete()
        }
    }

    suspend fun downloadModel(
        context: Context,
        modelId: String,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val spec = AVAILABLE_MODELS.firstOrNull { it.id == modelId } ?: AVAILABLE_MODELS.first()
            val target = File(getModelsDir(context), spec.fileName)
            val tmp = File(getModelsDir(context), "${spec.fileName}.tmp")

            val conn = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                error("Download failed (HTTP $code)")
            }

            val totalBytes = conn.contentLengthLong
            var downloaded = 0L

            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0) {
                            onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            onProgress(1f)
            target
        }
    }
}
