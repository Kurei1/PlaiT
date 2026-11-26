package kurei.plait.app.player

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Zero-permission, real-time 7-band audio spectrum analyzer hooked into ExoPlayer's
 * PCM audio output via TeeAudioProcessor.AudioBufferSink.
 */
object AudioWaveMonitor : TeeAudioProcessor.AudioBufferSink {
    private val _bands = MutableStateFlow(FloatArray(7))
    val bands: StateFlow<FloatArray> = _bands.asStateFlow()

    @Volatile private var sampleRate = 44100
    @Volatile private var channelCount = 2
    @Volatile private var encoding = C.ENCODING_PCM_16BIT
    @Volatile private var lastEmitMs = 0L

    // 7 frequency centers from sub-bass to highs (Hz) + pink-noise tilt compensation (dB)
    private val freqs = doubleArrayOf(75.0, 160.0, 340.0, 750.0, 1600.0, 3400.0, 6800.0)
    private val bandGainDb = doubleArrayOf(2.0, 5.0, 9.0, 13.0, 17.0, 21.0, 25.0)
    private val smoothed = FloatArray(7)
    private val runningFloor = FloatArray(7) { 0.15f }
    private val runningPeak = FloatArray(7) { 0.55f }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.sampleRate = sampleRateHz.coerceAtLeast(8000)
        this.channelCount = channelCount.coerceAtLeast(1)
        this.encoding = encoding
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val now = SystemClock.uptimeMillis()
        if (now - lastEmitMs < 28L) return // ~35 fps
        if (encoding != C.ENCODING_PCM_16BIT) return

        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val totalShorts = dup.remaining() / 2
        val ch = channelCount
        val totalFrames = totalShorts / ch
        if (totalFrames < 64) return

        lastEmitMs = now
        // Use a contiguous 256-sample window (step=1) to preserve full 44.1/48kHz high-frequency bandwidth
        val n = totalFrames.coerceAtMost(256)
        val mono = FloatArray(n)
        val basePos = dup.position()
        for (i in 0 until n) {
            var sum = 0f
            for (c in 0 until ch) {
                val byteIdx = basePos + (i * ch + c) * 2
                if (byteIdx + 1 < dup.limit()) {
                    sum += dup.getShort(byteIdx) / 32768f
                }
            }
            // Hann window reduces spectral leakage between adjacent bands
            val win = (0.5 * (1.0 - cos(2.0 * Math.PI * i / (n - 1)))).toFloat()
            mono[i] = (sum / ch) * win
        }

        // Goertzel magnitude for each of the 7 frequency bands with adaptive dynamic contrast
        val sr = sampleRate.toDouble()
        val next = FloatArray(7)
        for (b in 0 until 7) {
            val omega = 2.0 * Math.PI * freqs[b] / sr
            val coeff = 2.0 * cos(omega)
            var q0: Double
            var q1 = 0.0
            var q2 = 0.0
            for (i in 0 until n) {
                q0 = coeff * q1 - q2 + mono[i]
                q2 = q1
                q1 = q0
            }
            val magSq = (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0.0)
            val rms = sqrt(magSq) / (n * 0.25)
            val db = 20.0 * log10(rms.coerceAtLeast(1e-4)) + bandGainDb[b]
            val raw = ((db + 42.0) / 30.0).toFloat().coerceIn(0f, 1f)

            // Adaptive floor/peak per band so every beat punches across the full bar range
            runningFloor[b] = if (raw < runningFloor[b]) raw else runningFloor[b] * 0.992f + raw * 0.008f
            runningPeak[b] = if (raw > runningPeak[b]) raw else (runningPeak[b] * 0.985f + raw * 0.015f).coerceAtLeast(runningFloor[b] + 0.18f)
            val span = (runningPeak[b] - runningFloor[b]).coerceAtLeast(0.16f)
            val stretched = ((raw - runningFloor[b]) / span).coerceIn(0f, 1f)
            // Slight punch curve so beats jump noticeably
            val target = (stretched * stretched * 0.45f + stretched * 0.55f).coerceIn(0f, 1f)

            val prev = smoothed[b]
            val v = if (target > prev) prev + (target - prev) * 0.88f else prev * 0.52f + target * 0.48f
            smoothed[b] = v
            next[b] = v
        }
        _bands.value = next
    }

    fun reset() {
        smoothed.fill(0f)
        runningFloor.fill(0.15f)
        runningPeak.fill(0.55f)
        _bands.value = FloatArray(7)
    }
}
