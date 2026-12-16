package com.example.download

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.muxer.AnnexBToAvccConverter
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

@OptIn(UnstableApi::class)
internal object Media3Remuxer {

    data class RemuxStats(
        val success: Boolean,
        val videoSamples: Int,
        val audioSamples: Int,
        val sawSourceAudioTrack: Boolean = false
    )

    private data class QueuedSample(
        val rawPtsUs: Long,
        val flags: Int,
        val data: ByteArray,
        val isVideo: Boolean
    )

    private data class AudioPullItem(
        val ptsUs: Long,
        val data: ByteArray,
        val isEos: Boolean = false
    )

    private data class FileSlice(
        val file: File,
        val startOffset: Long,
        val length: Long
    )

    /**
     * Zero-copy DataReader over one or more physical file slices with full seek support.
     */
    private class SliceSequenceDataReader(private val slices: List<FileSlice>) : DataReader {
        val totalLength: Long = slices.sumOf { it.length }
        private val prefixEnds: LongArray = LongArray(slices.size).also { arr ->
            var acc = 0L
            for (i in slices.indices) {
                acc += slices[i].length
                arr[i] = acc
            }
        }
        private var logicalPos = 0L
        private var currentSliceIdx = -1
        private var raf: RandomAccessFile? = null

        fun seek(position: Long) {
            logicalPos = position.coerceIn(0L, totalLength)
            repositionRaf()
        }

        private fun repositionRaf() {
            if (logicalPos >= totalLength || slices.isEmpty()) {
                closeRaf()
                currentSliceIdx = -1
                return
            }
            var idx = 0
            while (idx < slices.size && logicalPos >= prefixEnds[idx]) {
                idx++
            }
            if (idx >= slices.size) {
                closeRaf()
                currentSliceIdx = -1
                return
            }
            val sliceStart = if (idx == 0) 0L else prefixEnds[idx - 1]
            val offsetInSlice = logicalPos - sliceStart
            val targetSlice = slices[idx]
            if (idx != currentSliceIdx || raf == null) {
                closeRaf()
                raf = RandomAccessFile(targetSlice.file, "r")
                currentSliceIdx = idx
            }
            raf?.seek(targetSlice.startOffset + offsetInSlice)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (logicalPos >= totalLength) return C.RESULT_END_OF_INPUT
            if (currentSliceIdx < 0 || raf == null) {
                repositionRaf()
            }
            val idx = currentSliceIdx
            val r = raf ?: return C.RESULT_END_OF_INPUT
            if (idx < 0 || idx >= slices.size) return C.RESULT_END_OF_INPUT
            val sliceEnd = prefixEnds[idx]
            val availInSlice = (sliceEnd - logicalPos).coerceAtMost(length.toLong()).toInt()
            if (availInSlice <= 0) {
                repositionRaf()
                return read(buffer, offset, length)
            }
            val n = r.read(buffer, offset, availInSlice)
            if (n < 0) return C.RESULT_END_OF_INPUT
            logicalPos += n
            if (logicalPos >= sliceEnd) {
                repositionRaf()
            }
            return n
        }

        fun close() {
            closeRaf()
        }

        private fun closeRaf() {
            runCatching { raf?.close() }
            raf = null
        }
    }

    /**
     * Collects TrackOutput callbacks per track and emits completed samples via [onSample].
     */
    private class DemuxTrackBuffer(
        val trackId: Int,
        val trackType: Int,
        private val onFormat: (DemuxTrackBuffer, Format) -> Unit,
        private val onSample: (DemuxTrackBuffer, Long, Int, ByteArray) -> Unit
    ) : TrackOutput {
        var latestFormat: Format? = null
            private set
        private var staging = ByteArray(128 * 1024)
        private var stagingLen = 0
        private var discardRemaining = 0

        override fun format(format: Format) {
            latestFormat = format
            onFormat(this, format)
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            partRole: Int
        ): Int {
            if (length <= 0) return 0
            if (partRole != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                val scratch = ByteArray(minOf(length, 8192))
                val read = input.read(scratch, 0, scratch.size)
                if (read == C.RESULT_END_OF_INPUT) {
                    if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                    throw EOFException()
                }
                return read
            }
            ensureCapacity(stagingLen + length)
            val read = input.read(staging, stagingLen, length)
            if (read == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                throw EOFException()
            }
            if (read > 0) {
                stagingLen += read
            }
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, partRole: Int) {
            if (length <= 0) return
            if (partRole != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                data.skipBytes(length)
                return
            }
            ensureCapacity(stagingLen + length)
            data.readBytes(staging, stagingLen, length)
            stagingLen += length
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {
            val sampleEnd = stagingLen - offset
            val sampleStart = sampleEnd - size
            if (size <= 0 || sampleStart < 0 || sampleEnd > stagingLen) {
                if (offset in 1 until stagingLen) {
                    System.arraycopy(staging, stagingLen - offset, staging, 0, offset)
                    stagingLen = offset
                } else {
                    stagingLen = 0
                }
                return
            }
            val payload = staging.copyOfRange(sampleStart, sampleEnd)
            if (offset > 0) {
                System.arraycopy(staging, sampleEnd, staging, 0, offset)
                stagingLen = offset
            } else {
                stagingLen = 0
            }
            onSample(this, timeUs, flags, payload)
        }

        private fun ensureCapacity(required: Int) {
            if (required <= staging.size) return
            var next = maxOf(staging.size * 2, required)
            staging = staging.copyOf(next)
        }
    }

    private class CapturingExtractorOutput(
        private val onTrackFormat: (DemuxTrackBuffer, Format) -> Unit,
        private val onTrackSample: (DemuxTrackBuffer, Long, Int, ByteArray) -> Unit,
        private val onAllTracksEnded: () -> Unit
    ) : ExtractorOutput {
        val tracks = linkedMapOf<Int, DemuxTrackBuffer>()
        var tracksEnded = false
            private set

        override fun track(id: Int, type: Int): TrackOutput {
            return tracks.getOrPut(id) {
                DemuxTrackBuffer(id, type, onTrackFormat, onTrackSample)
            }
        }

        override fun endTracks() {
            tracksEnded = true
            onAllTracksEnded()
        }

        override fun seekMap(seekMap: SeekMap) = Unit
    }

    /**
     * Pull-based sequential reader for separate audio files/segments so audio samples are interleaved
     * directly with video without building an intermediate M4A that erases initial PTS origin.
     */
    private class AudioSampleStream(
        private val units: List<List<FileSlice>>,
        private val preferredAudioOrdinal: Int? = null
    ) {
        private var unitIdx = 0
        private var extractor: Extractor? = null
        private var dataReader: SliceSequenceDataReader? = null
        private var extractorInput: ExtractorInput? = null
        private val posHolder = PositionHolder()
        private var eofReached = false

        var detectedFormat: Format? = null
            private set
        private var selectedTrackId: Int? = null
        private var audioTracksSeen = 0
        private val queue = ArrayDeque<AudioPullItem>()

        fun primeFormatAndFirstSample(): AudioPullItem? {
            while (queue.isEmpty() && !eofReached) {
                if (!stepUnitRead()) {
                    if (!advanceToNextUnit()) {
                        eofReached = true
                        break
                    }
                }
            }
            return queue.firstOrNull()
        }

        fun peekNext(): AudioPullItem? {
            while (queue.isEmpty() && !eofReached) {
                if (!stepUnitRead()) {
                    if (!advanceToNextUnit()) {
                        eofReached = true
                        break
                    }
                }
            }
            return queue.firstOrNull()
        }

        fun pollNext(): AudioPullItem? {
            val item = peekNext()
            if (item != null) {
                queue.removeFirst()
            }
            return item
        }

        fun close() {
            releaseUnit()
        }

        private fun advanceToNextUnit(): Boolean {
            releaseUnit()
            unitIdx++
            return unitIdx < units.size
        }

        private fun ensureUnitOpened(): Boolean {
            if (extractor != null && extractorInput != null) return true
            while (unitIdx < units.size) {
                val slices = units[unitIdx]
                val totalLen = slices.sumOf { it.length }
                if (totalLen < 64L) {
                    unitIdx++
                    continue
                }
                val reader = SliceSequenceDataReader(slices)
                val probeExt = pickExtractor(reader)
                if (probeExt == null) {
                    reader.close()
                    unitIdx++
                    continue
                }
                audioTracksSeen = 0
                val unitSelectedIdRef = intArrayOf(-1)
                val output = CapturingExtractorOutput(
                    onTrackFormat = { tb, fmt ->
                        val isAudio = MimeTypes.isAudio(fmt.sampleMimeType) || tb.trackType == C.TRACK_TYPE_AUDIO
                        if (isAudio) {
                            val ord = audioTracksSeen++
                            val pick = preferredAudioOrdinal == null || ord == preferredAudioOrdinal
                            if (unitSelectedIdRef[0] < 0 && (pick || ord == 0)) {
                                unitSelectedIdRef[0] = tb.trackId
                                selectedTrackId = tb.trackId
                                if (detectedFormat == null) {
                                    detectedFormat = sanitizeAudioFormat(fmt)
                                }
                            }
                        }
                    },
                    onTrackSample = { tb, ptsUs, flags, bytes ->
                        if (tb.trackId == unitSelectedIdRef[0] && bytes.isNotEmpty()) {
                            val clean = stripAdtsIfNeeded(bytes)
                            if (clean.isNotEmpty()) {
                                queue.addLast(AudioPullItem(maxOf(0L, ptsUs), clean))
                            }
                        }
                    },
                    onAllTracksEnded = {}
                )
                reader.seek(0L)
                probeExt.init(output)
                dataReader = reader
                extractor = probeExt
                extractorInput = DefaultExtractorInput(reader, 0L, reader.totalLength)
                posHolder.position = 0L
                return true
            }
            return false
        }

        private fun stepUnitRead(): Boolean {
            if (!ensureUnitOpened()) return false
            val ext = extractor ?: return false
            val reader = dataReader ?: return false
            val input = extractorInput ?: return false
            return try {
                val res = ext.read(input, posHolder)
                when (res) {
                    Extractor.RESULT_CONTINUE -> true
                    Extractor.RESULT_SEEK -> {
                        val nextPos = posHolder.position.coerceIn(0L, reader.totalLength)
                        reader.seek(nextPos)
                        extractorInput = DefaultExtractorInput(reader, nextPos, reader.totalLength)
                        true
                    }
                    else -> false
                }
            } catch (_: Throwable) {
                false
            }
        }

        private fun releaseUnit() {
            runCatching { extractor?.release() }
            runCatching { dataReader?.close() }
            extractor = null
            dataReader = null
            extractorInput = null
        }
    }

    /**
     * Remuxes segmented MPEG-TS (e.g. HLS .ts segments) + optional embedded or separate audio into a
     * FastStart MP4 via Media3 TsExtractor + Mp4Muxer with exact B-frame CTTS and joint discontinuity sync.
     */
    fun remuxTsSegmentsToMp4(
        segmentFiles: List<File>,
        outputMp4: File,
        includeEmbeddedAudio: Boolean = true,
        segmentDiscontinuities: List<Int> = emptyList(),
        separateAudioFiles: List<File> = emptyList(),
        separateAudioInitFile: File? = null,
        audioDiscontinuities: List<Int> = emptyList(),
        onProgress: ((Float) -> Unit)? = null
    ): RemuxStats {
        if (segmentFiles.isEmpty()) return RemuxStats(false, 0, 0)
        val segSlices = segmentFiles.mapNotNull { buildTsFileSlices(it) }
        if (segSlices.isEmpty()) return RemuxStats(false, 0, 0)

        val sepAudioUnits = buildSeparateAudioUnits(separateAudioFiles, separateAudioInitFile)
        val audioCursor = if (sepAudioUnits.isNotEmpty()) AudioSampleStream(sepAudioUnits) else null
        return try {
            val firstSepAudio = audioCursor?.primeFormatAndFirstSample()
            val sepAudioFormat = audioCursor?.detectedFormat?.takeIf {
                it.sampleMimeType in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES
            }
            val useSeparateAudio = sepAudioFormat != null && firstSepAudio != null
            if (separateAudioFiles.isNotEmpty() && !useSeparateAudio) {
                // Separate audio exists (e.g. EC-3/AC-3 or unsupported format) -> let caller fall back or transcode
                return RemuxStats(false, 0, 0)
            }

            remuxVideoUnitsWithOptionalAudio(
                videoUnits = segSlices,
                videoUnitIsTs = true,
                videoDiscontinuities = if (segmentDiscontinuities.size == segmentFiles.size) segmentDiscontinuities else emptyList(),
                outputMp4 = outputMp4,
                includeEmbeddedAudio = includeEmbeddedAudio && !useSeparateAudio,
                separateAudioCursor = if (useSeparateAudio) audioCursor else null,
                separateAudioFormat = if (useSeparateAudio) sepAudioFormat else null,
                audioDiscontinuities = audioDiscontinuities,
                onProgress = onProgress
            )
        } finally {
            audioCursor?.close()
        }
    }

    /**
     * Remuxes segmented fMP4 (init.mp4 + segment list) + optional embedded or separate audio into a single MP4.
     */
    fun remuxSegmentedFmp4ToMp4(
        videoInitFile: File,
        videoSegmentFiles: List<File>,
        outputMp4: File,
        includeEmbeddedAudio: Boolean = true,
        separateAudioFiles: List<File> = emptyList(),
        separateAudioInitFile: File? = null,
        onProgress: ((Float) -> Unit)? = null
    ): RemuxStats {
        if (!videoInitFile.exists() || videoInitFile.length() < 24L || videoSegmentFiles.isEmpty()) {
            return RemuxStats(false, 0, 0)
        }
        val initSlice = FileSlice(videoInitFile, 0L, videoInitFile.length())
        val videoUnits = videoSegmentFiles.mapNotNull { seg ->
            if (seg.exists() && seg.length() > 0L) {
                listOf(initSlice, FileSlice(seg, 0L, seg.length()))
            } else null
        }
        if (videoUnits.isEmpty()) return RemuxStats(false, 0, 0)

        val sepAudioUnits = buildSeparateAudioUnits(separateAudioFiles, separateAudioInitFile)
        val audioCursor = if (sepAudioUnits.isNotEmpty()) AudioSampleStream(sepAudioUnits) else null
        return try {
            val firstSepAudio = audioCursor?.primeFormatAndFirstSample()
            val sepAudioFormat = audioCursor?.detectedFormat?.takeIf {
                it.sampleMimeType in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES
            }
            val useSeparateAudio = sepAudioFormat != null && firstSepAudio != null
            if (separateAudioFiles.isNotEmpty() && !useSeparateAudio) {
                return RemuxStats(false, 0, 0)
            }
            remuxVideoUnitsWithOptionalAudio(
                videoUnits = videoUnits,
                videoUnitIsTs = false,
                videoDiscontinuities = emptyList(),
                outputMp4 = outputMp4,
                includeEmbeddedAudio = includeEmbeddedAudio && !useSeparateAudio,
                separateAudioCursor = if (useSeparateAudio) audioCursor else null,
                separateAudioFormat = if (useSeparateAudio) sepAudioFormat else null,
                audioDiscontinuities = emptyList(),
                onProgress = onProgress
            )
        } finally {
            audioCursor?.close()
        }
    }

    /**
     * Remuxes a single TS/MP4/M4A file (optionally paired with a separate audio file, audio-only, or
     * selecting a specific audio track ordinal/index).
     */
    fun remuxSingleFileToMp4(
        inputFile: File,
        outputFile: File,
        audioOnly: Boolean = false,
        separateAudioFile: File? = null,
        preferredAudioOrdinal: Int? = null,
        onProgress: ((Float) -> Unit)? = null
    ): RemuxStats {
        if (!inputFile.exists() || inputFile.length() < 64L) return RemuxStats(false, 0, 0)
        if (audioOnly) {
            val slices = buildTsFileSlices(inputFile) ?: listOf(FileSlice(inputFile, 0L, inputFile.length()))
            val cursor = AudioSampleStream(listOf(slices), preferredAudioOrdinal = preferredAudioOrdinal)
            return try {
                val first = cursor.primeFormatAndFirstSample() ?: return RemuxStats(false, 0, 0)
                val fmt = cursor.detectedFormat ?: return RemuxStats(false, 0, 0)
                if (fmt.sampleMimeType !in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES) {
                    return RemuxStats(false, 0, 0)
                }
                val estReserve = minOf(8 * 1024 * 1024, maxOf(32 * 1024, (inputFile.length() / 200L).toInt()))
                FileOutputStream(outputFile).use { fos ->
                    val muxer = Mp4Muxer.Builder(fos)
                        .setAttemptStreamableOutputEnabled(true)
                        .setLastSampleDurationBehavior(Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS)
                        .experimentalSetFreeSpaceAfterFileTypeBox(estReserve)
                        .build()
                    var audioCount = 0
                    try {
                        val aTrackId = muxer.addTrack(fmt)
                        val pacer = AacAudioPacer(fmt.sampleRate)
                        val shift = 250_000L - first.ptsUs
                        var item: AudioPullItem? = first
                        var firstPolled = false
                        while (item != null) {
                            val rawPts = if (!firstPolled) {
                                firstPolled = true
                                cursor.pollNext()
                                first.ptsUs
                            } else {
                                item.ptsUs
                            }
                            val writePts = pacer.acceptAndStamp(rawPts + shift)
                            if (writePts != null) {
                                val bytes = item.data
                                muxer.writeSampleData(
                                    aTrackId,
                                    ByteBuffer.wrap(bytes),
                                    BufferInfo(writePts, bytes.size, 0)
                                )
                                audioCount++
                            }
                            item = cursor.pollNext()
                        }
                    } finally {
                        muxer.close()
                    }
                    onProgress?.invoke(1f)
                    RemuxStats(audioCount > 0, 0, audioCount)
                }
            } catch (_: Throwable) {
                RemuxStats(false, 0, 0)
            } finally {
                cursor.close()
            }
        }

        val inputIsTs = MediaMuxerHelper.looksLikeMpegTsFile(inputFile)
        val mainSlices = if (inputIsTs) {
            buildTsFileSlices(inputFile) ?: return RemuxStats(false, 0, 0)
        } else {
            listOf(FileSlice(inputFile, 0L, inputFile.length()))
        }
        val sepUnits = if (separateAudioFile != null && separateAudioFile.exists() && separateAudioFile.length() >= 64L) {
            buildSeparateAudioUnits(listOf(separateAudioFile), null)
        } else emptyList()
        val audioCursor = if (sepUnits.isNotEmpty()) AudioSampleStream(sepUnits) else null
        return try {
            val firstSepAudio = audioCursor?.primeFormatAndFirstSample()
            val sepAudioFormat = audioCursor?.detectedFormat?.takeIf {
                it.sampleMimeType in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES
            }
            val useSeparateAudio = sepAudioFormat != null && firstSepAudio != null
            if (separateAudioFile != null && separateAudioFile.exists() && !useSeparateAudio) {
                return RemuxStats(false, 0, 0)
            }
            remuxVideoUnitsWithOptionalAudio(
                videoUnits = listOf(mainSlices),
                videoUnitIsTs = inputIsTs,
                videoDiscontinuities = emptyList(),
                outputMp4 = outputFile,
                includeEmbeddedAudio = !useSeparateAudio,
                preferredEmbeddedAudioOrdinal = preferredAudioOrdinal,
                separateAudioCursor = if (useSeparateAudio) audioCursor else null,
                separateAudioFormat = if (useSeparateAudio) sepAudioFormat else null,
                audioDiscontinuities = emptyList(),
                onProgress = onProgress
            )
        } finally {
            audioCursor?.close()
        }
    }

    private fun remuxVideoUnitsWithOptionalAudio(
        videoUnits: List<List<FileSlice>>,
        videoUnitIsTs: Boolean,
        videoDiscontinuities: List<Int>,
        outputMp4: File,
        includeEmbeddedAudio: Boolean,
        preferredEmbeddedAudioOrdinal: Int? = null,
        separateAudioCursor: AudioSampleStream? = null,
        separateAudioFormat: Format? = null,
        audioDiscontinuities: List<Int> = emptyList(),
        onProgress: ((Float) -> Unit)? = null
    ): RemuxStats {
        if (videoUnits.isEmpty()) return RemuxStats(false, 0, 0)

        var fos: FileOutputStream? = null
        var muxer: Mp4Muxer? = null
        var muxVideoTrackId = -1
        var muxAudioTrackId = -1
        var videoFormat: Format? = null
        var embeddedAudioFormat: Format? = null
        var activeVideoMime: String = MimeTypes.VIDEO_H264
        var videoSamplesWritten = 0
        var audioSamplesWritten = 0
        var sawSourceAudioTrack = separateAudioFormat != null

        var videoFrameDurUs = 33_333L
        var aacPacer: AacAudioPacer? = separateAudioFormat?.let { AacAudioPacer(it.sampleRate) }

        var offsetInitialized = false
        var curVideoShiftUs = 0L
        var curAudioShiftUs = 0L
        var prevMaxVideoPtsUs = Long.MIN_VALUE
        var prevEndAudioPtsUs = -1L
        var hadFirstVideoKeyframe = false
        var firstVideoGopMinPtsUs = Long.MAX_VALUE
        var prevDiscId: Int? = null

        val sepFirstItem = separateAudioCursor?.peekNext()
        var sepAudioShiftUs = 0L
        var sepAudioOffsetLocked = false
        var prevSepRawAudioPtsUs = Long.MIN_VALUE
        val sepAudioPacer = separateAudioFormat?.let { AacAudioPacer(it.sampleRate) }
        val recentVideoPts = ArrayDeque<Long>(64)

        // Reserve enough header free space so even 2-hour movies place moov BEFORE mdat cleanly in-place
        val totalVideoBytes = videoUnits.sumOf { u -> u.sumOf { it.length } }
        val estReserve = minOf(
            16 * 1024 * 1024,
            maxOf(
                32 * 1024,
                maxOf(videoUnits.size * 12 * 1024, (totalVideoBytes / 160L).toInt())
            )
        )

        fun writeVideoSampleToMuxer(rawSample: QueuedSample) {
            if (muxer == null || muxVideoTrackId < 0) return
            val clean = sanitizeAnnexBVideoSample(rawSample.data, activeVideoMime, rawSample.flags)
                ?: return
            val (payload, fixedFlags) = clean
            val isKey = (fixedFlags and C.BUFFER_FLAG_KEY_FRAME) != 0
            if (!hadFirstVideoKeyframe) {
                if (!isKey) return
                hadFirstVideoKeyframe = true
            }
            val ptsUs = maxOf(0L, rawSample.rawPtsUs + curVideoShiftUs)
            // Deduplicate identical overlapped frames at segment boundaries without touching B-frame order
            if (ptsUs in recentVideoPts) return
            if (recentVideoPts.size >= 48) recentVideoPts.removeFirst()
            recentVideoPts.addLast(ptsUs)

            if (prevMaxVideoPtsUs != Long.MIN_VALUE && ptsUs > prevMaxVideoPtsUs) {
                val d = ptsUs - prevMaxVideoPtsUs
                if (d in 12_000L..90_000L) {
                    videoFrameDurUs = d
                }
            }
            if (ptsUs > prevMaxVideoPtsUs) prevMaxVideoPtsUs = ptsUs
            if (ptsUs < firstVideoGopMinPtsUs) firstVideoGopMinPtsUs = ptsUs

            muxer!!.writeSampleData(
                muxVideoTrackId,
                ByteBuffer.wrap(payload),
                BufferInfo(ptsUs, payload.size, fixedFlags and C.BUFFER_FLAG_KEY_FRAME)
            )
            videoSamplesWritten++
        }

        fun drainSeparateAudioUpTo(targetVideoPtsUs: Long) {
            val cursor = separateAudioCursor ?: return
            if (muxer == null || muxAudioTrackId < 0 || !sepAudioOffsetLocked) return
            val pacer = sepAudioPacer ?: return
            while (true) {
                val peek = cursor.peekNext() ?: break
                if (prevSepRawAudioPtsUs != Long.MIN_VALUE &&
                    (peek.ptsUs + 500_000L < prevSepRawAudioPtsUs || peek.ptsUs > prevSepRawAudioPtsUs + 15_000_000L)
                ) {
                    val anchor = if (prevEndAudioPtsUs >= 0L) prevEndAudioPtsUs + pacer.frameDurationUs else 250_000L
                    sepAudioShiftUs = anchor - peek.ptsUs
                }
                val candPtsUs = peek.ptsUs + sepAudioShiftUs
                if (candPtsUs > targetVideoPtsUs) break
                val popped = cursor.pollNext() ?: break
                prevSepRawAudioPtsUs = popped.ptsUs
                if (hadFirstVideoKeyframe && firstVideoGopMinPtsUs != Long.MAX_VALUE &&
                    candPtsUs < firstVideoGopMinPtsUs - maxOf(pacer.frameDurationUs * 2L, 45_000L)
                ) {
                    continue
                }
                val stamped = pacer.acceptAndStamp(maxOf(0L, candPtsUs)) ?: continue
                prevEndAudioPtsUs = stamped
                muxer!!.writeSampleData(
                    muxAudioTrackId,
                    ByteBuffer.wrap(popped.data),
                    BufferInfo(stamped, popped.data.size, 0)
                )
                audioSamplesWritten++
            }
        }

        return try {
            fos = FileOutputStream(outputMp4)
            muxer = Mp4Muxer.Builder(fos)
                .setAttemptStreamableOutputEnabled(true)
                .setAnnexBToAvccConverter(AnnexBToAvccConverter.DEFAULT)
                .setLastSampleDurationBehavior(Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS)
                .experimentalSetFreeSpaceAfterFileTypeBox(estReserve)
                .build()

            val totalUnits = videoUnits.size.coerceAtLeast(1)
            var lastProgressMs = 0L

            for ((unitIdx, slices) in videoUnits.withIndex()) {
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastProgressMs >= 200L || unitIdx == totalUnits - 1) {
                        lastProgressMs = now
                        onProgress(((unitIdx + 1).toFloat() / totalUnits).coerceIn(0f, 1f))
                    }
                }
                val totalLen = slices.sumOf { it.length }
                if (totalLen < 64L) continue

                val reader = SliceSequenceDataReader(slices)
                val extractor: Extractor = if (videoUnitIsTs) {
                    TsExtractor(
                        TsExtractor.MODE_SINGLE_PMT,
                        TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET),
                        DefaultTsPayloadReaderFactory(0)
                    )
                } else {
                    pickExtractor(reader) ?: run {
                        reader.close()
                        continue
                    }
                }

                try {
                    reader.seek(0L)
                    var unitVideoTrackId = -1
                    var unitAudioTrackId = -1
                    var audioOrdinalsSeen = 0
                    var unitVideoFormat: Format? = null
                    var unitAudioFormat: Format? = null

                    // Head buffer locks segment anchor & keyframe before streaming directly
                    val headQueue = ArrayList<QueuedSample>(64)
                    var headFlushed = false

                    fun flushHeadQueueAndStartTracks() {
                        if (headFlushed) return
                        headFlushed = true

                        if (muxVideoTrackId < 0) {
                            val rawVFmt = unitVideoFormat ?: return
                            val firstKeySample = headQueue.firstOrNull { it.isVideo }?.data
                            val sanitizedVFmt = sanitizeVideoFormat(rawVFmt, firstKeySample) ?: return
                            if (sanitizedVFmt.sampleMimeType !in Mp4Muxer.SUPPORTED_VIDEO_SAMPLE_MIME_TYPES) {
                                return
                            }
                            videoFormat = sanitizedVFmt
                            activeVideoMime = sanitizedVFmt.sampleMimeType ?: MimeTypes.VIDEO_H264
                            muxVideoTrackId = muxer!!.addTrack(sanitizedVFmt)

                            if (separateAudioFormat != null) {
                                muxAudioTrackId = muxer!!.addTrack(separateAudioFormat)
                            } else if (includeEmbeddedAudio && unitAudioFormat != null) {
                                val sanitizedAFmt = sanitizeAudioFormat(unitAudioFormat!!)
                                if (sanitizedAFmt != null &&
                                    sanitizedAFmt.sampleMimeType in Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES
                                ) {
                                    embeddedAudioFormat = sanitizedAFmt
                                    aacPacer = AacAudioPacer(sanitizedAFmt.sampleRate)
                                    muxAudioTrackId = muxer!!.addTrack(sanitizedAFmt)
                                }
                            }
                        }

                        if (muxVideoTrackId < 0) return

                        // Determine earliest displayable video PTS (from first keyframe onward on unit 0)
                        var sawKeyInHead = hadFirstVideoKeyframe
                        var vMinRaw: Long? = null
                        var aMinRaw: Long? = null
                        for (s in headQueue) {
                            if (s.isVideo) {
                                val isKey = isKeySample(s.data, activeVideoMime, s.flags)
                                if (!sawKeyInHead) {
                                    if (!isKey) continue
                                    sawKeyInHead = true
                                }
                                if (vMinRaw == null || s.rawPtsUs < vMinRaw) vMinRaw = s.rawPtsUs
                            } else {
                                if (aMinRaw == null || s.rawPtsUs < aMinRaw) aMinRaw = s.rawPtsUs
                            }
                        }
                        if (vMinRaw == null) {
                            for (s in headQueue) {
                                if (s.isVideo && (vMinRaw == null || s.rawPtsUs < vMinRaw)) {
                                    vMinRaw = s.rawPtsUs
                                }
                            }
                        }

                        val curDiscId = videoDiscontinuities.getOrNull(unitIdx)
                        if (!offsetInitialized) {
                            val effectiveAMin = if (separateAudioCursor != null) {
                                sepFirstItem?.ptsUs
                            } else {
                                aMinRaw
                            }
                            val (vShift, aShift) = Mp4FormatAndTimingHelper.computeInitialTrackShifts(
                                vMinPtsUs = vMinRaw,
                                aMinPtsUs = effectiveAMin,
                                targetAnchorUs = 250_000L
                            )
                            curVideoShiftUs = vShift
                            curAudioShiftUs = aShift
                            sepAudioShiftUs = aShift
                            sepAudioOffsetLocked = true
                            offsetInitialized = true
                            prevDiscId = curDiscId
                        } else {
                            val discChanged = curDiscId != null && prevDiscId != null && curDiscId != prevDiscId
                            val candV = vMinRaw?.let { it + curVideoShiftUs }
                            val candA = aMinRaw?.let { it + curAudioShiftUs }
                            val vJumped = candV != null && prevMaxVideoPtsUs != Long.MIN_VALUE &&
                                (candV + 500_000L < prevMaxVideoPtsUs || candV > prevMaxVideoPtsUs + 15_000_000L)
                            val aJumped = candA != null && prevEndAudioPtsUs >= 0L &&
                                (candA + 500_000L < prevEndAudioPtsUs || candA > prevEndAudioPtsUs + 15_000_000L)
                            if (discChanged || vJumped || aJumped) {
                                val vAnchor = if (prevMaxVideoPtsUs != Long.MIN_VALUE) {
                                    prevMaxVideoPtsUs + videoFrameDurUs
                                } else 250_000L
                                val aAnchor = if (prevEndAudioPtsUs >= 0L) {
                                    prevEndAudioPtsUs + (aacPacer?.frameDurationUs ?: 21_333L)
                                } else 250_000L
                                val jointAnchor = maxOf(vAnchor, aAnchor)
                                if (vMinRaw != null && aMinRaw != null && abs(vMinRaw - aMinRaw) <= 2_000_000L) {
                                    val shared = jointAnchor - minOf(vMinRaw, aMinRaw)
                                    curVideoShiftUs = shared
                                    curAudioShiftUs = shared
                                } else {
                                    if (vMinRaw != null && (discChanged || vJumped)) {
                                        curVideoShiftUs = jointAnchor - vMinRaw
                                    }
                                    if (aMinRaw != null && (discChanged || aJumped)) {
                                        curAudioShiftUs = jointAnchor - aMinRaw
                                    }
                                }
                            }
                            prevDiscId = curDiscId
                        }

                        // Pass 1 over headQueue: write video samples first so firstVideoGopMinPtsUs is known for audio trim
                        for (s in headQueue) {
                            if (s.isVideo) {
                                writeVideoSampleToMuxer(s)
                            }
                        }
                        if (separateAudioCursor != null) {
                            if (prevMaxVideoPtsUs != Long.MIN_VALUE) {
                                drainSeparateAudioUpTo(prevMaxVideoPtsUs)
                            }
                        } else if (muxAudioTrackId >= 0) {
                            val pacer = aacPacer
                            val trimBefore = if (firstVideoGopMinPtsUs != Long.MAX_VALUE) {
                                firstVideoGopMinPtsUs - maxOf((pacer?.frameDurationUs ?: 21_333L) * 2L, 45_000L)
                            } else Long.MIN_VALUE
                            for (s in headQueue) {
                                if (!s.isVideo) {
                                    val rawShifted = s.rawPtsUs + curAudioShiftUs
                                    if (rawShifted < trimBefore) continue
                                    val stamped = pacer?.acceptAndStamp(maxOf(0L, rawShifted)) ?: maxOf(0L, rawShifted)
                                    prevEndAudioPtsUs = stamped
                                    muxer!!.writeSampleData(
                                        muxAudioTrackId,
                                        ByteBuffer.wrap(s.data),
                                        BufferInfo(stamped, s.data.size, 0)
                                    )
                                    audioSamplesWritten++
                                }
                            }
                        }
                        headQueue.clear()
                    }

                    val output = CapturingExtractorOutput(
                        onTrackFormat = { tb, fmt ->
                            val mime = fmt.sampleMimeType.orEmpty()
                            val isVideo = MimeTypes.isVideo(mime) || tb.trackType == C.TRACK_TYPE_VIDEO
                            val isAudio = MimeTypes.isAudio(mime) || tb.trackType == C.TRACK_TYPE_AUDIO
                            if (isVideo && unitVideoTrackId < 0) {
                                unitVideoTrackId = tb.trackId
                                unitVideoFormat = fmt
                            } else if (includeEmbeddedAudio && separateAudioCursor == null && isAudio) {
                                sawSourceAudioTrack = true
                                val ord = audioOrdinalsSeen++
                                val pick = preferredEmbeddedAudioOrdinal == null || ord == preferredEmbeddedAudioOrdinal
                                if (unitAudioTrackId < 0 && (pick || ord == 0)) {
                                    unitAudioTrackId = tb.trackId
                                    unitAudioFormat = fmt
                                }
                            }
                        },
                        onTrackSample = { tb, ptsUs, flags, bytes ->
                            if (bytes.isEmpty()) return@CapturingExtractorOutput
                            val isVideo = tb.trackId == unitVideoTrackId
                            val isAudio = tb.trackId == unitAudioTrackId
                            if (!isVideo && !isAudio) return@CapturingExtractorOutput

                            val samplePts = maxOf(0L, ptsUs)
                            val sampleBytes = if (isAudio) stripAdtsIfNeeded(bytes) else bytes
                            if (sampleBytes.isEmpty()) return@CapturingExtractorOutput

                            if (!headFlushed) {
                                headQueue.add(QueuedSample(samplePts, flags, sampleBytes, isVideo))
                                val headVideoCount = headQueue.count { it.isVideo }
                                val hasKeyOrRunning = hadFirstVideoKeyframe ||
                                    headQueue.any { it.isVideo && isKeySample(it.data, activeVideoMime, it.flags) }
                                val needAudioFmt = includeEmbeddedAudio && separateAudioCursor == null &&
                                    embeddedAudioFormat == null && unitAudioTrackId < 0
                                val ready = unitVideoFormat != null && hasKeyOrRunning &&
                                    ((!needAudioFmt && headVideoCount >= 20) || headQueue.size >= 120)
                                if (ready) {
                                    flushHeadQueueAndStartTracks()
                                }
                            } else {
                                if (isVideo) {
                                    val s = QueuedSample(samplePts, flags, sampleBytes, true)
                                    writeVideoSampleToMuxer(s)
                                    if (separateAudioCursor != null && prevMaxVideoPtsUs != Long.MIN_VALUE) {
                                        drainSeparateAudioUpTo(prevMaxVideoPtsUs)
                                    }
                                } else if (muxAudioTrackId >= 0) {
                                    val pacer = aacPacer
                                    val stamped = pacer?.acceptAndStamp(maxOf(0L, samplePts + curAudioShiftUs))
                                        ?: maxOf(0L, samplePts + curAudioShiftUs)
                                    prevEndAudioPtsUs = stamped
                                    muxer!!.writeSampleData(
                                        muxAudioTrackId,
                                        ByteBuffer.wrap(sampleBytes),
                                        BufferInfo(stamped, sampleBytes.size, 0)
                                    )
                                    audioSamplesWritten++
                                }
                            }
                        },
                        onAllTracksEnded = {}
                    )

                    extractor.init(output)
                    var input: ExtractorInput = DefaultExtractorInput(reader, 0L, reader.totalLength)
                    val posHolder = PositionHolder()
                    while (true) {
                        val res = extractor.read(input, posHolder)
                        if (res == Extractor.RESULT_SEEK) {
                            val nextPos = posHolder.position.coerceIn(0L, reader.totalLength)
                            reader.seek(nextPos)
                            input = DefaultExtractorInput(reader, nextPos, reader.totalLength)
                        } else if (res != Extractor.RESULT_CONTINUE) {
                            break
                        }
                    }
                    if (!headFlushed && headQueue.isNotEmpty()) {
                        flushHeadQueueAndStartTracks()
                    }
                } finally {
                    runCatching { extractor.release() }
                    runCatching { reader.close() }
                }
            }

            if (separateAudioCursor != null && muxVideoTrackId >= 0 && muxAudioTrackId >= 0 && prevMaxVideoPtsUs != Long.MIN_VALUE) {
                drainSeparateAudioUpTo(prevMaxVideoPtsUs + 500_000L)
            }

            muxer.close()
            muxer = null
            fos.close()
            fos = null

            val ok = videoSamplesWritten > 0 && outputMp4.exists() && outputMp4.length() > 64L
            RemuxStats(ok, videoSamplesWritten, audioSamplesWritten, sawSourceAudioTrack)
        } catch (_: Throwable) {
            RemuxStats(false, videoSamplesWritten, audioSamplesWritten, sawSourceAudioTrack)
        } finally {
            runCatching { muxer?.close() }
            runCatching { fos?.close() }
        }
    }

    /**
     * Maintains uniform PCM-grid audio pacing so segment overlaps or PES jitter never clampAAC durations to 1us.
     */
    private class AacAudioPacer(sampleRate: Int) {
        val frameDurationUs: Long = if (sampleRate > 0) {
            (1024L * 1_000_000L) / sampleRate.toLong()
        } else 21_333L

        private var lastStampedPtsUs = -1L

        fun acceptAndStamp(candidatePtsUs: Long): Long? {
            if (lastStampedPtsUs < 0L) {
                lastStampedPtsUs = candidatePtsUs.coerceAtLeast(0L)
                return lastStampedPtsUs
            }
            // If frame genuinely overlaps an already-written AAC frame by > half a frame, drop the duplicate overlap
            if (candidatePtsUs + (frameDurationUs / 2L) <= lastStampedPtsUs) {
                return null
            }
            // If frame arrived slightly behind or identical (jitter <= half frame), advance cleanly by full AAC frame duration
            val stamped = if (candidatePtsUs <= lastStampedPtsUs) {
                lastStampedPtsUs + frameDurationUs
            } else {
                candidatePtsUs
            }
            lastStampedPtsUs = stamped
            return stamped
        }
    }

    private fun buildTsFileSlices(file: File): List<FileSlice>? {
        if (!file.exists() || file.length() < 188L) return null
        val head = ByteArray(minOf(64 * 1024, file.length().toInt()))
        val syncOff = try {
            file.inputStream().use { inp ->
                val r = inp.read(head)
                if (r > 0) MediaMuxerHelper.findMpegTsSyncOffset(head, r) else -1
            }
        } catch (_: Throwable) {
            -1
        }
        if (syncOff < 0) return null
        val len = file.length() - syncOff.toLong()
        if (len < 188L) return null
        return listOf(FileSlice(file, syncOff.toLong(), len))
    }

    private fun buildSeparateAudioUnits(
        audioFiles: List<File>,
        audioInitFile: File?
    ): List<List<FileSlice>> {
        if (audioFiles.isEmpty()) return emptyList()
        if (audioInitFile != null && audioInitFile.exists() && audioInitFile.length() >= 24L) {
            val initSlice = FileSlice(audioInitFile, 0L, audioInitFile.length())
            return audioFiles.mapNotNull { f ->
                if (f.exists() && f.length() > 0L) listOf(initSlice, FileSlice(f, 0L, f.length())) else null
            }
        }
        return audioFiles.mapNotNull { f ->
            if (!f.exists() || f.length() < 64L) null
            else buildTsFileSlices(f) ?: listOf(FileSlice(f, 0L, f.length()))
        }
    }

    private fun pickExtractor(reader: SliceSequenceDataReader): Extractor? {
        val candidates = listOf(
            FragmentedMp4Extractor(),
            Mp4Extractor(),
            TsExtractor(
                TsExtractor.MODE_SINGLE_PMT,
                TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET),
                DefaultTsPayloadReaderFactory(0)
            ),
            AdtsExtractor(),
            Mp3Extractor()
        )
        for (ext in candidates) {
            val matched = try {
                reader.seek(0L)
                val probe = DefaultExtractorInput(reader, 0L, reader.totalLength)
                ext.sniff(probe)
            } catch (_: Throwable) {
                false
            }
            if (matched) {
                reader.seek(0L)
                return ext
            }
            runCatching { ext.release() }
        }
        reader.seek(0L)
        return null
    }

    private fun sanitizeVideoFormat(orig: Format, fallbackKeySample: ByteArray?): Format? {
        val mime = orig.sampleMimeType ?: return null
        if (mime == MimeTypes.VIDEO_H264) {
            val nals = collectAnnexBNals(orig.initializationData, fallbackKeySample)
            val sps = nals.firstOrNull { (it[0].toInt() and 0x1F) == 7 } ?: return null
            val pps = nals.firstOrNull { (it[0].toInt() and 0x1F) == 8 } ?: return null
            val csd0 = ByteArray(4 + sps.size).also {
                it[0] = 0; it[1] = 0; it[2] = 0; it[3] = 1
                System.arraycopy(sps, 0, it, 4, sps.size)
            }
            val csd1 = ByteArray(4 + pps.size).also {
                it[0] = 0; it[1] = 0; it[2] = 0; it[3] = 1
                System.arraycopy(pps, 0, it, 4, pps.size)
            }
            val spsInfo = Mp4FormatAndTimingHelper.parseH264SpsCropInfo(csd0)
            val width = spsInfo?.croppedWidth?.takeIf { it in 16..8192 } ?: orig.width.coerceAtLeast(16)
            val height = spsInfo?.croppedHeight?.takeIf { it in 16..8192 } ?: orig.height.coerceAtLeast(16)
            return orig.buildUpon()
                .setWidth(width)
                .setHeight(height)
                .setInitializationData(listOf(csd0, csd1))
                .build()
        }
        if (mime == MimeTypes.VIDEO_H265) {
            val nals = collectAnnexBNals(orig.initializationData, fallbackKeySample)
            val vps = nals.firstOrNull { ((it[0].toInt() ushr 1) and 0x3F) == 32 } ?: return null
            val sps = nals.firstOrNull { ((it[0].toInt() ushr 1) and 0x3F) == 33 } ?: return null
            val pps = nals.firstOrNull { ((it[0].toInt() ushr 1) and 0x3F) == 34 } ?: return null
            val combined = ByteArrayOutputStream(12 + vps.size + sps.size + pps.size)
            for (nal in listOf(vps, sps, pps)) {
                combined.write(0); combined.write(0); combined.write(0); combined.write(1)
                combined.write(nal)
            }
            return orig.buildUpon()
                .setInitializationData(listOf(combined.toByteArray()))
                .build()
        }
        return orig
    }

    private fun sanitizeAudioFormat(orig: Format): Format? {
        val mime = orig.sampleMimeType ?: return null
        if (mime != MimeTypes.AUDIO_AAC) return orig
        val sr = if (orig.sampleRate > 0) orig.sampleRate else 48000
        val ch = if (orig.channelCount > 0) orig.channelCount else 2
        if (orig.initializationData.isNotEmpty() && orig.initializationData[0].isNotEmpty()) {
            return orig.buildUpon().setSampleRate(sr).setChannelCount(ch).build()
        }
        val freqIdx = when (sr) {
            96000 -> 0; 88200 -> 1; 64000 -> 2; 48000 -> 3; 44100 -> 4; 32000 -> 5
            24000 -> 6; 22050 -> 7; 16000 -> 8; 12000 -> 9; 11025 -> 10; 8000 -> 11
            else -> 4
        }
        val chanCfg = ch.coerceIn(1, 7)
        val asc = byteArrayOf(
            ((2 shl 3) or (freqIdx ushr 1)).toByte(),
            (((freqIdx and 0x01) shl 7) or (chanCfg shl 3)).toByte()
        )
        return orig.buildUpon()
            .setSampleRate(sr)
            .setChannelCount(ch)
            .setInitializationData(listOf(asc))
            .build()
    }

    private fun stripAdtsIfNeeded(sample: ByteArray): ByteArray {
        if (sample.size < 7) return sample
        val b0 = sample[0].toInt() and 0xFF
        val b1 = sample[1].toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return sample
        val b3 = sample[3].toInt() and 0xFF
        val b4 = sample[4].toInt() and 0xFF
        val b5 = sample[5].toInt() and 0xFF
        val frameLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
        if (frameLen != sample.size) return sample
        val headerLen = if ((b1 and 0x01) == 1) 7 else 9
        return if (sample.size > headerLen) sample.copyOfRange(headerLen, sample.size) else sample
    }

    private fun collectAnnexBNals(
        initData: List<ByteArray>,
        extraSample: ByteArray?
    ): List<ByteArray> {
        val result = ArrayList<ByteArray>()
        fun addFromBlob(blob: ByteArray) {
            if (blob.isEmpty()) return
            val found = splitAnnexBNals(blob)
            if (found.isNotEmpty()) {
                result.addAll(found)
            } else {
                result.add(blob)
            }
        }
        for (csd in initData) addFromBlob(csd)
        if (extraSample != null) {
            result.addAll(splitAnnexBNals(extraSample))
        }
        return result
    }

    private fun splitAnnexBNals(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        var nalStart = -1
        while (i < data.size) {
            val is4 = i + 3 < data.size && data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()
            val is3 = !is4 && i + 2 < data.size && data[i] == 0.toByte() &&
                data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()
            if (is4 || is3) {
                if (nalStart >= 0 && i > nalStart) {
                    out.add(data.copyOfRange(nalStart, i))
                }
                val scLen = if (is4) 4 else 3
                nalStart = i + scLen
                i += scLen
            } else {
                i++
            }
        }
        if (nalStart >= 0 && nalStart < data.size) {
            out.add(data.copyOfRange(nalStart, data.size))
        }
        return out
    }

    private fun isKeySample(data: ByteArray, mime: String, rawFlags: Int): Boolean {
        if (mime != MimeTypes.VIDEO_H264 && mime != MimeTypes.VIDEO_H265) {
            return (rawFlags and C.BUFFER_FLAG_KEY_FRAME) != 0
        }
        val nals = splitAnnexBNals(data)
        if (nals.isEmpty()) return (rawFlags and C.BUFFER_FLAG_KEY_FRAME) != 0
        return if (mime == MimeTypes.VIDEO_H264) {
            nals.any { (it[0].toInt() and 0x1F) == 5 }
        } else {
            nals.any { ((it[0].toInt() ushr 1) and 0x3F) in 16..21 }
        }
    }

    /**
     * Strips Filler/empty NAL units, normalizes Annex-B start codes to 4 bytes, and sets exact
     * keyframe flag based on actual IDR/IRAP NAL unit presence.
     */
    private fun sanitizeAnnexBVideoSample(
        data: ByteArray,
        mime: String,
        rawFlags: Int
    ): Pair<ByteArray, Int>? {
        if (mime != MimeTypes.VIDEO_H264 && mime != MimeTypes.VIDEO_H265) {
            return data to rawFlags
        }
        val nals = splitAnnexBNals(data)
        if (nals.isEmpty()) return null
        val out = ByteArrayOutputStream(data.size + 16)
        var hasSlice = false
        var hasKeyNal = false
        for (nal in nals) {
            if (nal.isEmpty()) continue
            if (mime == MimeTypes.VIDEO_H264) {
                val t = nal[0].toInt() and 0x1F
                if (t == 12) continue // drop Filler Data NAL
                if (t == 5) hasKeyNal = true
                if (t in 1..5) hasSlice = true
            } else {
                val t = (nal[0].toInt() ushr 1) and 0x3F
                if (t == 38) continue // drop HEVC FD_NUT
                if (t in 16..21) hasKeyNal = true
                if (t in 0..21) hasSlice = true
            }
            out.write(0); out.write(0); out.write(0); out.write(1)
            out.write(nal)
        }
        if (!hasSlice) return null
        val cleanFlags = if (hasKeyNal) C.BUFFER_FLAG_KEY_FRAME else 0
        return out.toByteArray() to cleanFlags
    }
}
