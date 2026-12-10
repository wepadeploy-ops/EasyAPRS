package com.easyaprs.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log

/** Finds the USB sound card and opens record/playback streams routed to it. */
class AudioIo(context: Context) {
    val audioManager: AudioManager = context.getSystemService(AudioManager::class.java)

    private fun isUsb(d: AudioDeviceInfo) =
        d.type == AudioDeviceInfo.TYPE_USB_DEVICE || d.type == AudioDeviceInfo.TYPE_USB_HEADSET

    fun usbInput(): AudioDeviceInfo? = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull(::isUsb)

    fun usbOutput(): AudioDeviceInfo? = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull(::isUsb)

    /**
     * Opens a mono 16-bit recorder on the USB input, falling back to the default input.
     * UNPROCESSED avoids AGC and noise suppression, which damage AFSK; VOICE_RECOGNITION is the fallback.
     */
    @SuppressLint("MissingPermission")
    fun openRecorder(sampleRate: Int): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val bufferBytes = maxOf(minBuf, sampleRate / 5 * 2) // at least 200 ms
        val unprocessed = audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val sources = if (unprocessed) {
            listOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION)
        } else {
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        }
        for (source in sources) {
            try {
                val rec = AudioRecord(source, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    usbInput()?.let { rec.setPreferredDevice(it) }
                    return rec
                }
                rec.release()
            } catch (e: Exception) {
                Log.w("EasyAPRS", "AudioRecord source $source failed", e)
            }
        }
        return null
    }

    /**
     * Plays [samples] on the USB output and blocks until they have been played (or the timeout passes).
     * Returns false if playback could not start.
     */
    fun playBlocking(samples: ShortArray, sampleRate: Int): Boolean {
        if (samples.isEmpty()) return true
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
                        .build(),
                )
                .setAudioFormat(format)
                // Streaming + low latency keeps us off the "deep buffer" output, which holds 100+ ms of audio.
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(maxOf(minBuf, sampleRate / 10 * 2)) // >= 100 ms
                .build()
        } catch (e: Exception) {
            Log.w("EasyAPRS", "AudioTrack failed", e)
            return false
        }
        try {
            // Route before starting, so the track isn't torn down and rebuilt mid-transmission.
            usbOutput()?.let { track.setPreferredDevice(it) }
            track.play()
            var offset = 0
            while (offset < samples.size) {
                val written = track.write(samples, offset, samples.size - offset)
                if (written < 0) {
                    Log.w("EasyAPRS", "AudioTrack.write failed ($written)")
                    return false
                }
                offset += written
            }
            waitUntilPlayed(track, samples.size, sampleRate)
            track.stop()
            return true
        } catch (e: Exception) {
            Log.w("EasyAPRS", "Playback failed", e)
            return false
        } finally {
            track.release()
        }
    }

    /**
     * Blocks until the last sample has actually come out of the sound card, so PTT is not released early.
     *
     * playbackHeadPosition only says the mixer has *taken* the audio; the output path can still hold
     * 100 ms or more. AudioTimestamp reports what has really been presented at the output, so we use that
     * and fall back to a generous fixed delay on devices that don't provide timestamps.
     */
    private fun waitUntilPlayed(track: AudioTrack, frames: Int, sampleRate: Int) {
        val timestamp = AudioTimestamp()
        val started = System.currentTimeMillis()
        val deadline = started + frames * 1000L / sampleRate + 3000
        var timestampsWork = false
        var headDoneAt = 0L
        var timedOut = true
        while (System.currentTimeMillis() < deadline) {
            if (headDoneAt == 0L && track.playbackHeadPosition >= frames) headDoneAt = System.currentTimeMillis()
            if (track.getTimestamp(timestamp)) {
                timestampsWork = true
                // The timestamp is a little in the past: extrapolate to now.
                val elapsedFrames = (System.nanoTime() - timestamp.nanoTime) * sampleRate / 1_000_000_000L
                if (timestamp.framePosition + elapsedFrames >= frames) {
                    timedOut = false
                    break
                }
            } else if (!timestampsWork && headDoneAt != 0L) {
                Thread.sleep(FALLBACK_OUTPUT_LATENCY_MS)
                timedOut = false
                break
            }
            Thread.sleep(5)
        }
        Thread.sleep(SAFETY_MARGIN_MS)
        val now = System.currentTimeMillis()
        Log.i(
            "EasyAPRS",
            "TX audio ${frames * 1000L / sampleRate} ms; released after ${now - started} ms " +
                "(mixer done at ${if (headDoneAt > 0) headDoneAt - started else -1} ms, timestamps=$timestampsWork, " +
                "timedOut=$timedOut, latency=${track.bufferSizeInFrames * 1000L / sampleRate} ms buffer)",
        )
    }

    private companion object {
        const val FALLBACK_OUTPUT_LATENCY_MS = 250L
        const val SAFETY_MARGIN_MS = 30L
    }
}
