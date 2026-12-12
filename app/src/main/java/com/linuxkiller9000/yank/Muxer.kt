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

            // One buffer per track. Two extractors sharing one buffer is how a joined
            // file ends up with its tracks cross-contaminated: reading the next audio
            // sample overwrites the video sample that has not been written yet, so the
            // container is valid, the frame counts are right, and every sample holds the
            // other track's bytes. MediaMuxer copies from the buffer, so the damage is
            // silent until a decoder tries to read it.
            val videoPiece = Piece(videoExtractor)
            val audioPiece = Piece(audioExtractor)
            val writeInfo = MediaCodec.BufferInfo()

            videoPiece.next()
            audioPiece.next()

            while (!videoPiece.done || !audioPiece.done) {
                val useVideo = !videoPiece.done && (audioPiece.done || videoPiece.timeUs <= audioPiece.timeUs)
                val piece = if (useVideo) videoPiece else audioPiece
                writeInfo.set(0, piece.size, piece.timeUs, piece.flags)
                container.writeSampleData(if (useVideo) videoOut else audioOut, piece.buffer, writeInfo)
                piece.extractor.advance()
                piece.next()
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

    /**
     * One track's own reader: its own buffer, its own timing, its own cursor.
     *
     * Keeping the buffer here is the point. A buffer shared between two tracks gets
     * overwritten by whichever track read last, and the file still looks whole.
     */
    private class Piece(val extractor: MediaExtractor) {
        val buffer: ByteBuffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
        private val info = MediaCodec.BufferInfo()
        var done = false
            private set
        var timeUs = Long.MAX_VALUE
            private set
        var size = 0
            private set
        var flags = 0
            private set

        fun next() {
            val read = extractor.readSampleData(buffer, 0)
            if (read < 0) {
                done = true
                timeUs = Long.MAX_VALUE
                size = 0
                flags = 0
                return
            }
            done = false
            info.set(0, read, extractor.sampleTime, extractor.sampleFlags)
            timeUs = info.presentationTimeUs
            size = info.size
            flags = info.flags
        }
    }

    private fun readSample(extractor: MediaExtractor, buffer: ByteBuffer, info: MediaCodec.BufferInfo): Boolean {
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) return false
        info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
        return true
    }
}
