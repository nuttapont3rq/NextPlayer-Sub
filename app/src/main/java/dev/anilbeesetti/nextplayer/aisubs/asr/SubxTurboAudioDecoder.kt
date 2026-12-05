package dev.anilbeesetti.nextplayer.aisubs.asr

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class SubxTurboChunk(val startMs: Long, val endMs: Long, val pcm16kMono: FloatArray)

class SubxTurboAudioDecoder(private val context: Context) {
    companion object {
        private const val TARGET_RATE = 16_000
        private const val FRAME_SAMPLES = 512
        private const val FRAME_MS = 32L
        private const val SPEECH_RMS_ON = 0.0085f
        private const val SPEECH_RMS_OFF = 0.0055f
        private const val MIN_SILENCE_MS = 260L
        private const val MIN_SPEECH_MS = 220L
        private const val SOFT_MAX_SPEECH_MS = 3_400L
        private const val HARD_MAX_SPEECH_MS = 4_400L
    }

    fun extractSpeechChunks(videoUri: Uri, startPosMs: Long): Flow<SubxTurboChunk> = flow {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var pfd: ParcelFileDescriptor? = null
        try {
            if (videoUri.scheme == "content") {
                pfd = context.contentResolver.openFileDescriptor(
                    videoUri,
                    "r",
                ) ?: return@flow
                extractor.setDataSource(pfd.fileDescriptor)
            } else {
                extractor.setDataSource(videoUri.path ?: videoUri.toString())
            }

            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    audioTrack = i
                    format = f
                    break
                }
            }
            val trackFormat = format ?: return@flow
            if (audioTrack < 0) return@flow

            extractor.selectTrack(audioTrack)
            if (startPosMs > 1_000L) {
                extractor.seekTo(
                    startPosMs * 1_000L,
                    MediaExtractor.SEEK_TO_PREVIOUS_SYNC,
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                trackFormat.setInteger(
                    MediaFormat.KEY_PCM_ENCODING,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
            }

            var srcRate = runCatching {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }.getOrDefault(48_000)
            var channels = runCatching {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }.getOrDefault(2)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return@flow

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(
                trackFormat,
                null,
                null,
                0,
            )
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            val preRoll = FloatArray(FRAME_SAMPLES * 4)
            var preRollFilled = 0
            var speechBuf = FloatArray(TARGET_RATE * 6)
            var speechLen = 0
            var inSpeech = false
            var segStartMs = 0L
            var curStreamMs = startPosMs.coerceAtLeast(0L)
            var silenceAccumMs = 0L

            val frameAccum = FloatArray(FRAME_SAMPLES)
            var frameAccumLen = 0
            var resamplePos = 0.0

            fun pushFrame(frame: FloatArray, frameStartMs: Long) {
                var sumSq = 0.0
                for (v in frame) sumSq += (v * v).toDouble()
                val rms = sqrt(sumSq / frame.size).toFloat()

                if (!inSpeech) {
                    if (rms >= SPEECH_RMS_ON) {
                        inSpeech = true
                        silenceAccumMs = 0L
                        segStartMs =
                            (frameStartMs - (preRollFilled * 1000L / TARGET_RATE)).coerceAtLeast(0L)
                        speechLen = 0
                        if (preRollFilled > 0) {
                            System.arraycopy(
                                preRoll,
                                0,
                                speechBuf,
                                0,
                                preRollFilled,
                            )
                            speechLen = preRollFilled
                        }
                        if (speechLen + FRAME_SAMPLES > speechBuf.size) {
                            speechBuf = speechBuf.copyOf(speechBuf.size * 2)
                        }
                        System.arraycopy(
                            frame,
                            0,
                            speechBuf,
                            speechLen,
                            FRAME_SAMPLES,
                        )
                        speechLen += FRAME_SAMPLES
                    } else {
                        if (preRollFilled + FRAME_SAMPLES <= preRoll.size) {
                            System.arraycopy(
                                frame,
                                0,
                                preRoll,
                                preRollFilled,
                                FRAME_SAMPLES,
                            )
                            preRollFilled += FRAME_SAMPLES
                        } else {
                            val keep = preRoll.size - FRAME_SAMPLES
                            System.arraycopy(
                                preRoll,
                                FRAME_SAMPLES,
                                preRoll,
                                0,
                                keep,
                            )
                            System.arraycopy(
                                frame,
                                0,
                                preRoll,
                                keep,
                                FRAME_SAMPLES,
                            )
                            preRollFilled = preRoll.size
                        }
                    }
                } else {
                    if (speechLen + FRAME_SAMPLES > speechBuf.size) {
                        speechBuf = speechBuf.copyOf(speechBuf.size * 2)
                    }
                    System.arraycopy(
                        frame,
                        0,
                        speechBuf,
                        speechLen,
                        FRAME_SAMPLES,
                    )
                    speechLen += FRAME_SAMPLES
                    if (rms < SPEECH_RMS_OFF) silenceAccumMs += FRAME_MS else silenceAccumMs = 0L
                }
            }

            @Suppress("DEPRECATION")
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(4_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(
                                inBuf,
                                0,
                            )
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    sampleSize,
                                    extractor.sampleTime,
                                    0,
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(
                    info,
                    4_000L,
                )
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        srcRate = runCatching {
                            of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }.getOrDefault(srcRate)
                        channels = runCatching {
                            of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }.getOrDefault(channels)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }

                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val ch = channels.coerceAtLeast(1)
                            val isFloat = pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT
                            val fb = if (isFloat) {
                                outBuf.order(
                                    ByteOrder.LITTLE_ENDIAN,
                                ).asFloatBuffer()
                            } else {
                                null
                            }
                            val sb = if (!isFloat) {
                                outBuf.order(
                                    ByteOrder.LITTLE_ENDIAN,
                                ).asShortBuffer()
                            } else {
                                null
                            }
                            val monoFrames = if (isFloat) {
                                (info.size / 4) / ch
                            } else {
                                (info.size / 2) /
                                    ch
                            }

                            if (monoFrames > 0) {
                                val blockStartMs = (info.presentationTimeUs / 1_000L).coerceAtLeast(
                                    0L,
                                )
                                curStreamMs = blockStartMs
                                val step = srcRate.toDouble() / TARGET_RATE.toDouble()
                                while (resamplePos < monoFrames) {
                                    val baseFrame = resamplePos.toInt()
                                    var monoSum = 0f
                                    for (c in 0 until ch) {
                                        monoSum += if (fb != null) {
                                            fb.get(baseFrame * ch + c)
                                        } else {
                                            sb!!.get(baseFrame * ch + c) / 32768f
                                        }
                                    }
                                    frameAccum[frameAccumLen++] = (monoSum / ch).coerceIn(
                                        -1f,
                                        1f,
                                    )
                                    if (frameAccumLen == FRAME_SAMPLES) {
                                        val fMs =
                                            blockStartMs +
                                                ((resamplePos * 1000.0) / srcRate).toLong()
                                        pushFrame(
                                            frameAccum,
                                            fMs,
                                        )
                                        frameAccumLen = 0

                                        if (inSpeech) {
                                            val durMs = (speechLen * 1000L) / TARGET_RATE
                                            val pauseSplit =
                                                durMs >= SOFT_MAX_SPEECH_MS && silenceAccumMs >= 96L
                                            if (silenceAccumMs >= MIN_SILENCE_MS || pauseSplit ||
                                                durMs >= HARD_MAX_SPEECH_MS
                                            ) {
                                                val trim = if (silenceAccumMs >= MIN_SILENCE_MS) {
                                                    ((silenceAccumMs - 64L) * TARGET_RATE / 1000L).toInt().coerceIn(
                                                        0,
                                                        speechLen / 2,
                                                    )
                                                } else {
                                                    0
                                                }
                                                val finalLen = (speechLen - trim).coerceAtLeast(0)
                                                val finalDurMs = (finalLen * 1000L) / TARGET_RATE
                                                if (finalDurMs >= MIN_SPEECH_MS) {
                                                    emit(
                                                        SubxTurboChunk(
                                                            startMs = segStartMs,
                                                            endMs = segStartMs + finalDurMs,
                                                            pcm16kMono = speechBuf.copyOfRange(
                                                                0,
                                                                finalLen,
                                                            ),
                                                        ),
                                                    )
                                                }
                                                inSpeech = false
                                                speechLen = 0
                                                silenceAccumMs = 0L
                                                preRollFilled = 0
                                            }
                                        }
                                    }
                                    resamplePos += step
                                }
                                resamplePos -= monoFrames.toDouble()
                                if (resamplePos < 0.0) resamplePos = 0.0
                            }
                        }
                        codec.releaseOutputBuffer(
                            outIdx,
                            false,
                        )
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (inSpeech && speechLen >= (MIN_SPEECH_MS * TARGET_RATE / 1000L)) {
                val finalDurMs = (speechLen * 1000L) / TARGET_RATE
                emit(
                    SubxTurboChunk(
                        startMs = segStartMs,
                        endMs = (segStartMs + finalDurMs).coerceAtLeast(curStreamMs),
                        pcm16kMono = speechBuf.copyOfRange(
                            0,
                            speechLen,
                        ),
                    ),
                )
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { pfd?.close() }
        }
    }
}
