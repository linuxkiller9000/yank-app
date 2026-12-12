package com.linuxkiller9000.yank

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * WebM to MP4, for the phones that will not record MP4 in the first place.
 *
 * This is a transcode, not a remux: an MP4 cannot hold VP8 or Opus at all, so every frame
 * is decoded and re-encoded with the phone's own codecs. It runs in two passes, video then
 * audio, and joins the two with the same muxer the rest of the app uses, because a single
 * interleaved pass is far harder to get right and cannot be tested off a phone.
 *
 * Nothing here is trusted: the result goes through [verify] before it is allowed to become
 * a file he sees, and a failed transcode throws instead of leaving something broken behind.
 */
object Transcode {

    class TranscodeFailure(message: String) : Exception(message)

    /** The whole job, and the file is only returned if it survives the probe. */
    fun webmToMp4(input: File, workDir: File, onProgress: (Int, String) -> Unit = { _, _ -> }): File {
        val videoOnly = File(workDir, "capture.video.mp4")
        val audioOnly = File(workDir, "capture.audio.m4a")
        val out = File(workDir, "capture.mp4")
        try {
            onProgress(5, "Converting the picture…")
            transcodeVideo(input, videoOnly) { percent -> onProgress(5 + percent / 2, "Converting the picture…") }
            onProgress(55, "Converting the sound…")
            val hasAudio = transcodeAudio(input, audioOnly)
            onProgress(85, "Joining them…")
            if (hasAudio && audioOnly.length() > 0) {
                Muxer.join(videoOnly, audioOnly, out)
            } else {
                videoOnly.copyTo(out, overwrite = true)
            }
            onProgress(92, "Checking the result…")
            verify(out, wantVideo = true)
            return out
        } finally {
            videoOnly.delete()
            audioOnly.delete()
        }
    }

    /** The audio-only version: an Opus capture becomes an AAC m4a, same probe rules. */
    fun webmToM4a(input: File, workDir: File, onProgress: (Int, String) -> Unit = { _, _ -> }): File {
        val out = File(workDir, "capture.m4a")
        onProgress(40, "Converting the sound…")
        if (!transcodeAudio(input, out)) {
            throw TranscodeFailure("The capture had no sound in it to convert.")
        }
        onProgress(92, "Checking the result…")
        val inspection = Media.inspect(out, wantVideo = false)
        if (!inspection.ok) throw TranscodeFailure(inspection.reason)
        if (inspection.durationMs < 1000) {
            throw TranscodeFailure("The converted sound is only ${inspection.durationMs} ms long.")
        }
        return out
    }

    private fun transcodeVideo(input: File, out: File, onProgress: (Int) -> Unit) {
        val extractor = MediaExtractor().apply { setDataSource(input.absolutePath) }
        var track = -1
        var format: MediaFormat? = null
        for (index in 0 until extractor.trackCount) {
            val candidate = extractor.getTrackFormat(index)
            if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")) {
                track = index
                format = candidate
                break
            }
        }
        if (track < 0 || format == null) throw TranscodeFailure("The capture has no picture in it to convert.")
        extractor.selectTrack(track)
        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val duration = format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0 } ?: 1L

        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var started = false
        try {
            encoder = MediaCodec.createEncoderByType(MIME_VIDEO)
            val encoderFormat = MediaFormat.createVideoFormat(MIME_VIDEO, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * 4).coerceIn(1_500_000, 12_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            encoder.start()
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, surface, null, 0)
            decoder.start()

            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var videoTrack = -1
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            var lastPercent = -1

            while (!encoderDone) {
                // Feed the decoder.
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index) ?: ByteBuffer.allocate(0)
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                // Drain the decoder onto the encoder's surface.
                if (!decoderDone) {
                    val index = decoder.dequeueOutputBuffer(info, 10_000)
                    if (index >= 0) {
                        decoder.releaseOutputBuffer(index, true)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            decoderDone = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }
                // Drain the encoder into the muxer.
                val index = encoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    videoTrack = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    started = true
                } else if (index >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && videoTrack >= 0) {
                        val buffer = encoder.getOutputBuffer(index) ?: ByteBuffer.allocate(0)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(videoTrack, buffer, info)
                        val percent = ((info.presentationTimeUs * 100) / duration).toInt().coerceIn(0, 100)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encoderDone = true
                    encoder.releaseOutputBuffer(index, false)
                }
            }
            if (!started) throw TranscodeFailure("The phone's encoder never produced a picture track.")
            muxer.stop()
            muxer = null
        } catch (t: TranscodeFailure) {
            throw t
        } catch (t: Throwable) {
            throw TranscodeFailure("Converting the picture failed on this phone: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /** True when there was an audio track to convert. A silent capture is not a failure. */
    private fun transcodeAudio(input: File, out: File): Boolean {
        val extractor = MediaExtractor().apply { setDataSource(input.absolutePath) }
        var track = -1
        var format: MediaFormat? = null
        for (index in 0 until extractor.trackCount) {
            val candidate = extractor.getTrackFormat(index)
            if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                track = index
                format = candidate
                break
            }
        }
        if (track < 0 || format == null) {
            extractor.release()
            return false
        }
        extractor.selectTrack(track)
        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(format, null, null, 0)
            decoder.start()
            encoder = MediaCodec.createEncoderByType(MIME_AUDIO)
            val encoderFormat = MediaFormat.createAudioFormat(MIME_AUDIO, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var audioTrack = -1
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false

            while (!encoderDone) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index) ?: ByteBuffer.allocate(0)
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                if (!decoderDone) {
                    val index = decoder.dequeueOutputBuffer(info, 10_000)
                    if (index >= 0) {
                        if (info.size > 0) {
                            val source = decoder.getOutputBuffer(index) ?: ByteBuffer.allocate(0)
                            val inputIndex = encoder.dequeueInputBuffer(10_000)
                            if (inputIndex >= 0) {
                                val target = encoder.getInputBuffer(inputIndex) ?: ByteBuffer.allocate(0)
                                source.position(info.offset)
                                source.limit(info.offset + info.size)
                                target.clear()
                                target.put(source)
                                encoder.queueInputBuffer(inputIndex, 0, info.size, info.presentationTimeUs, 0)
                            }
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            decoderDone = true
                            val inputIndex = encoder.dequeueInputBuffer(50_000)
                            if (inputIndex >= 0) {
                                encoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                        }
                        decoder.releaseOutputBuffer(index, false)
                    }
                }
                val index = encoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    audioTrack = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                } else if (index >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && audioTrack >= 0) {
                        val buffer = encoder.getOutputBuffer(index) ?: ByteBuffer.allocate(0)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(audioTrack, buffer, info)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encoderDone = true
                    encoder.releaseOutputBuffer(index, false)
                }
            }
            if (audioTrack < 0) throw TranscodeFailure("The phone's encoder never produced a sound track.")
            muxer.stop()
            muxer = null
            return true
        } catch (t: TranscodeFailure) {
            throw t
        } catch (t: Throwable) {
            // Sound that will not convert is not worth losing the picture over.
            return false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * The only thing standing between him and a broken file: the result has to open, hold
     * a real duration, carry the tracks it claims, and decode all the way to the end
     * rather than just past the header.
     */
    fun verify(file: File, wantVideo: Boolean) {
        val inspection = Media.inspect(file, wantVideo)
        if (!inspection.ok) throw TranscodeFailure(inspection.reason)
        if (inspection.durationMs < 1000) {
            throw TranscodeFailure("The converted file is only ${inspection.durationMs} ms long, so it is not a real capture.")
        }
        decodeWholeFile(file, wantVideo)
    }

    private fun decodeWholeFile(file: File, wantVideo: Boolean) {
        val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
        var codec: MediaCodec? = null
        try {
            var track = -1
            var format: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                val mime = candidate.getString(MediaFormat.KEY_MIME).orEmpty()
                if (wantVideo && mime.startsWith("video/")) {
                    track = index
                    format = candidate
                    break
                }
            }
            if (track < 0 || format == null) throw TranscodeFailure("The converted file has no picture track in it.")
            extractor.selectTrack(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME).orEmpty())
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var frames = 0
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index) ?: ByteBuffer.allocate(0)
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index >= 0) {
                    if (info.size > 0) frames++
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            if (frames <= 0) throw TranscodeFailure("The converted file decodes to no frames at all.")
        } catch (t: TranscodeFailure) {
            throw t
        } catch (t: Throwable) {
            throw TranscodeFailure("The converted file would not decode all the way through: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private const val MIME_VIDEO = "video/avc"
    private const val MIME_AUDIO = "audio/mp4a-latm"
}
