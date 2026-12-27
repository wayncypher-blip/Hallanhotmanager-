package com.hallan.hotmanager

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object AppLockIntruderHelper {
    private val capturing = AtomicBoolean(false)

    fun dir(c: Context): File = File(c.applicationContext.filesDir, "applock_intruders").apply { mkdirs() }

    fun listPhotos(c: Context): List<File> =
        dir(c).listFiles()?.filter { it.isFile && it.name.endsWith(".jpg", true) }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun clearPhotos(c: Context): Int {
        var count = 0
        listPhotos(c).forEach { if (it.delete()) count++ }
        return count
    }

    fun hasCameraPermission(c: Context): Boolean =
        ContextCompat.checkSelfPermission(c, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun captureAsync(c: Context) {
        val ctx = c.applicationContext
        if (!hasCameraPermission(ctx)) return
        if (!capturing.compareAndSet(false, true)) return

        val thread = HandlerThread("hhm-intruder-cam").apply { start() }
        val handler = Handler(thread.looper)

        fun finishAll(cam: CameraDevice?, reader: ImageReader?) {
            runCatching { cam?.close() }
            runCatching { reader?.close() }
            runCatching { thread.quitSafely() }
            capturing.set(false)
        }

        try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: run {
                finishAll(null, null); return
            }
            var chosenId: String? = null
            var chosenSize = Size(640, 480)
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_FRONT || chosenId == null) {
                    chosenId = id
                    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    val sizes = map?.getOutputSizes(ImageFormat.JPEG)
                    if (!sizes.isNullOrEmpty()) {
                        chosenSize = sizes.filter { it.width <= 1280 && it.height <= 960 }
                            .maxByOrNull { it.width * it.height } ?: sizes.first()
                    }
                    if (facing == CameraCharacteristics.LENS_FACING_FRONT) break
                }
            }
            val camId = chosenId ?: run { finishAll(null, null); return }

            val reader = ImageReader.newInstance(chosenSize.width, chosenSize.height, ImageFormat.JPEG, 1)
            var activeCam: CameraDevice? = null
            var saved = false

            handler.postDelayed({
                if (!saved) finishAll(activeCam, reader)
            }, 6000L)

            reader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val outFile = File(dir(ctx), "INTRUDER_$ts.jpg")
                    FileOutputStream(outFile).use { it.write(bytes) }
                    saved = true
                    pruneOldest(ctx, 25)
                } catch (_: Exception) {
                } finally {
                    img.close()
                    finishAll(activeCam, reader)
                }
            }, handler)

            cm.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    activeCam = camera
                    try {
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                try {
                                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(reader.surface)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                        set(CaptureRequest.JPEG_ORIENTATION, 270)
                                    }
                                    session.capture(req.build(), null, handler)
                                } catch (_: Exception) {
                                    finishAll(camera, reader)
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                finishAll(camera, reader)
                            }
                        }, handler)
                    } catch (_: Exception) {
                        finishAll(camera, reader)
                    }
                }

                override fun onDisconnected(camera: CameraDevice) = finishAll(camera, reader)
                override fun onError(camera: CameraDevice, error: Int) = finishAll(camera, reader)
            }, handler)
        } catch (_: SecurityException) {
            finishAll(null, null)
        } catch (_: Exception) {
            finishAll(null, null)
        }
    }

    private fun pruneOldest(c: Context, maxKeep: Int) {
        val list = listPhotos(c)
        if (list.size > maxKeep) {
            list.drop(maxKeep).forEach { it.delete() }
        }
    }
}
