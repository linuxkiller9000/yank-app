package com.linuxkiller9000.yank

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Joins the video-only and audio-only files a site hands out into one MP4, using
 * the phone's own MediaMuxer. Both pieces are already encoded H.264 and AAC, so
 * the samples are copied across untouched: no encoder, no ffmpeg, no quality lost.
 */
object Muxer {

    class MuxFailure(message: String) : Exception(message)

    fun join(video: File, audio: File, out: File): File {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(video.absolutePath)
            audioExtractor.setDataSource(audio.absolutePath)

            var videoTrack = -1
            var rotation = 0
            for (index in 0 until videoExtractor.trackCount) {
                val format = videoExtractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrack = index
                    if (format.containsKey("rotation-degrees")) {
                        rotation = runCatching { format.getInteger("rotation-degrees") }.getOrDefault(0)
                    }
                    break
                }
            }
            var audioTrack = -1
            for (index in 0 until audioExtractor.trackCount) {
                val format = audioExtractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrack = index
                    break
                }
            }
            if (videoTrack < 0) throw MuxFailure("The video file had no video track in it.")
            if (audioTrack < 0) throw MuxFailure("The audio file had no audio track in it.")

            videoExtractor.selectTrack(videoTrack)
            audioExtractor.selectTrack(audioTrack)

            val container = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = container
            val videoOut = container.addTrack(videoExtractor.getTrackFormat(videoTrack))
            val audioOut = container.addTrack(audioExtractor.getTrackFormat(audioTrack))
            if (rotation != 0) container.setOrientationHint(rotation)
            container.start()

            val buffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()

            var videoDone = !readSample(videoExtractor, buffer, info)
            var audioDone = !readSample(audioExtractor, buffer, info)
            var videoTime = if (videoDone) Long.MAX_VALUE else info.presentationTimeUs
            var videoSize = if (videoDone) 0 else info.size
            var videoFlags = if (videoDone) 0 else info.flags
            var audioTime = if (audioDone) Long.MAX_VALUE else info.presentationTimeUs
            var audioSize = if (audioDone) 0 else info.size
            var audioFlags = if (audioDone) 0 else info.flags

            while (!videoDone || !audioDone) {
                val useVideo = !videoDone && (audioDone || videoTime <= audioTime)
                if (useVideo) {
                    info.set(0, videoSize, videoTime, videoFlags)
                    container.writeSampleData(videoOut, buffer, info)
                    videoExtractor.advance()
                    videoDone = !readSample(videoExtractor, buffer, info)
                    videoTime = if (videoDone) Long.MAX_VALUE else info.presentationTimeUs
                    videoSize = if (videoDone) 0 else info.size
                    videoFlags = if (videoDone) 0 else info.flags
                } else {
                    info.set(0, audioSize, audioTime, audioFlags)
                    container.writeSampleData(audioOut, buffer, info)
                    audioExtractor.advance()
                    audioDone = !readSample(audioExtractor, buffer, info)
                    audioTime = if (audioDone) Long.MAX_VALUE else info.presentationTimeUs
                    audioSize = if (audioDone) 0 else info.size
                    audioFlags = if (audioDone) 0 else info.flags
                }
            }

            container.stop()
            container.release()
            muxer = null
            if (out.length() <= 0) throw MuxFailure("Joining the pieces produced an empty file.")
            return out
        } catch (t: MuxFailure) {
            throw t
        } catch (t: Throwable) {
            throw MuxFailure("Joining video and audio failed on this phone: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    /**
     * Rewrites one file into a plain MP4/M4A. Used on the fragmented MP4 that an
     * HLS playlist produces, so what reaches the library is a normal seekable file
     * rather than a pile of fragments.
     */
    fun remux(src: File, out: File): File {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(src.absolutePath)
            val container = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = container
            val tracks = mutableListOf<Pair<Int, Int>>()
            var rotation = 0
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("audio/") && !mime.startsWith("video/")) continue
                if (mime.startsWith("video/") && format.containsKey("rotation-degrees")) {
                    rotation = runCatching { format.getInteger("rotation-degrees") }.getOrDefault(0)
                }
                tracks.add(index to container.addTrack(format))
            }
            if (tracks.isEmpty()) throw MuxFailure("The downloaded file had no audio or video track in it.")
            if (rotation != 0) container.setOrientationHint(rotation)
            container.start()

            val buffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            for ((sourceTrack, targetTrack) in tracks) {
                extractor.selectTrack(sourceTrack)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
                    container.writeSampleData(targetTrack, buffer, info)
                    extractor.advance()
                }
                extractor.unselectTrack(sourceTrack)
            }
            container.stop()
            container.release()
            muxer = null
            if (out.length() <= 0) throw MuxFailure("Rewriting the downloaded audio produced an empty file.")
            return out
        } catch (t: MuxFailure) {
            throw t
        } catch (t: Throwable) {
            throw MuxFailure("This phone could not finish the audio file: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun readSample(extractor: MediaExtractor, buffer: ByteBuffer, info: MediaCodec.BufferInfo): Boolean {
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) return false
        info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
        return true
    }
}
