package com.example.download

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object MediaMuxerHelper {

    private data class RemuxResult(
        val success: Boolean,
        val videoSamples: Int,
        val audioSamples: Int
    )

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
        var audioInputFile: File? = if (!wantAudioOnly) {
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

        var result = tryRemuxWithMediaMuxer(
            inputFile = combinedRaw,
            outputFile = muxedFile,
            audioOnly = wantAudioOnly,
            audioInputFile = audioInputFile
        )

        // If separate audio failed or produced 0 audio samples, recover audio cleanly:
        // 1) per-segment fMP4 rebuild (handles .m4s segments with non-moof base_data_offset)
        // 2) transcode non-AAC audio (ec-3/ac-3/opus/mp3) to AAC .m4a
        val recoveredFiles = mutableListOf<File>()
        if (!wantAudioOnly && audioInputFile != null && (!result.success || result.audioSamples == 0)) {
            if (audioSegmentFiles.isNotEmpty() && audioInitSegmentFile != null) {
                val perSegAudio = File(workDir, "recovered_seg_audio.m4a")
                if (rebuildSegmentedAudioToM4a(audioInitSegmentFile, audioSegmentFiles, perSegAudio, workDir)) {
                    recoveredFiles.add(perSegAudio)
                    audioInputFile = perSegAudio
                    muxedFile.delete()
                    result = tryRemuxWithMediaMuxer(
                        inputFile = combinedRaw,
                        outputFile = muxedFile,
                        audioOnly = false,
                        audioInputFile = audioInputFile
                    )
                }
            }
            if ((!result.success || result.audioSamples == 0) && audioInputFile != null) {
                val transcodedAudio = File(workDir, "transcoded_audio.m4a")
                if (transcodeAudioFileToAacM4a(audioInputFile, transcodedAudio)) {
                    recoveredFiles.add(transcodedAudio)
                    audioInputFile = transcodedAudio
                    muxedFile.delete()
                    result = tryRemuxWithMediaMuxer(
                        inputFile = combinedRaw,
                        outputFile = muxedFile,
                        audioOnly = false,
                        audioInputFile = audioInputFile
                    )
                }
            }
        }

        // Last-resort video-only fallback if muxing with separate audio still failed
        if ((!result.success || !muxedFile.exists() || muxedFile.length() == 0L) && audioInputFile != null) {
            muxedFile.delete()
            result = tryRemuxWithMediaMuxer(
                inputFile = combinedRaw,
                outputFile = muxedFile,
                audioOnly = wantAudioOnly,
                audioInputFile = null
            )
        }

        recoveredFiles.forEach { it.delete() }

        if (result.success && muxedFile.exists() && muxedFile.length() > 0L) {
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
        var result = tryRemuxWithMediaMuxer(
            inputFile = videoFile,
            outputFile = muxedFile,
            audioOnly = false,
            audioInputFile = audioFile
        )
        if (!result.success || result.audioSamples == 0) {
            val transcodedAudio = File(workDir, "transcoded_direct_audio.m4a")
            if (transcodeAudioFileToAacM4a(audioFile, transcodedAudio)) {
                muxedFile.delete()
                result = tryRemuxWithMediaMuxer(
                    inputFile = videoFile,
                    outputFile = muxedFile,
                    audioOnly = false,
                    audioInputFile = transcodedAudio
                )
                transcodedAudio.delete()
            }
        }
        return if (result.success && muxedFile.exists() && muxedFile.length() > 0L) {
            muxedFile to "mp4"
        } else {
            muxedFile.delete()
            videoFile to videoFile.extension.ifBlank { "mp4" }
        }
    }

    private fun rebuildSegmentedAudioToM4a(
        initFile: File,
        segmentFiles: List<File>,
        outputM4a: File,
        workDir: File
    ): Boolean {
        if (!initFile.exists() || segmentFiles.isEmpty()) return false
        var muxer: MediaMuxer? = null
        val tempSeg = File(workDir, "tmp_seg_aud.mp4")
        return try {
            val initBytes = initFile.readBytes()
            var muxTrack = -1
            var maxInputSize = 512 * 1024
            var buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()
            var lastPts = -1L
            var totalSamples = 0

            for (seg in segmentFiles) {
                if (!seg.exists() || seg.length() == 0L) continue
                FileOutputStream(tempSeg).use { out ->
                    out.write(initBytes)
                    seg.inputStream().use { it.copyTo(out) }
                }
                val ext = MediaExtractor()
                try {
                    ext.setDataSource(tempSeg.absolutePath)
                    var selectedIdx = -1
                    for (i in 0 until ext.trackCount) {
                        val fmt = ext.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            if (muxer == null) {
                                muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                                muxTrack = addTrackWithSanitizedFallback(muxer!!, fmt)
                                if (muxTrack < 0) return false
                                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                    maxInputSize = maxOf(maxInputSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                                    if (buffer.capacity() < maxInputSize) {
                                        buffer = ByteBuffer.allocate(maxInputSize)
                                    }
                                }
                                muxer!!.start()
                            }
                            selectedIdx = i
                            ext.selectTrack(i)
                            break
                        }
                    }
                    if (selectedIdx < 0) continue

                    while (ext.sampleTrackIndex >= 0) {
                        buffer.clear()
                        val sz = readSampleSafe(ext, buffer) { newBuf -> buffer = newBuf }
                        if (sz < 0) break
                        if (sz > 0 && muxTrack >= 0) {
                            var pts = maxOf(0L, ext.sampleTime)
                            if (pts <= lastPts) pts = lastPts + 1L
                            lastPts = pts
                            bufferInfo.offset = 0
                            bufferInfo.size = sz
                            bufferInfo.presentationTimeUs = pts
                            bufferInfo.flags = 0
                            muxer!!.writeSampleData(muxTrack, buffer, bufferInfo)
                            totalSamples++
                        }
                        if (!ext.advance()) break
                    }
                } finally {
                    runCatching { ext.release() }
                }
            }

            if (muxer != null && totalSamples > 0) {
                muxer!!.stop()
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            tempSeg.delete()
            runCatching { muxer?.release() }
        }
    }

    private fun transcodeAudioFileToAacM4a(inputFile: File, outputM4a: File): Boolean {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) return false

            val inMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return false
            val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
            } else 48000
            val inChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 2
            val outChannels = inChannels.coerceIn(1, 2)

            extractor.selectTrack(audioTrackIndex)
            decoder = MediaCodec.createDecoderByType(inMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, outChannels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxTrack = -1
            var muxStarted = false

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decodeDone = false
            var encodeDone = false
            var decodedChannels = inChannels
            var lastEncPts = -1L
            var totalSamples = 0
            val pcmQueue = ArrayDeque<Pair<ByteArray, Long>>()

            while (!encodeDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        val sz = extractor.readSampleData(inBuf, 0)
                        if (sz < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = maxOf(0L, extractor.sampleTime)
                            decoder.queueInputBuffer(inIdx, 0, sz, pts, 0)
                            if (!extractor.advance()) {
                                inputDone = true
                            }
                        }
                    }
                }

                if (!decodeDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                decodedChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && decInfo.size > 0) {
                                outBuf.position(decInfo.offset)
                                outBuf.limit(decInfo.offset + decInfo.size)
                                val rawPcm = ByteArray(decInfo.size)
                                outBuf.get(rawPcm)
                                val pcm = if (decodedChannels > 2 && outChannels == 2) {
                                    downmixPcm16ToStereo(rawPcm, decodedChannels)
                                } else {
                                    rawPcm
                                }
                                pcmQueue.addLast(pcm to maxOf(0L, decInfo.presentationTimeUs))
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                decodeDone = true
                            }
                        }
                    }
                }

                while (pcmQueue.isNotEmpty() || (decodeDone && pcmQueue.isEmpty())) {
                    val encInIdx = encoder.dequeueInputBuffer(10_000)
                    if (encInIdx < 0) break
                    val encInBuf = encoder.getInputBuffer(encInIdx)!!
                    encInBuf.clear()
                    if (pcmQueue.isNotEmpty()) {
                        val (chunk, pts) = pcmQueue.first()
                        if (chunk.size <= encInBuf.remaining()) {
                            pcmQueue.removeFirst()
                            encInBuf.put(chunk)
                            encoder.queueInputBuffer(encInIdx, 0, chunk.size, pts, 0)
                        } else {
                            val take = encInBuf.remaining()
                            encInBuf.put(chunk, 0, take)
                            val rem = chunk.copyOfRange(take, chunk.size)
                            pcmQueue.removeFirst()
                            pcmQueue.addFirst(rem to pts)
                            encoder.queueInputBuffer(encInIdx, 0, take, pts, 0)
                        }
                    } else if (decodeDone) {
                        encoder.queueInputBuffer(encInIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        break
                    } else {
                        encoder.queueInputBuffer(encInIdx, 0, 0, 0L, 0)
                        break
                    }
                }

                while (true) {
                    val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 10_000)
                    if (encOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxStarted) {
                            muxTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxStarted = true
                        }
                    } else if (encOutIdx >= 0) {
                        val encOutBuf = encoder.getOutputBuffer(encOutIdx)
                        if (encOutBuf != null && encInfo.size > 0 && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxStarted) {
                            encOutBuf.position(encInfo.offset)
                            encOutBuf.limit(encInfo.offset + encInfo.size)
                            var pts = maxOf(0L, encInfo.presentationTimeUs)
                            if (pts <= lastEncPts) pts = lastEncPts + 1L
                            lastEncPts = pts
                            encInfo.presentationTimeUs = pts
                            encInfo.flags = 0
                            muxer.writeSampleData(muxTrack, encOutBuf, encInfo)
                            totalSamples++
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encodeDone = true
                            break
                        }
                    }
                }
            }

            if (muxStarted && totalSamples > 0) {
                muxer.stop()
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun downmixPcm16ToStereo(input: ByteArray, channels: Int): ByteArray {
        val sampleCount = input.size / (2 * channels)
        if (sampleCount <= 0) return ByteArray(0)
        val inBuf = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val outBytes = ByteArray(sampleCount * 4)
        val outBuf = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until sampleCount) {
            val base = i * channels
            val l = inBuf.get(base).toInt()
            val r = if (channels > 1) inBuf.get(base + 1).toInt() else l
            val c = if (channels >= 3) inBuf.get(base + 2).toInt() else 0
            val ls = if (channels >= 5) inBuf.get(base + 4).toInt() else 0
            val rs = if (channels >= 6) inBuf.get(base + 5).toInt() else 0
            val outL = (l + (c * 7) / 10 + (ls * 5) / 10).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            val outR = (r + (c * 7) / 10 + (rs * 5) / 10).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            outBuf.put(outL)
            outBuf.put(outR)
        }
        return outBytes
    }

    private fun looksLikeMp3File(file: File): Boolean {
        return try {
            val head = ByteArray(16)
            val read = file.inputStream().use { it.read(head) }
            if (read < 3) return false
            if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
                return true
            }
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
        val ok = tryRemuxWithMediaMuxer(inputFile, outM4a, audioOnly = true).success
        return if (ok && outM4a.exists() && outM4a.length() > 0L) {
            outM4a to "m4a"
        } else {
            inputFile to "mp4"
        }
    }

    private fun addTrackWithSanitizedFallback(muxer: MediaMuxer, format: MediaFormat): Int {
        try {
            return muxer.addTrack(format)
        } catch (_: Exception) {
        }
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return -1
        if (!mime.startsWith("audio/")) return -1
        return try {
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 48000
            val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val clean = MediaFormat.createAudioFormat(mime, sampleRate, channels)
            if (format.containsKey("csd-0")) clean.setByteBuffer("csd-0", format.getByteBuffer("csd-0"))
            if (format.containsKey("csd-1")) clean.setByteBuffer("csd-1", format.getByteBuffer("csd-1"))
            if (format.containsKey(MediaFormat.KEY_AAC_PROFILE)) clean.setInteger(MediaFormat.KEY_AAC_PROFILE, format.getInteger(MediaFormat.KEY_AAC_PROFILE))
            if (format.containsKey(MediaFormat.KEY_BIT_RATE)) clean.setInteger(MediaFormat.KEY_BIT_RATE, format.getInteger(MediaFormat.KEY_BIT_RATE))
            if (format.containsKey(MediaFormat.KEY_IS_ADTS)) clean.setInteger(MediaFormat.KEY_IS_ADTS, format.getInteger(MediaFormat.KEY_IS_ADTS))
            muxer.addTrack(clean)
        } catch (_: Exception) {
            -1
        }
    }

    private inline fun readSampleSafe(
        extractor: MediaExtractor,
        initialBuffer: ByteBuffer,
        onResize: (ByteBuffer) -> Unit
    ): Int {
        return try {
            extractor.readSampleData(initialBuffer, 0)
        } catch (_: IllegalArgumentException) {
            val biggerCap = maxOf(initialBuffer.capacity() * 2, 16 * 1024 * 1024)
            val grown = ByteBuffer.allocate(biggerCap)
            onResize(grown)
            extractor.readSampleData(grown, 0)
        }
    }

    private fun tryRemuxWithMediaMuxer(
        inputFile: File,
        outputFile: File,
        audioOnly: Boolean,
        audioInputFile: File? = null
    ): RemuxResult {
        val videoExtractor = MediaExtractor()
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var videoSamples = 0
        var audioSamples = 0
        return try {
            videoExtractor.setDataSource(inputFile.absolutePath)
            val trackCount = videoExtractor.trackCount
            if (trackCount <= 0) return RemuxResult(false, 0, 0)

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
                    runCatching { candExtractor.release() }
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
                        val muxTrackIndex = addTrackWithSanitizedFallback(muxer, format)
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
            val primaryMimePerTrack = mutableMapOf<Int, String>()
            for (i in 0 until trackCount) {
                val format = videoExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val include = when {
                    audioOnly -> mime.startsWith("audio/")
                    useSeparateAudio -> mime.startsWith("video/")
                    else -> mime.startsWith("video/") || mime.startsWith("audio/")
                }
                if (include) {
                    val muxTrackIndex = addTrackWithSanitizedFallback(muxer, format)
                    if (muxTrackIndex >= 0) {
                        videoTrackMap[i] = muxTrackIndex
                        primaryMimePerTrack[i] = mime
                        videoExtractor.selectTrack(i)
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        }
                    }
                }
            }

            if (videoTrackMap.isEmpty() && audioTrackMap.isEmpty()) return RemuxResult(false, 0, 0)

            var videoMore = videoTrackMap.isNotEmpty() && videoExtractor.sampleTrackIndex >= 0
            var audioMore = audioExtractor != null && audioTrackMap.isNotEmpty() && audioExtractor!!.sampleTrackIndex >= 0

            val vFirstPts = if (videoMore) videoExtractor.sampleTime else -1L
            val aFirstPts = if (audioMore) audioExtractor!!.sampleTime else -1L
            val (videoBasePts, audioBasePts) = when {
                vFirstPts >= 0L && aFirstPts >= 0L && kotlin.math.abs(vFirstPts - aFirstPts) > 2_000_000L ->
                    vFirstPts to aFirstPts
                vFirstPts > 0L && aFirstPts > 0L -> {
                    val common = minOf(vFirstPts, aFirstPts)
                    common to common
                }
                vFirstPts > 2_000_000L && aFirstPts < 0L -> vFirstPts to 0L
                aFirstPts > 2_000_000L && vFirstPts < 0L -> 0L to aFirstPts
                else -> 0L to 0L
            }

            muxer.start()
            var buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()
            val lastPtsPerTrack = mutableMapOf<Int, Long>()

            while (videoMore || audioMore) {
                val vNormTime = if (videoMore) maxOf(0L, videoExtractor.sampleTime - videoBasePts) else Long.MAX_VALUE
                val aNormTime = if (audioMore) maxOf(0L, audioExtractor!!.sampleTime - audioBasePts) else Long.MAX_VALUE
                val pickVideo = when {
                    videoMore && audioMore -> vNormTime <= aNormTime
                    videoMore -> true
                    else -> false
                }
                val activeExtractor = if (pickVideo) videoExtractor else audioExtractor!!
                val activeMap = if (pickVideo) videoTrackMap else audioTrackMap
                val basePts = if (pickVideo) videoBasePts else audioBasePts

                val sampleTrack = activeExtractor.sampleTrackIndex
                if (sampleTrack < 0) {
                    if (pickVideo) videoMore = false else audioMore = false
                    continue
                }

                buffer.clear()
                val sampleSize = readSampleSafe(activeExtractor, buffer) { newBuf -> buffer = newBuf }
                if (sampleSize < 0) {
                    if (pickVideo) videoMore = false else audioMore = false
                    continue
                }

                val muxTrack = activeMap[sampleTrack]
                if (muxTrack != null && sampleSize > 0) {
                    var pts = maxOf(0L, activeExtractor.sampleTime - basePts)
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
                    val isVideoTrack = pickVideo && (primaryMimePerTrack[sampleTrack]?.startsWith("video/") == true)
                    bufferInfo.flags = if (isVideoTrack) {
                        rawFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    try {
                        muxer.writeSampleData(muxTrack, buffer, bufferInfo)
                        if (pickVideo) videoSamples++ else audioSamples++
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
            RemuxResult(true, videoSamples, audioSamples)
        } catch (_: Exception) {
            RemuxResult(false, videoSamples, audioSamples)
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor?.release() }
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
            runCatching { retriever.release() }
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
            runCatching { extractor.release() }
        }
        return readDurationMs(file) > 0L
    }
}
