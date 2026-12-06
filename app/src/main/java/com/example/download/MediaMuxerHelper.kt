package com.example.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

object MediaMuxerHelper {

    /**
     * Merges downloaded segment files into a single MP4 video or M4A/MP3 audio file.
     * Returns pair of (finalFile, actualExtension).
     */
    fun mergeSegmentsToOutput(
        segmentFiles: List<File>,
        initSegmentFile: File?,
        workDir: File,
        wantAudioOnly: Boolean
    ): Pair<File, String> {
        val combinedRaw = File(workDir, "combined_raw.ts")
        FileOutputStream(combinedRaw).use { out ->
            initSegmentFile?.takeIf { it.exists() }?.inputStream()?.use { it.copyTo(out) }
            for (seg in segmentFiles) {
                if (seg.exists()) {
                    seg.inputStream().use { it.copyTo(out) }
                }
            }
        }

        val targetExt = if (wantAudioOnly) "m4a" else "mp4"
        val muxedFile = File(workDir, "output.$targetExt")

        val muxSuccess = tryRemuxWithMediaMuxer(
            inputFile = combinedRaw,
            outputFile = muxedFile,
            audioOnly = wantAudioOnly
        )

        if (muxSuccess && muxedFile.exists() && muxedFile.length() > 0L) {
            combinedRaw.delete()
            return muxedFile to targetExt
        }

        // Fallback: keep combined raw stream so download completes cleanly if container is already MP3/AAC/TS/MP4
        muxedFile.delete()
        val fallbackExt = if (wantAudioOnly) {
            if (looksLikeMp3File(combinedRaw)) "mp3" else "aac"
        } else {
            "mp4"
        }
        val fallbackFile = File(workDir, "output_fallback.$fallbackExt")
        combinedRaw.renameTo(fallbackFile)
        return fallbackFile to fallbackExt
    }

    private fun looksLikeMp3File(file: File): Boolean {
        return try {
            val head = ByteArray(16)
            val read = file.inputStream().use { it.read(head) }
            if (read < 3) return false
            // ID3 tag
            if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                return true
            }
            // MPEG Audio frame sync (0xFF followed by 0xE0..0xFF, layer != 00 ADTS is 0xF0/0xF8 layer 00, MP3 layer is 01/10/11)
            val b0 = head[0].toInt() and 0xFF
            val b1 = head[1].toInt() and 0xFF
            b0 == 0xFF && (b1 and 0xE0) == 0xE0 && (b1 and 0x06) != 0x00
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Extracts audio track from a downloaded MP4/video file into M4A (or keeps MP3 if already MP3).
     */
    fun extractAudioFromVideoFile(
        inputFile: File,
        workDir: File
    ): Pair<File, String> {
        val outM4a = File(workDir, "extracted_audio.m4a")
        val ok = tryRemuxWithMediaMuxer(inputFile, outM4a, audioOnly = true)
        return if (ok && outM4a.exists() && outM4a.length() > 0L) {
            outM4a to "m4a"
        } else {
            inputFile to "mp4"
        }
    }

    private fun tryRemuxWithMediaMuxer(
        inputFile: File,
        outputFile: File,
        audioOnly: Boolean
    ): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            val trackCount = extractor.trackCount
            if (trackCount <= 0) return false

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackIndexMap = mutableMapOf<Int, Int>()
            var maxInputSize = 256 * 1024

            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val include = if (audioOnly) {
                    mime.startsWith("audio/")
                } else {
                    mime.startsWith("video/") || mime.startsWith("audio/")
                }
                if (include) {
                    val muxTrackIndex = muxer.addTrack(format)
                    trackIndexMap[i] = muxTrackIndex
                    extractor.selectTrack(i)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            }

            if (trackIndexMap.isEmpty()) return false

            muxer.start()
            val buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()
            val lastPtsPerTrack = mutableMapOf<Int, Long>()

            while (true) {
                val sampleTrack = extractor.sampleTrackIndex
                if (sampleTrack < 0) break

                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break

                val muxTrack = trackIndexMap[sampleTrack]
                if (muxTrack != null) {
                    var pts = extractor.sampleTime
                    val prevPts = lastPtsPerTrack[muxTrack] ?: -1L
                    if (pts <= prevPts) {
                        pts = prevPts + 1L
                    }
                    lastPtsPerTrack[muxTrack] = pts

                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = pts
                    @Suppress("DEPRECATION")
                    bufferInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxTrack, buffer, bufferInfo)
                }
                extractor.advance()
            }

            muxer.stop()
            true
        } catch (_: Exception) {
            false
        } finally {
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }
}
