package io.github.usernamealreadytakensht.messagesapp

import android.media.MediaCodecInfo
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * The sound of a call: what the microphone takes becomes packets handed to [say], and the
 * packets given to [hear] come out of the phone.
 *
 * The sound is Opus, and goes on at the same pace whether someone speaks or not, a muted
 * microphone included: seen from outside, a call tells as little as can be of who talks and
 * when. Nothing of it is written anywhere.
 */
internal class CallAudio(private val context: Context, private val say: (List<ByteArray>) -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val queue = SoundQueue()
    private var focus: AudioFocusRequest? = null
    private var threads = emptyList<Thread>()

    @Volatile
    private var running = false

    /** The microphone goes on taking silence: nothing that was said leaves. */
    @Volatile
    var muted = false

    /** Out of the loudspeaker instead of what is held to the ear. */
    var speaker = false
        set(value) {
            field = value
            if (running) route(value)
        }

    /** False when the microphone or the sound of the phone cannot be had: nothing was started then. */
    fun start(): Boolean {
        if (running) return true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        var recorder: AudioRecord? = null
        var encoder: MediaCodec? = null
        var decoder: MediaCodec? = null
        try {
            val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (least <= 0) return false
            // The source made for talking: the phone takes its own sound out of what it hears.
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(least, FRAME_BYTES * 4),
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IOException("No microphone")
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).also {
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1)
                format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                // Where the phone can: every packet the same size, loud or silent.
                val modes = it.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_AUDIO_OPUS).encoderCapabilities
                if (modes?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true) {
                    format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                }
                it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }
            decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).also {
                it.configure(decoderFormat(), null, null, 0)
                it.start()
            }
        } catch (_: IOException) {
            release(recorder, encoder, decoder)
            return false
        } catch (_: RuntimeException) {
            // No such codec, a microphone that is taken, a format the phone will not have.
            release(recorder, encoder, decoder)
            return false
        }
        running = true
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(VOICE)
            .build()
            .also(manager::requestAudioFocus)
        route(speaker)
        val mic = recorder
        val coder = encoder
        val player = decoder
        threads = listOf(
            thread(name = "call-microphone") { capture(mic, coder) },
            thread(name = "call-earpiece") { play(player) },
        )
        return true
    }

    /** Packets that arrived from the other side, in order. */
    fun hear(packets: List<ByteArray>) {
        if (running) queue.put(packets)
    }

    /** Ends it, and gives the sound of the phone back as it was. */
    fun stop() {
        if (!running) return
        running = false
        queue.close()
        threads.forEach { it.join(STOP_MS) }
        threads = emptyList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = false
        }
        manager.mode = AudioManager.MODE_NORMAL
        focus?.let(manager::abandonAudioFocusRequest)
        focus = null
    }

    private fun route(loud: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val loudspeaker = manager.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            // Not loud: whatever the phone picks for a call, a headset if there is one.
            if (loud && loudspeaker != null) manager.setCommunicationDevice(loudspeaker) else manager.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = loud
        }
    }

    private fun capture(recorder: AudioRecord, encoder: MediaCodec) {
        val effects = ArrayList<AudioEffect>()
        try {
            val session = recorder.audioSessionId
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.let(effects::add)
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.let(effects::add)
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session)?.let(effects::add)
            effects.forEach { it.enabled = true }
            val bundler = SoundBundler(clock = SystemClock::elapsedRealtime, out = say)
            val sound = ByteArray(FRAME_BYTES)
            val info = MediaCodec.BufferInfo()
            var frames = 0L
            recorder.startRecording()
            while (running) {
                var filled = 0
                while (filled < sound.size) {
                    val read = recorder.read(sound, filled, sound.size - filled)
                    if (read <= 0 || !running) return
                    filled += read
                }
                if (muted) sound.fill(0)
                val input = encoder.dequeueInputBuffer(CODEC_WAIT_US)
                if (input >= 0) {
                    encoder.getInputBuffer(input)?.run {
                        clear()
                        put(sound)
                    }
                    encoder.queueInputBuffer(input, 0, sound.size, frames * FRAME_US, 0)
                    frames++
                }
                while (true) {
                    val output = encoder.dequeueOutputBuffer(info, 0)
                    if (output == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (output < 0) continue
                    // What describes the stream is not sound: the other side knows it already.
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        encoder.getOutputBuffer(output)?.let { buffer ->
                            val packet = ByteArray(info.size)
                            buffer.position(info.offset)
                            buffer.get(packet)
                            bundler.add(packet)
                        }
                    }
                    encoder.releaseOutputBuffer(output, false)
                }
            }
        } catch (_: RuntimeException) {
            // The microphone or the codec gave up: this side goes silent, the call ends by hand.
        } finally {
            effects.forEach {
                try {
                    it.release()
                } catch (_: RuntimeException) {
                }
            }
            release(recorder, encoder, null)
        }
    }

    private fun play(decoder: MediaCodec) {
        var track: AudioTrack? = null
        try {
            val info = MediaCodec.BufferInfo()
            var packets = 0L
            while (running) {
                val packet = queue.take(TAKE_MS)
                if (packet != null) {
                    val input = decoder.dequeueInputBuffer(CODEC_WAIT_US)
                    // No room: this one is lost, as one that never arrived would be.
                    if (input >= 0) {
                        val buffer = decoder.getInputBuffer(input)
                        if (buffer != null && packet.size <= buffer.capacity()) {
                            buffer.clear()
                            buffer.put(packet)
                            decoder.queueInputBuffer(input, 0, packet.size, packets * FRAME_US, 0)
                        } else {
                            decoder.queueInputBuffer(input, 0, 0, packets * FRAME_US, 0)
                        }
                        packets++
                    }
                }
                while (running) {
                    val output = decoder.dequeueOutputBuffer(info, 0)
                    if (output == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        // The decoder says what it makes: the phone plays that, whatever it is.
                        val format = decoder.outputFormat
                        track?.release()
                        track = track(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        continue
                    }
                    if (output < 0) continue
                    val buffer = decoder.getOutputBuffer(output)
                    if (buffer != null && info.size > 0) {
                        val out = track ?: track(DECODED_RATE, 1).also { track = it }
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        out.write(buffer, info.size, AudioTrack.WRITE_BLOCKING)
                    }
                    decoder.releaseOutputBuffer(output, false)
                }
            }
        } catch (_: RuntimeException) {
            // The codec or the phone's sound gave up: nothing more is heard, the call ends by hand.
        } finally {
            try {
                track?.release()
            } catch (_: RuntimeException) {
            }
            release(null, null, decoder)
        }
    }

    private fun track(rate: Int, channels: Int): AudioTrack {
        val mask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val least = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(VOICE)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            // A fifth of a second: enough not to stutter, not enough to be late.
            .setBufferSizeInBytes(maxOf(least, rate / 5 * 2 * channels.coerceIn(1, 2)))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also { it.play() }
    }

    private fun release(recorder: AudioRecord?, encoder: MediaCodec?, decoder: MediaCodec?) {
        try {
            recorder?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
                it.release()
            }
        } catch (_: RuntimeException) {
        }
        for (codec in listOfNotNull(encoder, decoder)) {
            try {
                codec.stop()
            } catch (_: RuntimeException) {
            }
            try {
                codec.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    companion object {
        /** Samples a second taken from the microphone: enough for a voice to sound like itself. */
        private const val RATE = 16_000
        private const val BIT_RATE = 16_000

        /** Opus always decodes to this. */
        private const val DECODED_RATE = 48_000
        private const val FRAME_MS = 20
        private const val FRAME_US = FRAME_MS * 1_000L

        /** One frame of what the microphone takes: 16 bits a sample, one channel. */
        private const val FRAME_BYTES = RATE / 1000 * FRAME_MS * 2
        private const val CODEC_WAIT_US = 20_000L
        private const val TAKE_MS = 40L
        private const val STOP_MS = 1_000L

        private val VOICE: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        /**
         * What an Opus decoder wants to know before the first packet: the header of the stream,
         * then how much to skip at its start and before a jump, both nothing that matters
         * for a voice heard as it is said.
         */
        private fun decoderFormat(): MediaFormat {
            val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".toByteArray(Charsets.US_ASCII))
                .put(1.toByte()) // version
                .put(1.toByte()) // channels
                .putShort(0) // samples to skip
                .putInt(RATE)
                .putShort(0) // gain
                .put(0.toByte()) // one stream, one or two channels
            head.flip()
            fun nanos(value: Long): ByteBuffer = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).also { it.flip() }
            return MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, DECODED_RATE, 1).apply {
                setByteBuffer("csd-0", head)
                setByteBuffer("csd-1", nanos(0))
                setByteBuffer("csd-2", nanos(80_000_000))
            }
        }
    }
}
