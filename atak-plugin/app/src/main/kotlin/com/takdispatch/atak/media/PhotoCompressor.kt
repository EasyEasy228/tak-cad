package com.takdispatch.atak.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.takdispatch.core.models.IncidentPhoto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

object PhotoCompressor {

    const val MAX_SIDE_PX = 1024
    const val JPEG_QUALITY = 80

    fun computeTargetDimensions(width: Int, height: Int, maxSide: Int = MAX_SIDE_PX): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val longest = max(width, height)
        if (longest <= maxSide) return width to height
        val scale = maxSide.toDouble() / longest.toDouble()
        val newW = (width * scale).roundToInt().coerceAtLeast(1)
        val newH = (height * scale).roundToInt().coerceAtLeast(1)
        return newW to newH
    }

    fun sha256ShortHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    fun compressFile(sourceFile: File, outputDir: File): IncidentPhoto? {
        if (!sourceFile.isFile) return null
        val original = BitmapFactory.decodeFile(sourceFile.absolutePath) ?: return null
        return try {
            val (tw, th) = computeTargetDimensions(original.width, original.height, MAX_SIDE_PX)
            val scaled = if (tw != original.width || th != original.height) {
                Bitmap.createScaledBitmap(original, tw, th, true)
            } else {
                original
            }
            try {
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
                val bytes = baos.toByteArray()
                val hash = sha256ShortHex(bytes)

                if (!outputDir.exists()) outputDir.mkdirs()
                val outFile = File(outputDir, "dispatch_$hash.jpg")
                FileOutputStream(outFile).use { it.write(bytes) }

                IncidentPhoto(
                    url = "file://${outFile.absolutePath}",
                    localHash = hash
                )
            } finally {
                if (scaled !== original) scaled.recycle()
            }
        } finally {
            original.recycle()
        }
    }
}
