package app.aura.bulb.aura

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.IOException

/** Sound from the phone's microphone in short pieces. Nothing is recorded or sent; each piece is dropped after use. */
object Microphone {
    const val RATE = 44_100 // The only rate every Android phone supports.
    private const val CHUNK = 1024

    @SuppressLint("MissingPermission") // The music page asks first, and a refusal ends up in the catch below.
    fun listen(): Flow<ShortArray> = flow {
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, mono, pcm), CHUNK * 4)
        // This source leaves out the loudness correction that would flatten the beat.
        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, mono, pcm, size)
        } catch (e: SecurityException) {
            throw IOException("Aura isn't allowed to use the microphone.", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("This phone's microphone can't be used.", e)
        }
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IOException("The microphone is not available.")
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("Another app is using the microphone.")
            while (true) {
                currentCoroutineContext().ensureActive()
                val piece = ShortArray(CHUNK)
                val read = recorder.read(piece, 0, CHUNK)
                if (read < 0) throw IOException("The microphone stopped working.")
                if (read > 0) emit(if (read == CHUNK) piece else piece.copyOf(read))
            }
        } finally {
            recorder.release()
        }
    }.flowOn(Dispatchers.IO)
}
