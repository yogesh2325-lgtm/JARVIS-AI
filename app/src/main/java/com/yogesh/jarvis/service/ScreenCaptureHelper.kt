package com.yogesh.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

object ScreenCaptureHelper {
    private val executor = Executors.newSingleThreadExecutor()

    fun captureJpeg(service: AccessibilityService, onResult: (ByteArray?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        var hwBmp: Bitmap? = null
                        var softBmp: Bitmap? = null
                        var scaledBmp: Bitmap? = null
                        try {
                            hwBmp = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            softBmp = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                            if (softBmp == null) {
                                onResult(null)
                                return
                            }
                            val maxDim = 720f
                            val scale = minOf(maxDim / softBmp.width, maxDim / softBmp.height, 1f)
                            val finalBmp = if (scale < 1f) {
                                scaledBmp = Bitmap.createScaledBitmap(
                                    softBmp,
                                    (softBmp.width * scale).toInt().coerceAtLeast(1),
                                    (softBmp.height * scale).toInt().coerceAtLeast(1),
                                    true
                                )
                                scaledBmp
                            } else softBmp

                            val out = ByteArrayOutputStream()
                            finalBmp.compress(Bitmap.CompressFormat.JPEG, 58, out)
                            onResult(out.toByteArray())
                        } catch (_: Exception) {
                            onResult(null)
                        } finally {
                            try { screenshot.hardwareBuffer.close() } catch (_: Exception) {}
                            try { hwBmp?.recycle() } catch (_: Exception) {}
                            try { scaledBmp?.recycle() } catch (_: Exception) {}
                            try { softBmp?.recycle() } catch (_: Exception) {}
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        onResult(null)
                    }
                }
            )
        } catch (_: Exception) {
            onResult(null)
        }
    }
}
