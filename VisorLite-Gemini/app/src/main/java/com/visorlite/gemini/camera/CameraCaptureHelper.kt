package com.visorlite.gemini.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.max

interface PhotoCaptureProvider {
    suspend fun captureJpeg(): ByteArray?
}

/**
 * Делает снимок через CameraX в фоновом сервисе (LifecycleService).
 * При желании сюда можно подставить источник фото с очков, реализовав PhotoCaptureProvider.
 */
class PhoneCameraCaptureHelper(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) : PhotoCaptureProvider {

    private val cameraExecutor = Executors.newSingleThreadExecutor()

    override suspend fun captureJpeg(): ByteArray? {
        val provider = getCameraProvider() ?: return null
        val tempFile = File.createTempFile("visor_capture_", ".jpg", context.cacheDir)

        val savedFile = suspendCancellableCoroutine<File?> { cont ->
            ContextCompat.getMainExecutor(context).execute {
                try {
                    val imageCapture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build()

                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        imageCapture
                    )

                    val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
                    imageCapture.takePicture(
                        outputOptions,
                        cameraExecutor,
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                ContextCompat.getMainExecutor(context).execute {
                                    provider.unbindAll()
                                }
                                if (cont.isActive) cont.resume(tempFile)
                            }

                            override fun onError(exception: ImageCaptureException) {
                                ContextCompat.getMainExecutor(context).execute {
                                    provider.unbindAll()
                                }
                                tempFile.delete()
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (_: Exception) {
                    tempFile.delete()
                    if (cont.isActive) cont.resume(null)
                }
            }
        } ?: return null

        return withContext(Dispatchers.IO) {
            try {
                compressJpeg(savedFile, maxDimension = 1280, quality = 80)
            } finally {
                savedFile.delete()
            }
        }
    }

    private suspend fun getCameraProvider(): ProcessCameraProvider? =
        suspendCancellableCoroutine { cont ->
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                {
                    val result = runCatching { future.get() }.getOrNull()
                    if (cont.isActive) cont.resume(result)
                },
                ContextCompat.getMainExecutor(context)
            )
        }

    private fun compressJpeg(file: File, maxDimension: Int, quality: Int): ByteArray? {
        val original = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        val largest = max(original.width, original.height)
        val bitmap = if (largest > maxDimension) {
            val scale = maxDimension.toFloat() / largest.toFloat()
            val w = (original.width * scale).toInt().coerceAtLeast(1)
            val h = (original.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(original, w, h, true).also {
                if (it != original) original.recycle()
            }
        } else {
            original
        }

        return ByteArrayOutputStream().use { baos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            bitmap.recycle()
            baos.toByteArray()
        }
    }

    fun shutdown() {
        cameraExecutor.shutdown()
    }
}
