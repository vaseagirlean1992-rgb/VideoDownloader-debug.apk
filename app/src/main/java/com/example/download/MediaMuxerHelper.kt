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
        wantAudioOnly: Boolean,
        audioSegmentFiles: List<File> = emptyList(),
        audioInitSegmentFile: File? = null,
        directAudioFile: File? = null
    ): Pair<File, String> {
        val rawExt = if (initSegmentFile != null) "mp4" else "ts"
        val combinedRaw = File(workDir, "combined_raw.$rawExt")
        FileOutputStream(combinedRaw).use { out ->
            initSegmentFile?.takeIf { it.exists() }?.inputStream()?.use { it.copyTo(out) }
            for (seg in segmentFiles) {
                if (seg.exists()) {
                    seg.inputStream().use { it.copyTo(out) }
                }
            }
        }

        var combinedAudioRaw: File? = null
        val audioInputFile: File? = if (!wantAudioOnly) {
            when {
                audioSegmentFiles.isNotEmpty() -> {
                    val audExt = if (audioInitSegmentFile != null) "m4a" else "ts"
                    File(workDir, "combined_audio.$audExt").also { audOut ->
                        FileOutputStream(audOut).use { out ->
                            audioInitSegmentFile?.takeIf { it.exists() }?.inputStream()?.use { it.copyTo(out) }
                            for (seg in audioSegmentFiles) {
                                if (seg.exists()) {
                                    seg.inputStream().use { it.copyTo(out) }
                                }
                            }
                        }
                        combinedAudioRaw = audOut
                    }.takeIf { it.exists() && it.length() > 0L }
                }
                directAudioFile != null && directAudioFile.exists() && directAudioFile.length() > 0L -> directAudioFile
                else -> null
            }
        } else null

        val targetExt = if (wantAudioOnly) "m4a" else "mp4"
        val muxedFile = File(workDir, "output.$targetExt")

        var muxSuccess = tryRemuxWithMediaMuxer(
            inputFile = combinedRaw,
            outputFile = muxedFile,
            audioOnly = wantAudioOnly,
            audioInputFile = audioInputFile
        )

        if ((!muxSuccess || !muxedFile.exists() || muxedFile.length() == 0L) && audioInputFile != null) {
            muxedFile.delete()
            muxSuccess = tryRemuxWithMediaMuxer(
                inputFile = combinedRaw,
                outputFile = muxedFile,
                audioOnly = wantAudioOnly,
                audioInputFile = null
            )
        }

        if (muxSuccess && muxedFile.exists() && muxedFile.length() > 0L) {
            combinedRaw.delete()
            combinedAudioRaw?.delete()
            return muxedFile to targetExt
        }

        // Fallback: keep combined raw stream so download completes cleanly if container is already MP3/AAC/TS/MP4
        muxedFile.delete()
        combinedAudioRaw?.delete()
        val fallbackExt = if (wantAudioOnly) {
            if (looksLikeMp3File(combinedRaw)) "mp3" else "aac"
        } else {
            "mp4"
        }
        val fallbackFile = File(workDir, "output_fallback.$fallbackExt")
        combinedRaw.renameTo(fallbackFile)
        return fallbackFile to fallbackExt
    }

    fun mergeDirectVideoAndAudio(
        videoFile: File,
        audioFile: File,
        workDir: File
    ): Pair<File, String> {
        val muxedFile = File(workDir, "output_muxed.mp4")
        val ok = tryRemuxWithMediaMuxer(
            inputFile = videoFile,
            outputFile = muxedFile,
            audioOnly = false,
            audioInputFile = audioFile
        )
        return if (ok && muxedFile.exists() && muxedFile.length() > 0L) {
            muxedFile to "mp4"
        } else {
            muxedFile.delete()
            videoFile to videoFile.extension.ifBlank { "mp4" }
        }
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
        audioOnly: Boolean,
        audioInputFile: File? = null
    ): Boolean {
        val videoExtractor = MediaExtractor()
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        return try {
            videoExtractor.setDataSource(inputFile.absolutePath)
            val trackCount = videoExtractor.trackCount
            if (trackCount <= 0) return false

            if (!audioOnly && audioInputFile != null && audioInputFile.exists() && audioInputFile.length() > 0L) {
                val candExtractor = MediaExtractor()
                try {
                    candExtractor.setDataSource(audioInputFile.absolutePath)
                    if (candExtractor.trackCount > 0) {
                        audioExtractor = candExtractor
                    } else {
                        candExtractor.release()
                    }
                } catch (_: Exception) {
                    try {
                        candExtractor.release()
                    } catch (_: Exception) {
                    }
                }
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val videoTrackMap = mutableMapOf<Int, Int>()
            val audioTrackMap = mutableMapOf<Int, Int>()
            var maxInputSize = 4 * 1024 * 1024

            audioExtractor?.let { aExt ->
                for (i in 0 until aExt.trackCount) {
                    val format = aExt.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        val muxTrackIndex = try {
                            muxer.addTrack(format)
                        } catch (_: Exception) {
                            -1
                        }
                        if (muxTrackIndex >= 0) {
                            audioTrackMap[i] = muxTrackIndex
                            aExt.selectTrack(i)
                            if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                            }
                        }
                    }
                }
            }

            val useSeparateAudio = audioTrackMap.isNotEmpty()
            for (i in 0 until trackCount) {
                val format = videoExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val include = when {
                    audioOnly -> mime.startsWith("audio/")
                    useSeparateAudio -> mime.startsWith("video/")
                    else -> mime.startsWith("video/") || mime.startsWith("audio/")
                }
                if (include) {
                    val muxTrackIndex = try {
                        muxer.addTrack(format)
                    } catch (_: Exception) {
                        -1
                    }
                    if (muxTrackIndex >= 0) {
                        videoTrackMap[i] = muxTrackIndex
                        videoExtractor.selectTrack(i)
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        }
                    }
                }
            }

            if (videoTrackMap.isEmpty() && audioTrackMap.isEmpty()) return false

            muxer.start()
            val buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()
            val lastPtsPerTrack = mutableMapOf<Int, Long>()

            var videoMore = videoTrackMap.isNotEmpty() && videoExtractor.sampleTrackIndex >= 0
            var audioMore = audioExtractor != null && audioTrackMap.isNotEmpty() && audioExtractor.sampleTrackIndex >= 0

            while (videoMore || audioMore) {
                val pickVideo = when {
                    videoMore && audioMore -> videoExtractor.sampleTime <= audioExtractor!!.sampleTime
                    videoMore -> true
                    else -> false
                }
                val activeExtractor = if (pickVideo) videoExtractor else audioExtractor!!
                val activeMap = if (pickVideo) videoTrackMap else audioTrackMap

                val sampleTrack = activeExtractor.sampleTrackIndex
                if (sampleTrack < 0) {
                    if (pickVideo) videoMore = false else audioMore = false
                    continue
                }

                buffer.clear()
                val sampleSize = activeExtractor.readSampleData(buffer, 0)
                if (sampleSize < 0) {
                    if (pickVideo) videoMore = false else audioMore = false
                    continue
                }

                val muxTrack = activeMap[sampleTrack]
                if (muxTrack != null && sampleSize > 0) {
                    var pts = maxOf(0L, activeExtractor.sampleTime)
                    val prevPts = lastPtsPerTrack[muxTrack] ?: -1L
                    if (pts <= prevPts) {
                        pts = prevPts + 1L
                    }
                    lastPtsPerTrack[muxTrack] = pts

                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = pts
                    @Suppress("DEPRECATION")
                    val rawFlags = activeExtractor.sampleFlags
                    bufferInfo.flags = if (pickVideo) {
                        rawFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    try {
                        muxer.writeSampleData(muxTrack, buffer, bufferInfo)
                    } catch (_: Exception) {
                    }
                }

                val advanced = activeExtractor.advance()
                if (pickVideo) {
                    videoMore = advanced && videoExtractor.sampleTrackIndex >= 0
                } else {
                    audioMore = advanced && audioExtractor!!.sampleTrackIndex >= 0
                }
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
                videoExtractor.release()
            } catch (_: Exception) {
            }
            try {
                audioExtractor?.release()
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

    fun hasPlayableMediaTrack(file: File): Boolean {
        if (!file.exists() || file.length() < 512L) return false
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    return true
                }
            }
        } catch (_: Throwable) {
        } finally {
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }
        return readDurationMs(file) > 0L
    }
}
