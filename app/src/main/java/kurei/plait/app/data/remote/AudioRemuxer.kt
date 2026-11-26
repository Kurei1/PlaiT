package kurei.plait.app.data.remote

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Normalizes downloaded audio files (both fMP4 and concatenated HLS MP3 segments)
 * so ExoPlayer's seekbar and REPEAT_MODE_ONE looping advance smoothly with zero jumps.
 */
object AudioRemuxer {

    fun isMp4Container(file: File): Boolean {
        if (!file.exists() || file.length() < 12) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(8)
                if (raf.read(header) < 8) return false
                header[4] == 'f'.code.toByte() &&
                    header[5] == 't'.code.toByte() &&
                    header[6] == 'y'.code.toByte() &&
                    header[7] == 'p'.code.toByte()
            }
        }.getOrDefault(false)
    }

    fun isFragmentedMp4(file: File): Boolean {
        if (!isMp4Container(file)) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                var pos = 0L
                val buf = ByteArray(8)
                var boxesChecked = 0
                while (pos + 8 <= len && boxesChecked < 32) {
                    raf.seek(pos)
                    if (raf.read(buf) < 8) break
                    val size = ((buf[0].toLong() and 0xFF) shl 24) or
                        ((buf[1].toLong() and 0xFF) shl 16) or
                        ((buf[2].toLong() and 0xFF) shl 8) or
                        (buf[3].toLong() and 0xFF)
                    val type = String(buf, 4, 4, Charsets.US_ASCII)
                    if (type == "moof") return@use true
                    if (size < 8) break
                    pos += size
                    boxesChecked++
                }
                false
            }
        }.getOrDefault(false)
    }

    /** Detects MP4 files that have collapsed (<500us) or non-monotonic sample timestamp deltas. */
    private fun hasIrregularTimestamps(file: File): Boolean {
        if (!isMp4Container(file)) return false
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var audioIdx = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) { audioIdx = i; break }
            }
            if (audioIdx < 0) return false
            extractor.selectTrack(audioIdx)
            var prevPts = -1L
            var checked = 0
            while (checked < 900) {
                val pts = extractor.sampleTime
                if (pts < 0) break
                if (prevPts >= 0) {
                    val delta = pts - prevPts
                    if (delta < 500L || delta > 250_000L) return true
                }
                prevPts = pts
                if (!extractor.advance()) break
                checked++
            }
            false
        } catch (_: Exception) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Ensures an offline audio file (MP4/M4A or MP3) has clean, linear timestamps and no
     * mid-stream HLS segment headers that cause seekbar jumps.
     */
    fun ensureSeekableIfFragmented(file: File): Boolean {
        if (!file.exists() || file.length() < 256L) return false
        return if (isMp4Container(file)) {
            if (!isFragmentedMp4(file) && !hasIrregularTimestamps(file)) return false
            val tmp = File(file.parentFile, "${file.name}.remux.tmp")
            try {
                remuxToStandardMp4(file, tmp)
                if (tmp.exists() && tmp.length() > 1024L) {
                    if (!file.delete() || !tmp.renameTo(file)) {
                        tmp.copyTo(file, overwrite = true)
                        tmp.delete()
                    }
                    true
                } else {
                    tmp.delete()
                    false
                }
            } catch (_: Exception) {
                tmp.delete()
                false
            }
        } else {
            sanitizeMp3FileIfNeeded(file)
        }
    }

    private fun remuxToStandardMp4(src: File, dst: File) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(src.absolutePath)
            var audioIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioIdx = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioIdx < 0 || audioFormat == null) {
                throw IllegalStateException("No audio track found for remux")
            }
            extractor.selectTrack(audioIdx)

            val sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            } else 44100
            val defaultFrameDurUs = (1_024_000_000L / sampleRate).coerceIn(10_000L, 50_000L)

            muxer = MediaMuxer(dst.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val maxInput = if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
            } else {
                256 * 1024
            }
            val buffer = ByteBuffer.allocate(maxInput)
            val info = MediaCodec.BufferInfo()
            var frameDurUs = defaultFrameDurUs
            var lastRawPts = -1L
            var outPtsUs = 0L
            var first = true

            while (true) {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val rawPts = extractor.sampleTime
                if (first) {
                    outPtsUs = 0L
                    first = false
                } else {
                    val delta = rawPts - lastRawPts
                    if (delta in 2_000L..120_000L) {
                        frameDurUs = delta
                        outPtsUs += delta
                    } else {
                        outPtsUs += frameDurUs
                    }
                }
                lastRawPts = rawPts

                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = outPtsUs
                @Suppress("DEPRECATION")
                info.flags = extractor.sampleFlags

                muxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Strips leading ID3v2 tags and single-segment Xing/Info/VBRI VBR seek frames from an MP3
     * HLS segment so concatenated MP3 files don't confuse ExoPlayer's Mp3Extractor mid-stream.
     */
    fun stripMp3SegmentHeaders(bytes: ByteArray): ByteArray {
        if (bytes.size < 16) return bytes
        // Do not touch MP4/fMP4 segments
        if (bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) return bytes
        if (bytes[4] == 'm'.code.toByte() && bytes[5] == 'o'.code.toByte() &&
            bytes[6] == 'o'.code.toByte() && bytes[7] == 'f'.code.toByte()
        ) return bytes

        var offset = 0
        // Skip leading ID3v2 tag(s)
        while (offset + 10 <= bytes.size &&
            bytes[offset] == 'I'.code.toByte() &&
            bytes[offset + 1] == 'D'.code.toByte() &&
            bytes[offset + 2] == '3'.code.toByte()
        ) {
            val flags = bytes[offset + 5].toInt() and 0xFF
            val size = ((bytes[offset + 6].toInt() and 0x7F) shl 21) or
                ((bytes[offset + 7].toInt() and 0x7F) shl 14) or
                ((bytes[offset + 8].toInt() and 0x7F) shl 7) or
                (bytes[offset + 9].toInt() and 0x7F)
            val footer = if ((flags and 0x10) != 0) 10 else 0
            val next = offset + 10 + size + footer
            if (next > bytes.size || next <= offset) break
            offset = next
        }

        // Check if the first MPEG frame is a Xing / Info / VBRI header frame
        if (offset + 4 < bytes.size &&
            (bytes[offset].toInt() and 0xFF) == 0xFF &&
            (bytes[offset + 1].toInt() and 0xE0) == 0xE0
        ) {
            val frameLen = mpegFrameLength(bytes, offset)
            if (frameLen > 0 && offset + frameLen <= bytes.size) {
                if (containsMarker(bytes, offset, frameLen, "Xing") ||
                    containsMarker(bytes, offset, frameLen, "Info") ||
                    containsMarker(bytes, offset, frameLen, "VBRI")
                ) {
                    offset += frameLen
                }
            }
        }

        return if (offset > 0 && offset < bytes.size) bytes.copyOfRange(offset, bytes.size) else bytes
    }

    private fun sanitizeMp3FileIfNeeded(file: File): Boolean {
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size < 64) return false
            // Quick check: only rewrite if file contains Xing/Info/VBRI or mid-file ID3 tags
            val hasXing = containsMarker(bytes, 0, bytes.size.coerceAtMost(8192), "Xing") ||
                containsMarker(bytes, 0, bytes.size.coerceAtMost(8192), "Info") ||
                containsMarker(bytes, 0, bytes.size.coerceAtMost(8192), "VBRI")
            var hasMidId3 = false
            var idx = 10
            while (idx + 10 < bytes.size) {
                if (bytes[idx] == 'I'.code.toByte() &&
                    bytes[idx + 1] == 'D'.code.toByte() &&
                    bytes[idx + 2] == '3'.code.toByte() &&
                    (bytes[idx + 3].toInt() and 0xFF) in 2..4 &&
                    (bytes[idx + 6].toInt() and 0x80) == 0 &&
                    (bytes[idx + 7].toInt() and 0x80) == 0 &&
                    (bytes[idx + 8].toInt() and 0x80) == 0 &&
                    (bytes[idx + 9].toInt() and 0x80) == 0
                ) {
                    hasMidId3 = true
                    break
                }
                idx++
            }
            if (!hasXing && !hasMidId3) return false

            val out = ByteArrayOutputStream(bytes.size)
            var pos = 0
            while (pos < bytes.size) {
                // Strip any ID3v2 tag at current position
                if (pos + 10 <= bytes.size &&
                    bytes[pos] == 'I'.code.toByte() &&
                    bytes[pos + 1] == 'D'.code.toByte() &&
                    bytes[pos + 2] == '3'.code.toByte() &&
                    (bytes[pos + 3].toInt() and 0xFF) in 2..4 &&
                    (bytes[pos + 6].toInt() and 0x80) == 0 &&
                    (bytes[pos + 7].toInt() and 0x80) == 0 &&
                    (bytes[pos + 8].toInt() and 0x80) == 0 &&
                    (bytes[pos + 9].toInt() and 0x80) == 0
                ) {
                    val flags = bytes[pos + 5].toInt() and 0xFF
                    val size = ((bytes[pos + 6].toInt() and 0x7F) shl 21) or
                        ((bytes[pos + 7].toInt() and 0x7F) shl 14) or
                        ((bytes[pos + 8].toInt() and 0x7F) shl 7) or
                        (bytes[pos + 9].toInt() and 0x7F)
                    val footer = if ((flags and 0x10) != 0) 10 else 0
                    val next = pos + 10 + size + footer
                    if (next <= bytes.size && next > pos) {
                        pos = next
                        continue
                    }
                }
                // Check for MPEG frame
                if (pos + 4 < bytes.size &&
                    (bytes[pos].toInt() and 0xFF) == 0xFF &&
                    (bytes[pos + 1].toInt() and 0xE0) == 0xE0
                ) {
                    val flen = mpegFrameLength(bytes, pos)
                    if (flen > 0 && pos + flen <= bytes.size) {
                        val isHeaderFrame = containsMarker(bytes, pos, flen, "Xing") ||
                            containsMarker(bytes, pos, flen, "Info") ||
                            containsMarker(bytes, pos, flen, "VBRI")
                        if (!isHeaderFrame) {
                            out.write(bytes, pos, flen)
                        }
                        pos += flen
                        continue
                    }
                }
                out.write(bytes[pos].toInt())
                pos++
            }
            val cleaned = out.toByteArray()
            if (cleaned.size > 1024 && cleaned.size != bytes.size) {
                file.writeBytes(cleaned)
                true
            } else false
        }.getOrDefault(false)
    }

    private fun containsMarker(buf: ByteArray, start: Int, len: Int, marker: String): Boolean {
        val m = marker.toByteArray(Charsets.US_ASCII)
        val end = (start + len - m.size).coerceAtMost(buf.size - m.size)
        for (i in start..end) {
            var match = true
            for (j in m.indices) {
                if (buf[i + j] != m[j]) { match = false; break }
            }
            if (match) return true
        }
        return false
    }

    private val BITRATES_V1_L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BITRATES_V2_L3 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val SAMPLERATES_V1 = intArrayOf(44100, 48000, 32000, 0)
    private val SAMPLERATES_V2 = intArrayOf(22050, 24000, 16000, 0)
    private val SAMPLERATES_V25 = intArrayOf(11025, 12000, 8000, 0)

    private fun mpegFrameLength(buf: ByteArray, offset: Int): Int {
        if (offset + 4 > buf.size) return -1
        val b1 = buf[offset + 1].toInt() and 0xFF
        val b2 = buf[offset + 2].toInt() and 0xFF
        val versionBits = (b1 shr 3) and 0x03
        val layerBits = (b1 shr 1) and 0x03
        if (versionBits == 1 || layerBits != 1) return -1 // Only Layer III (MP3)
        val brIdx = (b2 shr 4) and 0x0F
        val srIdx = (b2 shr 2) and 0x03
        val padding = (b2 shr 1) and 0x01
        if (brIdx == 0 || brIdx == 15 || srIdx == 3) return -1
        val isV1 = versionBits == 3
        val bitrate = (if (isV1) BITRATES_V1_L3[brIdx] else BITRATES_V2_L3[brIdx]) * 1000
        val sampleRate = when (versionBits) {
            3 -> SAMPLERATES_V1[srIdx]
            2 -> SAMPLERATES_V2[srIdx]
            0 -> SAMPLERATES_V25[srIdx]
            else -> 0
        }
        if (bitrate <= 0 || sampleRate <= 0) return -1
        val coeff = if (isV1) 144 else 72
        return (coeff * bitrate) / sampleRate + padding
    }
}
