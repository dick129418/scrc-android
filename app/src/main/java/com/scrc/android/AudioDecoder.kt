package com.scrc.android

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 解码 scrcpy 音频并播放。开关只调音量，持续解码以免重新打开时积压延迟。
 */
class AudioDecoder {
    companion object {
        private const val TAG = "AudioDecoder"
        private const val TIMEOUT_US = 10_000L
        private const val SAMPLE_RATE = 48_000
        private const val CHANNELS = 2
        private const val OPUS_SEEK_PREROLL_NS = 80_000_000L
    }

    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    private var mime: String? = null
    private var rawPcm = false
    private val started = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private var pendingConfig: ByteArray? = null

    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    fun setCodecId(codecId: Int) {
        rawPcm = false
        mime = when (codecId) {
            ScrcpyConstants.CODEC_OPUS -> MediaFormat.MIMETYPE_AUDIO_OPUS
            ScrcpyConstants.CODEC_AAC -> MediaFormat.MIMETYPE_AUDIO_AAC
            ScrcpyConstants.CODEC_RAW -> {
                rawPcm = true
                null
            }
            else -> throw IllegalArgumentException(
                "Unsupported audio codec id: 0x${codecId.toString(16)}",
            )
        }
        if (rawPcm) {
            ensureThread()
            handler?.post { ensureTrack(SAMPLE_RATE, CHANNELS, AudioFormat.ENCODING_PCM_16BIT) }
        }
    }

    fun setMuted(muted: Boolean) {
        this.muted.set(muted)
        ensureThread()
        handler?.post { applyVolume() }
    }

    fun decode(data: ByteArray, config: Boolean, ptsUs: Long) {
        ensureThread()
        handler?.post {
            if (rawPcm) {
                ensureTrack(SAMPLE_RATE, CHANNELS, AudioFormat.ENCODING_PCM_16BIT)
                writePcm(ByteBuffer.wrap(data), data.size)
                return@post
            }
            if (config) {
                pendingConfig = data
                releaseCodecOnly()
                maybeStart()
                return@post
            }
            val c = codec
            if (c == null || !started.get()) return@post
            feed(c, data, ptsUs)
            drain(c)
        }
    }

    fun release() {
        val t = thread
        val h = handler
        if (h == null || t == null) {
            releaseCodecOnly()
            releaseTrack()
            pendingConfig = null
            mime = null
            rawPcm = false
            return
        }
        h.post {
            pendingConfig = null
            mime = null
            rawPcm = false
            started.set(false)
            releaseCodecOnly()
            releaseTrack()
            t.quit()
        }
        t.join(800)
        thread = null
        handler = null
    }

    private fun ensureThread() {
        if (thread?.isAlive == true && handler != null) return
        val t = HandlerThread("scrcpy-audio").also { it.start() }
        thread = t
        handler = Handler(t.looper)
    }

    private fun maybeStart() {
        val cfg = pendingConfig ?: return
        val type = mime ?: return
        if (started.get()) return
        try {
            val format = when (type) {
                MediaFormat.MIMETYPE_AUDIO_OPUS -> opusFormat(cfg)
                MediaFormat.MIMETYPE_AUDIO_AAC -> aacFormat(cfg)
                else -> return
            }
            val c = MediaCodec.createDecoderByType(type)
            c.configure(format, null, null, 0)
            c.start()
            codec = c
            started.set(true)
            Log.i(TAG, "decoder started mime=$type")
        } catch (e: Exception) {
            Log.e(TAG, "audio decoder start failed", e)
            releaseCodecOnly()
        }
    }

    private fun opusFormat(csd0: ByteArray): MediaFormat {
        val channels = if (csd0.size > 9) csd0[9].toInt() and 0xff else CHANNELS
        val preSkip = if (csd0.size > 11) {
            (csd0[10].toInt() and 0xff) or ((csd0[11].toInt() and 0xff) shl 8)
        } else {
            0
        }
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_OPUS,
            SAMPLE_RATE,
            channels.coerceIn(1, 8),
        )
        format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0.copyOf()))
        val delayNs = preSkip.toLong() * 1_000_000_000L / SAMPLE_RATE
        format.setByteBuffer("csd-1", longCsd(delayNs))
        format.setByteBuffer("csd-2", longCsd(OPUS_SEEK_PREROLL_NS))
        return format
    }

    private fun aacFormat(csd0: ByteArray): MediaFormat {
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            SAMPLE_RATE,
            CHANNELS,
        )
        format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0.copyOf()))
        return format
    }

    private fun longCsd(value: Long): ByteBuffer {
        val buf = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())
        buf.putLong(value)
        buf.flip()
        return buf
    }

    private fun feed(c: MediaCodec, data: ByteArray, ptsUs: Long) {
        while (true) {
            val index = c.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val input = c.getInputBuffer(index) ?: return
                input.clear()
                if (input.remaining() < data.size) {
                    Log.e(TAG, "input buffer too small: ${input.remaining()} < ${data.size}")
                    c.queueInputBuffer(index, 0, 0, ptsUs, 0)
                    return
                }
                input.put(data)
                c.queueInputBuffer(index, 0, data.size, ptsUs, 0)
                return
            }
            drain(c)
        }
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIndex = c.dequeueOutputBuffer(info, 0)
            when {
                outIndex >= 0 -> {
                    val out = c.getOutputBuffer(outIndex)
                    if (out != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    ) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        val fmt = c.outputFormat
                        val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE, SAMPLE_RATE)
                        val ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT, CHANNELS)
                        val enc = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        ensureTrack(rate, ch, enc)
                        writePcm(out, info.size)
                    }
                    c.releaseOutputBuffer(outIndex, false)
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    Log.d(TAG, "output format: ${c.outputFormat}")
                    releaseTrack()
                }
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                else -> return
            }
        }
    }

    private fun ensureTrack(sampleRate: Int, channelCount: Int, encoding: Int) {
        val existing = track
        if (existing != null && existing.sampleRate == sampleRate &&
            existing.channelCount == channelCount
        ) {
            return
        }
        releaseTrack()
        val channelMask = if (channelCount >= 2) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            AudioFormat.CHANNEL_OUT_MONO
        }
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
            .coerceAtLeast(sampleRate / 50 * channelCount * 2)
        val audioFormat = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(encoding)
            .setChannelMask(channelMask)
            .build()
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val created = try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "low-latency AudioTrack failed, fallback: ${e.message}")
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }
        created.play()
        track = created
        applyVolume()
        Log.i(TAG, "AudioTrack started ${sampleRate}Hz ch=$channelCount enc=$encoding")
    }

    private fun writePcm(buffer: ByteBuffer, size: Int) {
        val t = track ?: return
        var remaining = size
        while (remaining > 0) {
            val written = t.write(buffer, remaining, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) break
            remaining -= written
        }
    }

    private fun applyVolume() {
        track?.setVolume(if (muted.get()) 0f else 1f)
    }

    private fun releaseCodecOnly() {
        started.set(false)
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
    }

    private fun releaseTrack() {
        try {
            track?.pause()
        } catch (_: Exception) {
        }
        try {
            track?.release()
        } catch (_: Exception) {
        }
        track = null
    }
}
