package com.example.live

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "AudioEngine"

/**
 * Full-duplex PCM audio engine:
 * - Capture: 16 kHz, 16-bit mono PCM in ~40 ms chunks (640 samples = 1,280 bytes)
 * - Playback: 24 kHz, 16-bit mono PCM via AudioTrack with instant interrupt/flush support
 */
class AudioEngine(
    private val scope: CoroutineScope,
) {
    companion object {
        const val CAPTURE_SAMPLE_RATE = 16_000
        const val CAPTURE_CHUNK_MS = 40
        const val CAPTURE_CHUNK_BYTES = (CAPTURE_SAMPLE_RATE * 2 * CAPTURE_CHUNK_MS) / 1000 // 1,280 bytes

        const val PLAYBACK_SAMPLE_RATE = 24_000
    }

    private val playbackLock = Any()

    // Echo guard: while Gemini's voice is playing (plus a short tail), the mic sends silence
    // so Gemini can't hear itself through the speaker and cut its own sentence off.
    @Volatile private var playbackEndsAtMs = 0L
    private val echoTailMs = 350L
    private var echoCanceler: android.media.audiofx.AcousticEchoCanceler? = null
    private var noiseSuppressor: android.media.audiofx.NoiseSuppressor? = null
    private val playbackQueue = Channel<ByteArray>(capacity = Channel.UNLIMITED)

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var captureJob: Job? = null
    private var playbackJob: Job? = null

    @SuppressLint("MissingPermission")
    fun startCapture(onAudioChunk: suspend (ByteArray) -> Unit) {
        stopCapture()

        val minBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CAPTURE_CHUNK_BYTES)

        val bufferSize = maxOf(minBuf, CAPTURE_CHUNK_BYTES * 4)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to initialize for 16 kHz mono PCM.")
        }

        audioRecord = record
        if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
            echoCanceler = android.media.audiofx.AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
        }
        if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
            noiseSuppressor = android.media.audiofx.NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
        }
        record.startRecording()

        captureJob = scope.launch(Dispatchers.IO) {
            val chunkBuffer = ByteArray(CAPTURE_CHUNK_BYTES)
            try {
                while (isActive) {
                    var offset = 0
                    while (offset < CAPTURE_CHUNK_BYTES && isActive) {
                        val read = record.read(
                            chunkBuffer,
                            offset,
                            CAPTURE_CHUNK_BYTES - offset,
                            AudioRecord.READ_BLOCKING,
                        )
                        if (read > 0) {
                            offset += read
                        } else if (read < 0) {
                            Log.w(TAG, "AudioRecord read error: $read")
                            break
                        }
                    }
                    if (offset > 0 && isActive) {
                        val payload = if (offset == CAPTURE_CHUNK_BYTES) {
                            chunkBuffer.copyOf()
                        } else {
                            chunkBuffer.copyOf(offset)
                        }
                        val speaking = android.os.SystemClock.uptimeMillis() < playbackEndsAtMs + echoTailMs
                        onAudioChunk(if (speaking) ByteArray(payload.size) else payload)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Audio capture loop failed", e)
            }
        }
    }

    fun startPlayback() {
        stopPlayback()

        val minBuf = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4_800)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(PLAYBACK_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        synchronized(playbackLock) {
            audioTrack = track
            track.play()
        }

        playbackJob = scope.launch(Dispatchers.IO) {
            try {
                for (pcmBytes in playbackQueue) {
                    if (!isActive) break
                    synchronized(playbackLock) {
                        val activeTrack = audioTrack ?: return@synchronized
                        if (activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            activeTrack.play()
                        }
                        activeTrack.write(pcmBytes, 0, pcmBytes.size, AudioTrack.WRITE_BLOCKING)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Audio playback loop failed", e)
            }
        }
    }

    fun enqueuePcm24k(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val durationMs = pcmBytes.size * 1000L / (PLAYBACK_SAMPLE_RATE * 2)
        val now = android.os.SystemClock.uptimeMillis()
        playbackEndsAtMs = maxOf(now, playbackEndsAtMs) + durationMs
        playbackQueue.trySend(pcmBytes)
    }

    /**
     * Immediately clears queued model audio and flushes AudioTrack when Gemini signals "interrupted".
     */
    fun interruptAndFlush() {
        playbackEndsAtMs = 0L
        while (playbackQueue.tryReceive().isSuccess) {
            // Drain queued chunks
        }
        synchronized(playbackLock) {
            val track = audioTrack ?: return
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
                track.flush()
                track.play()
            } catch (e: Exception) {
                Log.w(TAG, "AudioTrack flush encountered warning", e)
            }
        }
    }

    fun stopCapture() {
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        captureJob?.cancel()
        captureJob = null
        audioRecord?.let { record ->
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            } catch (_: Exception) {
            } finally {
                record.release()
            }
        }
        audioRecord = null
    }

    fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        while (playbackQueue.tryReceive().isSuccess) {
            // Drain queue
        }
        synchronized(playbackLock) {
            audioTrack?.let { track ->
                try {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    track.flush()
                    track.stop()
                } catch (_: Exception) {
                } finally {
                    track.release()
                }
            }
            audioTrack = null
        }
    }

    fun release() {
        stopCapture()
        stopPlayback()
        playbackQueue.close()
    }
}
