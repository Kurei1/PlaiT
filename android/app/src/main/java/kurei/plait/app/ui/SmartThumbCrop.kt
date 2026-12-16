package kurei.plait.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PointF
import android.media.FaceDetector
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Smart Coil3 square-crop transformation for rectangular thumbnails (e.g. YouTube 16:9 / 4:3):
 * 1. Strips YouTube's top/bottom black letterbox bars (e.g. hqdefault.jpg 4:3 bars).
 * 2. Detects faces via built-in Android [FaceDetector] and focuses the square crop on the face.
 * 3. Otherwise detects concentrated high-contrast typography/text blocks and focuses on them.
 * 4. If neither is clearly present (undefined/uniform), falls back cleanly to exact center crop.
 * Already-square images (e.g. SoundCloud covers or calibrated playlist covers) pass through untouched.
 */
class SmartSquareCropTransformation : Transformation() {
    override val cacheKey: String = "plait_smart_square_crop_v1"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap = cropBitmap(input)

    companion object {
        fun cropBitmap(input: Bitmap): Bitmap {
            val w = input.width
            val h = input.height
            if (w <= 8 || h <= 8) return input

            // 1. Detect & strip solid black letterbox bars at top/bottom (common on YouTube hqdefault.jpg)
            val (topBar, bottomBar) = detectLetterboxBars(input)
            val activeTop = topBar
            val activeH = (h - topBar - bottomBar).coerceAtLeast(1)

            // If already roughly square, just strip bars (if any) and return
            if (w <= activeH * 1.12f && activeH <= w * 1.12f) {
                return if (topBar > 0 || bottomBar > 0) {
                    Bitmap.createBitmap(input, 0, activeTop, w, activeH)
                } else {
                    input
                }
            }

            // Portrait image (rare): center-crop vertically
            if (activeH > w) {
                val cropY = activeTop + ((activeH - w) / 2)
                return Bitmap.createBitmap(input, 0, cropY.coerceIn(0, h - w), w, w)
            }

            // Horizontal rectangular image (w > activeH): choose smart horizontal cropX in [0, w - activeH]
            val cropSide = activeH
            val maxCropX = (w - cropSide).coerceAtLeast(0)
            if (maxCropX == 0) {
                return Bitmap.createBitmap(input, 0, activeTop, cropSide, cropSide)
            }

            val activeBmp = if (topBar > 0 || bottomBar > 0) {
                Bitmap.createBitmap(input, 0, activeTop, w, activeH)
            } else {
                input
            }

            val focusCenterX: Float? = detectFaceCenterX(activeBmp) ?: detectTextClusterCenterX(activeBmp, cropSide)

            val cropX = if (focusCenterX != null) {
                (focusCenterX - cropSide / 2f).roundToInt().coerceIn(0, maxCropX)
            } else {
                maxCropX / 2
            }

            val result = Bitmap.createBitmap(activeBmp, cropX, 0, cropSide, cropSide)
            if (activeBmp !== input) activeBmp.recycle()
            return result
        }

        private fun detectLetterboxBars(bmp: Bitmap): Pair<Int, Int> {
        val w = bmp.width
        val h = bmp.height
        val maxScan = (h * 0.22f).toInt().coerceAtLeast(1)
        val stepX = (w / 16).coerceAtLeast(1)

        fun isBlackRow(y: Int): Boolean {
            var x = 0
            while (x < w) {
                val px = bmp.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (r > 18 || g > 18 || b > 18) return false
                x += stepX
            }
            return true
        }

        var top = 0
        while (top < maxScan && isBlackRow(top)) top++
        var bottom = 0
        while (bottom < maxScan && isBlackRow(h - 1 - bottom)) bottom++

        // Only strip if both top and bottom look like symmetrical letterbox bars
        return if (top >= 4 && bottom >= 4 && abs(top - bottom) <= max(6, (h * 0.05f).toInt())) {
            top to bottom
        } else {
            0 to 0
        }
    }

    /** Detects faces using built-in Android [FaceDetector] on a fast RGB_565 downscaled bitmap. */
    private fun detectFaceCenterX(src: Bitmap): Float? {
        return runCatching {
            val targetW = min(src.width, 240) and 0xFFFE // FaceDetector requires even width
            if (targetW < 32) return null
            val scale = targetW.toFloat() / src.width.toFloat()
            val targetH = (src.height * scale).roundToInt().coerceAtLeast(24)

            val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)
            val rgb565 = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.RGB_565)
            Canvas(rgb565).drawBitmap(scaled, 0f, 0f, null)
            if (scaled !== src) scaled.recycle()

            val faces = arrayOfNulls<FaceDetector.Face>(3)
            val found = FaceDetector(targetW, targetH, 3).findFaces(rgb565, faces)
            rgb565.recycle()
            if (found <= 0) return null

            val validFaces = mutableListOf<Pair<Float, Float>>() // (x, weight)
            val pt = PointF()
            for (i in 0 until found) {
                val f = faces[i] ?: continue
                if (f.confidence() < 0.35f) continue
                f.getMidPoint(pt)
                val weight = f.confidence() * (1f + f.eyesDistance() / targetW.toFloat())
                validFaces += (pt.x / scale) to weight
            }
            if (validFaces.isEmpty()) return null
            // Single face -> focus on that face.
            // Multiple faces (e.g. duet/split-portrait) -> frame the weighted center between them instead of picking one side!
            if (validFaces.size == 1) {
                validFaces[0].first
            } else {
                var sumX = 0f
                var sumW = 0f
                for ((x, w) in validFaces) {
                    sumX += x * w
                    sumW += w
                }
                if (sumW > 0f) sumX / sumW else null
            }
        }.getOrNull()
    }

    /**
     * Detects concentrated high-contrast typography/text strokes via sliding-window edge density.
     * Returns the X center in [src] pixel coordinates if a clear off-center text block exists, else null.
     */
    private fun detectTextClusterCenterX(src: Bitmap, cropSide: Int): Float? {
        return runCatching {
            val smallW = min(src.width, 120)
            if (smallW < 32) return null
            val scale = smallW.toFloat() / src.width.toFloat()
            val smallH = (src.height * scale).roundToInt().coerceAtLeast(18)
            val winW = (cropSide * scale).roundToInt().coerceIn(8, smallW)
            if (winW >= smallW - 2) return null

            val small = Bitmap.createScaledBitmap(src, smallW, smallH, true)
            val pixels = IntArray(smallW * smallH)
            small.getPixels(pixels, 0, smallW, 0, 0, smallW, smallH)
            if (small !== src) small.recycle()

            // Luma array
            val luma = IntArray(smallW * smallH)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                luma[i] = (r * 77 + g * 150 + b * 29) shr 8
            }

            // Column-wise sharp high-contrast transition energy (characteristic of text strokes)
            val colEnergy = FloatArray(smallW)
            for (y in 1 until smallH - 1) {
                val rowOff = y * smallW
                for (x in 1 until smallW - 1) {
                    val idx = rowOff + x
                    val gx = abs(luma[idx + 1] - luma[idx - 1])
                    val gy = abs(luma[idx + smallW] - luma[idx - smallW])
                    val edge = gx + gy
                    if (edge > 58) {
                        colEnergy[x] += edge.toFloat()
                    }
                }
            }

            // Prefix sums for O(W) sliding window
            val prefix = FloatArray(smallW + 1)
            for (x in 0 until smallW) prefix[x + 1] = prefix[x] + colEnergy[x]

            val maxStart = smallW - winW
            val centerStart = maxStart / 2
            val centerScore = prefix[centerStart + winW] - prefix[centerStart]

            var bestStart = centerStart
            var bestScore = centerScore
            for (start in 0..maxStart) {
                val s = prefix[start + winW] - prefix[start]
                if (s > bestScore) {
                    bestScore = s
                    bestStart = start
                }
            }

            // Only shift off-center if the text/detail cluster is meaningfully stronger than center
            val minMeaningful = smallH * winW * 1.6f
            if (bestScore >= minMeaningful && bestScore > centerScore * 1.22f) {
                (bestStart + winW / 2f) / scale
            } else {
                null
            }
        }.getOrNull()
    }
    }
}
