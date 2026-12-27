package com.example.download

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object MediaMuxerHelper {

    private data class RemuxResult(
        val success: Boolean,
        val videoSamples: Int,
        val audioSamples: Int,
        val videoIntendedPtsUs: LongArray? = null,
        val forceRepairCtts: Boolean = false
    )

    private data class TrackFormatSetup(
        val format: MediaFormat,
        val stripAdtsHeader: Boolean
    )

    private data class StreamPtsWindow(
        val minVideoPtsUs: Long? = null,
        val maxVideoPtsUs: Long? = null,
        val minAudioPtsUs: Long? = null,
        val videoMime: String? = null,
        val visibleWidth: Int = 0,
        val visibleHeight: Int = 0
    )

    private fun peekStreamPtsWindow(
        file: File,
        maxSamplesPerTrack: Int = 18
    ): StreamPtsWindow? {
        if (!file.exists() || file.length() < 64L) return null
        val ext = MediaExtractor()
        return try {
            ext.setDataSource(file.absolutePath)
            var vTrack = -1
            var aTrack = -1
            var videoMime: String? = null
            var visibleW = 0
            var visibleH = 0
            for (i in 0 until ext.trackCount) {
                val fmt = ext.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && vTrack < 0) {
                    vTrack = i
                    videoMime = mime
                    val dims = Mp4FormatAndTimingHelper.extractVisibleVideoDimensions(fmt)
                    visibleW = dims.first
                    visibleH = dims.second
                    ext.selectTrack(i)
                } else if (mime.startsWith("audio/") && aTrack < 0) {
                    aTrack = i
                    ext.selectTrack(i)
                }
            }
            if (vTrack < 0 && aTrack < 0) return null

            var vMin: Long? = null
            var vMax: Long? = null
            var aMin: Long? = null
            var vSeen = 0
            var aSeen = 0
            var totalSeen = 0
            while (ext.sampleTrackIndex >= 0 && totalSeen < maxSamplesPerTrack * 3) {
                val tr = ext.sampleTrackIndex
                val t = ext.sampleTime
                if (t >= 0L) {
                    if (tr == vTrack) {
                        if (vMin == null || t < vMin) vMin = t
                        if (vMax == null || t > vMax) vMax = t
                        vSeen++
                    } else if (tr == aTrack) {
                        if (aMin == null || t < aMin) aMin = t
                        aSeen++
                    }
                }
                totalSeen++
                val enoughVideo = (vTrack < 0 || vSeen >= maxSamplesPerTrack)
                val enoughAudio = (aTrack < 0 || aSeen >= 8)
                if (enoughVideo && enoughAudio) break
                if (!ext.advance()) break
            }
            StreamPtsWindow(
                minVideoPtsUs = vMin,
                maxVideoPtsUs = vMax,
                minAudioPtsUs = aMin,
                videoMime = videoMime,
                visibleWidth = visibleW,
                visibleHeight = visibleH
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { ext.release() }
        }
    }

    private fun peekMpegTsSegmentWindow(seg: File, tempOut: File): StreamPtsWindow? {
        if (!seg.exists() || seg.length() < 188L) return null
        val headBuf = ByteArray(64 * 1024)
        val syncOff = try {
            seg.inputStream().use { inp ->
                val r = inp.read(headBuf)
                if (r > 0) findMpegTsSyncOffset(headBuf, r) else -1
            }
        } catch (_: Throwable) {
            -1
        }
        if (syncOff < 0) return null
        val path = if (syncOff == 0) {
            seg
        } else {
            val copyBuf = ByteArray(64 * 1024)
            seg.inputStream().use { inp ->
                var rem = syncOff.toLong()
                while (rem > 0L) {
                    val sk = inp.skip(rem)
                    if (sk <= 0L) break
                    rem -= sk
                }
                FileOutputStream(tempOut).use { out ->
                    while (true) {
                        val r = inp.read(copyBuf)
                        if (r <= 0) break
                        out.write(copyBuf, 0, r)
                    }
                }
            }
            tempOut
        }
        return peekStreamPtsWindow(path, maxSamplesPerTrack = 16)
    }

    private fun combineFilesBuffered(
        initFile: File?,
        segmentFiles: List<File>,
        outFile: File,
        onProgress: ((Float) -> Unit)? = null
    ) {
        val buf = ByteArray(512 * 1024)
        val headBuf = ByteArray(64 * 1024)
        val stripTsPadding = initFile == null
        val totalSegs = segmentFiles.size.coerceAtLeast(1)
        var lastReportMs = 0L
        FileOutputStream(outFile).use { out ->
            initFile?.takeIf { it.exists() }?.inputStream()?.use { inp ->
                while (true) {
                    val r = inp.read(buf)
                    if (r <= 0) break
                    out.write(buf, 0, r)
                }
            }
            for ((idx, seg) in segmentFiles.withIndex()) {
                if (seg.exists() && seg.length() > 0L) {
                    seg.inputStream().use { inp ->
                        if (stripTsPadding) {
                            val firstRead = inp.read(headBuf)
                            if (firstRead > 0) {
                                val tsOffset = findMpegTsSyncOffset(headBuf, firstRead)
                                if (tsOffset > 0) {
                                    out.write(headBuf, tsOffset, firstRead - tsOffset)
                                } else if (tsOffset < 0 && startsWithHtmlOrJsonError(headBuf, firstRead)) {
                                    // Skip HTML/JSON 403/404 error segment so it does not corrupt the stream
                                    return@use
                                } else {
                                    out.write(headBuf, 0, firstRead)
                                }
                            } else {
                                return@use
                            }
                        }
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                    }
                }
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 250L || idx == totalSegs - 1) {
                        lastReportMs = now
                        onProgress(((idx + 1).toFloat() / totalSegs).coerceIn(0f, 1f))
                    }
                }
            }
        }
    }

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
        directAudioFile: File? = null,
        segmentDiscontinuities: List<Int> = emptyList(),
        audioDiscontinuities: List<Int> = emptyList(),
        onProgress: ((Float) -> Unit)? = null
    ): Pair<File, String> {
        val rawExt = if (initSegmentFile != null) "mp4" else "ts"
        val combinedRaw = File(workDir, "combined_raw.$rawExt")

        // Filter incompatible #EXT-X-DISCONTINUITY groups (e.g. ad/bumper segments with mismatched resolution/codec)
        var effectiveVideoSegs = segmentFiles
        var effectiveVideoDiscs = segmentDiscontinuities
        var effectiveAudioSegs = audioSegmentFiles
        val probeTmp = File(workDir, "tmp_disc_probe.ts")
        val groupTempFiles = mutableListOf<File>()
        val excludedDiscIds = mutableSetOf<Int>()
        val hasExplicitDiscGroups = !wantAudioOnly &&
            initSegmentFile == null &&
            segmentDiscontinuities.size == segmentFiles.size &&
            segmentDiscontinuities.distinct().size > 1

        if (hasExplicitDiscGroups) {
            data class GroupStats(val discId: Int, val indices: List<Int>, val totalBytes: Long, val sig: StreamPtsWindow?)
            val byDisc = segmentFiles.indices.groupBy { segmentDiscontinuities[it] }
            val stats = byDisc.map { (discId, idxs) ->
                val rep = idxs.map { segmentFiles[it] }.firstOrNull { it.exists() && it.length() >= 188L }
                val sig = rep?.let { peekMpegTsSegmentWindow(it, probeTmp) }
                val bytes = idxs.sumOf { i -> segmentFiles[i].takeIf { it.exists() }?.length() ?: 0L }
                GroupStats(discId, idxs, bytes, sig)
            }
            val validSigStats = stats.filter { it.sig != null && it.sig.visibleWidth > 0 && it.sig.visibleHeight > 0 }
            val dominantSig = validSigStats
                .groupBy { Triple(it.sig!!.videoMime.orEmpty(), it.sig.visibleWidth, it.sig.visibleHeight) }
                .maxByOrNull { (_, list) -> list.sumOf { it.indices.size } }
                ?.key
            if (dominantSig != null) {
                for (st in validSigStats) {
                    val k = Triple(st.sig!!.videoMime.orEmpty(), st.sig.visibleWidth, st.sig.visibleHeight)
                    if (k != dominantSig && st.indices.size < segmentFiles.size / 2) {
                        excludedDiscIds.add(st.discId)
                    }
                }
            }
            probeTmp.delete()
            if (excludedDiscIds.isNotEmpty()) {
                val keptIndices = segmentFiles.indices.filter { segmentDiscontinuities[it] !in excludedDiscIds }
                if (keptIndices.isNotEmpty()) {
                    effectiveVideoSegs = keptIndices.map { segmentFiles[it] }
                    effectiveVideoDiscs = keptIndices.map { segmentDiscontinuities[it] }
                    if (audioDiscontinuities.size == audioSegmentFiles.size && audioSegmentFiles.isNotEmpty()) {
                        val keptAudio = audioSegmentFiles.indices.filter { audioDiscontinuities[it] !in excludedDiscIds }
                        if (keptAudio.isNotEmpty()) {
                            effectiveAudioSegs = keptAudio.map { audioSegmentFiles[it] }
                        }
                    }
                }
            }
        }

        val targetExt = if (wantAudioOnly) "m4a" else "mp4"
        val muxedFile = File(workDir, "output.$targetExt")
        val recoveredFiles = mutableListOf<File>()
        var result = RemuxResult(false, 0, 0)
        var usedMedia3Primary = false

        val separateAudioInputs = when {
            effectiveAudioSegs.isNotEmpty() -> effectiveAudioSegs
            directAudioFile != null && directAudioFile.exists() && directAudioFile.length() > 0L -> listOf(directAudioFile)
            else -> emptyList()
        }

        // Primary path: Media3 Extractor + Mp4Muxer (exact B-frame CTTS, joint discontinuity sync, uniform AAC pacing)
        if (!wantAudioOnly) {
            val m3Stats = if (initSegmentFile == null) {
                Media3Remuxer.remuxTsSegmentsToMp4(
                    segmentFiles = effectiveVideoSegs,
                    outputMp4 = muxedFile,
                    includeEmbeddedAudio = true,
                    segmentDiscontinuities = effectiveVideoDiscs,
                    separateAudioFiles = separateAudioInputs,
                    separateAudioInitFile = audioInitSegmentFile,
                    audioDiscontinuities = audioDiscontinuities,
                    onProgress = onProgress
                )
            } else {
                Media3Remuxer.remuxSegmentedFmp4ToMp4(
                    videoInitFile = initSegmentFile,
                    videoSegmentFiles = effectiveVideoSegs,
                    outputMp4 = muxedFile,
                    includeEmbeddedAudio = true,
                    separateAudioFiles = separateAudioInputs,
                    separateAudioInitFile = audioInitSegmentFile,
                    onProgress = onProgress
                )
            }
            val needsAudio = separateAudioInputs.isNotEmpty() || m3Stats.sawSourceAudioTrack
            if (m3Stats.success && m3Stats.videoSamples > 0 && (!needsAudio || m3Stats.audioSamples > 0)) {
                result = RemuxResult(true, m3Stats.videoSamples, m3Stats.audioSamples)
                usedMedia3Primary = true
            } else {
                muxedFile.delete()
            }
        } else if (initSegmentFile == null && effectiveVideoSegs.size == 1) {
            val m3Audio = Media3Remuxer.remuxSingleFileToMp4(
                inputFile = effectiveVideoSegs[0],
                outputFile = muxedFile,
                audioOnly = true,
                onProgress = onProgress
            )
            if (m3Audio.success && m3Audio.audioSamples > 0) {
                result = RemuxResult(true, 0, m3Audio.audioSamples)
                usedMedia3Primary = true
            } else {
                muxedFile.delete()
            }
        }

        val isMultiSegFmp4Video = !wantAudioOnly && initSegmentFile != null && effectiveVideoSegs.size > 1
        val isMultiSegFmp4AudioOnly = wantAudioOnly && initSegmentFile != null && effectiveVideoSegs.size > 1
        val hasSeparateAudioSegs = !wantAudioOnly && effectiveAudioSegs.size > 1 && audioInitSegmentFile != null

        fun ensureCombinedRaw(combineStart: Float = 0f, combineEnd: Float = 0.25f): File {
            if (!combinedRaw.exists() || combinedRaw.length() == 0L) {
                combineFilesBuffered(initSegmentFile, effectiveVideoSegs, combinedRaw) { p ->
                    onProgress?.invoke(combineStart + (combineEnd - combineStart) * p)
                }
            }
            return combinedRaw
        }

        var combinedAudioRaw: File? = null
        fun ensureCombinedAudioRaw(startFrac: Float = 0.20f, endFrac: Float = 0.25f): File? {
            if (effectiveAudioSegs.isEmpty()) return null
            if (combinedAudioRaw == null) {
                val audExt = if (audioInitSegmentFile != null) "m4a" else "ts"
                val audOut = File(workDir, "combined_audio.$audExt")
                combineFilesBuffered(audioInitSegmentFile, effectiveAudioSegs, audOut) { p ->
                    onProgress?.invoke(startFrac + (endFrac - startFrac) * p)
                }
                combinedAudioRaw = audOut
            }
            return combinedAudioRaw?.takeIf { it.exists() && it.length() > 0L }
        }

        // Build per-discontinuity-group TS files only if fallback path is needed
        val tsMuxUnits: List<File> = if (!result.success && !wantAudioOnly && initSegmentFile == null && effectiveVideoSegs.size > 1) {
            val remainingGroups = if (effectiveVideoDiscs.size == effectiveVideoSegs.size) {
                effectiveVideoDiscs.distinct().size
            } else 1
            if (remainingGroups > 1) {
                val grouped = effectiveVideoSegs.indices.groupBy { effectiveVideoDiscs[it] }
                val units = mutableListOf<File>()
                var gIdx = 0
                for ((_, idxs) in grouped) {
                    val gFile = File(workDir, "disc_group_${gIdx++}.ts")
                    combineFilesBuffered(null, idxs.map { effectiveVideoSegs[it] }, gFile)
                    if (gFile.exists() && gFile.length() >= 188L) {
                        units.add(gFile)
                        groupTempFiles.add(gFile)
                    }
                }
                units
            } else {
                val s0 = effectiveVideoSegs.getOrNull(0)?.let { peekMpegTsSegmentWindow(it, probeTmp) }
                val s1 = effectiveVideoSegs.getOrNull(1)?.let { peekMpegTsSegmentWindow(it, probeTmp) }
                probeTmp.delete()
                val hasImplicitPtsReset = s0 != null && s1 != null &&
                    s0.maxVideoPtsUs != null && s1.minVideoPtsUs != null &&
                    (s1.minVideoPtsUs + 500_000L < s0.maxVideoPtsUs || s1.minVideoPtsUs > s0.maxVideoPtsUs + 15_000_000L)
                if (hasImplicitPtsReset) effectiveVideoSegs else emptyList()
            }
        } else emptyList()

        val preferSegmentedTsPath = tsMuxUnits.size > 1
        val combineEndFrac = if (effectiveAudioSegs.isNotEmpty() && audioInitSegmentFile == null) 0.20f else 0.25f
        if (!result.success && !isMultiSegFmp4Video && !isMultiSegFmp4AudioOnly && !preferSegmentedTsPath) {
            ensureCombinedRaw(0f, combineEndFrac)
        }

        var audioInputFile: File? = if (!result.success && !wantAudioOnly) {
            when {
                effectiveAudioSegs.isNotEmpty() && audioInitSegmentFile != null && effectiveAudioSegs.size > 1 -> null
                effectiveAudioSegs.isNotEmpty() -> ensureCombinedAudioRaw(0.20f, 0.25f)
                directAudioFile != null && directAudioFile.exists() && directAudioFile.length() > 0L -> directAudioFile
                else -> null
            }
        } else null

        if (!result.success && !wantAudioOnly) {
            // For multi-segment fMP4 audio (DASH / fMP4 HLS), rebuild per-segment so MPEG4Extractor never truncates at segment 0
            if (hasSeparateAudioSegs) {
                val perSegAudio = File(workDir, "recovered_seg_audio.m4a")
                val rebuildOk = rebuildSegmentedAudioToM4a(audioInitSegmentFile!!, effectiveAudioSegs, perSegAudio, workDir) { p ->
                    onProgress?.invoke(0.25f * p)
                }
                if (rebuildOk && perSegAudio.exists() && perSegAudio.length() > 0L) {
                    recoveredFiles.add(perSegAudio)
                    audioInputFile = perSegAudio
                } else {
                    perSegAudio.delete()
                    val transcodedAudio = File(workDir, "transcoded_audio.m4a")
                    val transOk = transcodeSegmentedAudioToAacM4a(audioInitSegmentFile, effectiveAudioSegs, transcodedAudio, workDir) { p ->
                        onProgress?.invoke(0.10f + 0.15f * p)
                    }
                    if (transOk && transcodedAudio.exists() && transcodedAudio.length() > 0L) {
                        recoveredFiles.add(transcodedAudio)
                        audioInputFile = transcodedAudio
                    } else {
                        transcodedAudio.delete()
                        audioInputFile = ensureCombinedAudioRaw(0.20f, 0.25f)
                    }
                }
            }

            if (isMultiSegFmp4Video) {
                val videoStart = if (hasSeparateAudioSegs) 0.25f else 0f
                // Multi-segment fMP4 video: remux per-segment directly (handles both separate audioInputFile and embedded fMP4 audio)
                result = remuxSegmentedFmp4VideoWithAudio(
                    videoInitFile = initSegmentFile!!,
                    videoSegmentFiles = effectiveVideoSegs,
                    audioInputFile = audioInputFile,
                    outputMp4 = muxedFile,
                    workDir = workDir,
                    onProgress = { p ->
                        onProgress?.invoke(videoStart + (1f - videoStart) * p)
                    }
                )
            } else if (preferSegmentedTsPath) {
                val videoStart = if (audioInputFile != null) 0.25f else 0f
                result = remuxSegmentedTsVideoWithAudio(
                    segmentFiles = tsMuxUnits,
                    audioInputFile = audioInputFile,
                    outputMp4 = muxedFile,
                    workDir = workDir,
                    onProgress = { p ->
                        onProgress?.invoke(videoStart + (1f - videoStart) * p)
                    }
                )
            }

            if (!result.success && !usedMedia3Primary) {
                if (muxedFile.exists()) muxedFile.delete()
                val remuxStart = if (isMultiSegFmp4Video || preferSegmentedTsPath) 0f else 0.25f
                result = tryRemuxWithMediaMuxer(
                    inputFile = ensureCombinedRaw(),
                    outputFile = muxedFile,
                    audioOnly = false,
                    audioInputFile = audioInputFile,
                    onProgress = { p ->
                        onProgress?.invoke(remuxStart + (1f - remuxStart) * p)
                    }
                )
            }

            if (!usedMedia3Primary && (!result.success || result.videoSamples == 0) && initSegmentFile == null && effectiveVideoSegs.size > 1) {
                muxedFile.delete()
                result = remuxSegmentedTsVideoWithAudio(
                    segmentFiles = effectiveVideoSegs,
                    audioInputFile = audioInputFile,
                    outputMp4 = muxedFile,
                    workDir = workDir,
                    onProgress = { p ->
                        onProgress?.invoke(0.25f + 0.75f * p)
                    }
                )
            }

            val hasSeparateAudio = audioInputFile != null || audioSegmentFiles.isNotEmpty()
            val needsAudioRecovery = !usedMedia3Primary && (
                (hasSeparateAudio && (!result.success || result.audioSamples == 0)) ||
                    (!hasSeparateAudio && (!result.success || result.audioSamples == 0) && fileHasAudioTrack(ensureCombinedRaw()))
                )

            if (needsAudioRecovery) {
                // 1) If segmented fMP4 audio exists, ensure clean AAC .m4a recovery
                if (effectiveAudioSegs.isNotEmpty() && audioInitSegmentFile != null) {
                    val perSegAudio = File(workDir, "recovered_seg_audio_retry.m4a")
                    if (rebuildSegmentedAudioToM4a(audioInitSegmentFile, effectiveAudioSegs, perSegAudio, workDir) &&
                        perSegAudio.exists() && perSegAudio.length() > 0L
                    ) {
                        recoveredFiles.add(perSegAudio)
                        audioInputFile = perSegAudio
                        muxedFile.delete()
                        result = when {
                            isMultiSegFmp4Video -> remuxSegmentedFmp4VideoWithAudio(initSegmentFile!!, effectiveVideoSegs, audioInputFile, muxedFile, workDir)
                            preferSegmentedTsPath -> remuxSegmentedTsVideoWithAudio(tsMuxUnits, audioInputFile, muxedFile, workDir)
                            initSegmentFile == null && effectiveVideoSegs.size > 1 -> {
                                val directRes = tryRemuxWithMediaMuxer(ensureCombinedRaw(), muxedFile, false, audioInputFile)
                                if (directRes.success && directRes.videoSamples > 0) directRes
                                else {
                                    muxedFile.delete()
                                    remuxSegmentedTsVideoWithAudio(effectiveVideoSegs, audioInputFile, muxedFile, workDir)
                                }
                            }
                            else -> tryRemuxWithMediaMuxer(ensureCombinedRaw(), muxedFile, false, audioInputFile)
                        }
                    }
                }

                // 2) If audio still missing/failed (e.g., ec-3/ac-3/opus/mp3 or non-muxer-friendly audio), transcode to AAC .m4a
                if (!result.success || result.audioSamples == 0) {
                    val transcodedAudio = File(workDir, "transcoded_audio_retry.m4a")
                    val transcodedOk = when {
                        effectiveAudioSegs.isNotEmpty() && audioInitSegmentFile != null -> {
                            transcodeSegmentedAudioToAacM4a(audioInitSegmentFile, effectiveAudioSegs, transcodedAudio, workDir) ||
                                (audioInputFile != null && transcodeAudioFileToAacM4a(audioInputFile, transcodedAudio))
                        }
                        audioInputFile != null -> transcodeAudioFileToAacM4a(audioInputFile, transcodedAudio)
                        isMultiSegFmp4Video -> {
                            transcodeSegmentedAudioToAacM4a(initSegmentFile!!, effectiveVideoSegs, transcodedAudio, workDir) ||
                                transcodeAudioFileToAacM4a(ensureCombinedRaw(), transcodedAudio)
                        }
                        else -> transcodeAudioFileToAacM4a(ensureCombinedRaw(), transcodedAudio)
                    }
                    if (transcodedOk && transcodedAudio.exists() && transcodedAudio.length() > 0L) {
                        recoveredFiles.add(transcodedAudio)
                        audioInputFile = transcodedAudio
                        muxedFile.delete()
                        val m3Retry = if (initSegmentFile == null) {
                            Media3Remuxer.remuxTsSegmentsToMp4(
                                segmentFiles = effectiveVideoSegs,
                                outputMp4 = muxedFile,
                                includeEmbeddedAudio = false,
                                segmentDiscontinuities = effectiveVideoDiscs,
                                separateAudioFiles = listOf(transcodedAudio),
                                onProgress = onProgress
                            )
                        } else {
                            Media3Remuxer.remuxSegmentedFmp4ToMp4(
                                videoInitFile = initSegmentFile,
                                videoSegmentFiles = effectiveVideoSegs,
                                outputMp4 = muxedFile,
                                includeEmbeddedAudio = false,
                                separateAudioFiles = listOf(transcodedAudio),
                                onProgress = onProgress
                            )
                        }
                        if (m3Retry.success && m3Retry.videoSamples > 0 && m3Retry.audioSamples > 0) {
                            result = RemuxResult(true, m3Retry.videoSamples, m3Retry.audioSamples)
                            usedMedia3Primary = true
                        } else {
                            muxedFile.delete()
                            result = when {
                                isMultiSegFmp4Video -> remuxSegmentedFmp4VideoWithAudio(initSegmentFile!!, effectiveVideoSegs, audioInputFile, muxedFile, workDir)
                                preferSegmentedTsPath -> remuxSegmentedTsVideoWithAudio(tsMuxUnits, audioInputFile, muxedFile, workDir)
                                initSegmentFile == null && effectiveVideoSegs.size > 1 -> {
                                    val directRes = tryRemuxWithMediaMuxer(ensureCombinedRaw(), muxedFile, false, audioInputFile)
                                    if (directRes.success && directRes.videoSamples > 0) directRes
                                    else {
                                        muxedFile.delete()
                                        remuxSegmentedTsVideoWithAudio(effectiveVideoSegs, audioInputFile, muxedFile, workDir)
                                    }
                                }
                                else -> tryRemuxWithMediaMuxer(ensureCombinedRaw(), muxedFile, false, audioInputFile)
                            }
                        }
                    }
                }
            }

            // 3) Last-resort video-only fallback ONLY if muxing with audio still produced no playable file
            if (!result.success || !muxedFile.exists() || muxedFile.length() == 0L || result.videoSamples == 0) {
                muxedFile.delete()
                result = when {
                    isMultiSegFmp4Video -> remuxSegmentedFmp4VideoWithAudio(
                        videoInitFile = initSegmentFile!!,
                        videoSegmentFiles = effectiveVideoSegs,
                        audioInputFile = null,
                        outputMp4 = muxedFile,
                        workDir = workDir,
                        includeEmbeddedAudio = false
                    )
                    preferSegmentedTsPath -> remuxSegmentedTsVideoWithAudio(
                        segmentFiles = tsMuxUnits,
                        audioInputFile = null,
                        outputMp4 = muxedFile,
                        workDir = workDir,
                        includeEmbeddedAudio = false
                    )
                    initSegmentFile == null && effectiveVideoSegs.size > 1 -> {
                        val combinedFallback = tryRemuxWithMediaMuxer(
                            inputFile = ensureCombinedRaw(),
                            outputFile = muxedFile,
                            audioOnly = false,
                            audioInputFile = null
                        )
                        if (combinedFallback.success && combinedFallback.videoSamples > 0) {
                            combinedFallback
                        } else {
                            muxedFile.delete()
                            remuxSegmentedTsVideoWithAudio(
                                segmentFiles = effectiveVideoSegs,
                                audioInputFile = null,
                                outputMp4 = muxedFile,
                                workDir = workDir,
                                includeEmbeddedAudio = false
                            )
                        }
                    }
                    else -> tryRemuxWithMediaMuxer(
                        inputFile = ensureCombinedRaw(),
                        outputFile = muxedFile,
                        audioOnly = false,
                        audioInputFile = null
                    )
                }
            }
        } else if (!result.success) {
            if (isMultiSegFmp4AudioOnly) {
                if (rebuildSegmentedAudioToM4a(initSegmentFile!!, segmentFiles, muxedFile, workDir, onProgress) ||
                    transcodeSegmentedAudioToAacM4a(initSegmentFile, segmentFiles, muxedFile, workDir, onProgress)
                ) {
                    result = RemuxResult(true, 0, 1)
                }
            }
            if (!result.success || !muxedFile.exists() || muxedFile.length() == 0L) {
                muxedFile.delete()
                result = tryRemuxWithMediaMuxer(
                    inputFile = ensureCombinedRaw(),
                    outputFile = muxedFile,
                    audioOnly = true,
                    audioInputFile = null,
                    onProgress = { p ->
                        onProgress?.invoke(if (isMultiSegFmp4AudioOnly) p else 0.25f + 0.75f * p)
                    }
                )
            }
            if (!result.success || !muxedFile.exists() || muxedFile.length() == 0L) {
                muxedFile.delete()
                if (transcodeAudioFileToAacM4a(ensureCombinedRaw(), muxedFile)) {
                    result = RemuxResult(true, 0, 1)
                }
            }
        }
        groupTempFiles.forEach { it.delete() }
        if (result.success && muxedFile.exists() && muxedFile.length() > 0L) {
            combinedRaw.delete()
            combinedAudioRaw?.delete()
            if (targetExt.equals("mp4", ignoreCase = true) &&
                ((usedMedia3Primary && looksLikeMp4File(muxedFile) && hasValidLargeMp4Container(muxedFile)) ||
                    hasPlayableMediaTrack(muxedFile, targetExt))
            ) {
                segmentFiles.forEach { it.delete() }
                audioSegmentFiles.forEach { it.delete() }
                initSegmentFile?.delete()
                audioInitSegmentFile?.delete()
                directAudioFile?.delete()
                recoveredFiles.forEach { it.delete() }
                moveMoovToFrontFastStart(
                    mp4File = muxedFile,
                    workDir = workDir,
                    videoIntendedPtsUs = result.videoIntendedPtsUs,
                    forceRepairCtts = result.forceRepairCtts
                )
            }
            onProgress?.invoke(1f)
            return muxedFile to targetExt
        }
        onProgress?.invoke(1f)

        // Fallback: preserve actual container extension so MPEG-TS streams are never mislabeled as .mp4
        muxedFile.delete()
        combinedAudioRaw?.delete()
        val rawFallback = ensureCombinedRaw()
        val fallbackExt = if (wantAudioOnly) {
            if (looksLikeMp3File(rawFallback)) "mp3" else "aac"
        } else {
            when {
                looksLikeMpegTsFile(rawFallback) -> "ts"
                looksLikeWebmFile(rawFallback) -> "webm"
                else -> "mp4"
            }
        }
        val fallbackFile = File(workDir, "output_fallback.$fallbackExt")
        if (!rawFallback.renameTo(fallbackFile)) {
            rawFallback.copyTo(fallbackFile, overwrite = true)
            rawFallback.delete()
        }
        return fallbackFile to fallbackExt
    }

    fun mergeDirectVideoAndAudio(
        videoFile: File,
        audioFile: File,
        workDir: File,
        onProgress: ((Float) -> Unit)? = null
    ): Pair<File, String> {
        val isWebmVideo = isWebmVideoFile(videoFile)
        if (isWebmVideo && isWebmAudioFile(audioFile)) {
            val webmOut = File(workDir, "output_muxed.webm")
            val webmRes = tryRemuxWithMediaMuxer(
                inputFile = videoFile,
                outputFile = webmOut,
                audioOnly = false,
                audioInputFile = audioFile,
                outputFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM,
                onProgress = onProgress
            )
            if (webmRes.success && webmRes.audioSamples > 0 && webmOut.exists() && webmOut.length() > 0L) {
                onProgress?.invoke(1f)
                return webmOut to "webm"
            }
            webmOut.delete()
        }

        val muxedFile = File(workDir, "output_muxed.mp4")
        val m3Direct = Media3Remuxer.remuxSingleFileToMp4(
            inputFile = videoFile,
            outputFile = muxedFile,
            audioOnly = false,
            separateAudioFile = audioFile,
            onProgress = onProgress
        )
        if (m3Direct.success && m3Direct.videoSamples > 0 && m3Direct.audioSamples > 0 &&
            muxedFile.exists() && muxedFile.length() > 0L
        ) {
            moveMoovToFrontFastStart(mp4File = muxedFile, workDir = workDir)
            onProgress?.invoke(1f)
            return muxedFile to "mp4"
        }
        muxedFile.delete()

        var result = tryRemuxWithMediaMuxer(
            inputFile = videoFile,
            outputFile = muxedFile,
            audioOnly = false,
            audioInputFile = audioFile,
            onProgress = onProgress
        )
        if (!result.success || result.audioSamples == 0) {
            val transcodedAudio = File(workDir, "transcoded_direct_audio.m4a")
            if (transcodeAudioFileToAacM4a(audioFile, transcodedAudio)) {
                muxedFile.delete()
                val m3Retry = Media3Remuxer.remuxSingleFileToMp4(
                    inputFile = videoFile,
                    outputFile = muxedFile,
                    audioOnly = false,
                    separateAudioFile = transcodedAudio,
                    onProgress = onProgress
                )
                if (m3Retry.success && m3Retry.videoSamples > 0 && m3Retry.audioSamples > 0) {
                    result = RemuxResult(true, m3Retry.videoSamples, m3Retry.audioSamples)
                } else {
                    muxedFile.delete()
                    result = tryRemuxWithMediaMuxer(
                        inputFile = videoFile,
                        outputFile = muxedFile,
                        audioOnly = false,
                        audioInputFile = transcodedAudio,
                        onProgress = onProgress
                    )
                }
                transcodedAudio.delete()
            }
        }
        return if (result.success && muxedFile.exists() && muxedFile.length() > 0L) {
            moveMoovToFrontFastStart(
                mp4File = muxedFile,
                workDir = workDir,
                videoIntendedPtsUs = result.videoIntendedPtsUs,
                forceRepairCtts = result.forceRepairCtts
            )
            onProgress?.invoke(1f)
            muxedFile to "mp4"
        } else {
            onProgress?.invoke(1f)
            muxedFile.delete()
            videoFile to videoFile.extension.ifBlank { "mp4" }
        }
    }

    private fun isWebmVideoFile(file: File): Boolean {
        val ext = MediaExtractor()
        return try {
            ext.setDataSource(file.absolutePath)
            for (i in 0 until ext.trackCount) {
                val mime = ext.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (mime.contains("vp8") || mime.contains("vp9")) return true
            }
            false
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { ext.release() }
        }
    }

    private fun isWebmAudioFile(file: File): Boolean {
        val ext = MediaExtractor()
        return try {
            ext.setDataSource(file.absolutePath)
            for (i in 0 until ext.trackCount) {
                val mime = ext.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (mime.contains("opus") || mime.contains("vorbis")) return true
            }
            false
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { ext.release() }
        }
    }

    private fun fileHasAudioTrack(file: File): Boolean {
        if (!file.exists() || file.length() < 128L) return false
        val ext = MediaExtractor()
        return try {
            ext.setDataSource(file.absolutePath)
            for (i in 0 until ext.trackCount) {
                val mime = ext.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) return true
            }
            false
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { ext.release() }
        }
    }

    /**
     * Checks whether an AAC audio track carries ADTS-framed samples (typical in MPEG-TS),
     * synthesizes AudioSpecificConfig (csd-0) if missing, and strips KEY_IS_ADTS for MediaMuxer MP4 output.
     */
    private fun inspectAndSanitizeAudioFormat(
        sourceFile: File,
        trackIndex: Int,
        origFormat: MediaFormat
    ): TrackFormatSetup {
        val mime = origFormat.getString(MediaFormat.KEY_MIME).orEmpty()
        if (mime != MediaFormat.MIMETYPE_AUDIO_AAC) {
            return TrackFormatSetup(origFormat, stripAdtsHeader = false)
        }
        val hasAdtsFlag = origFormat.containsKey(MediaFormat.KEY_IS_ADTS) &&
            origFormat.getInteger(MediaFormat.KEY_IS_ADTS) != 0
        val hasCsd0 = origFormat.containsKey("csd-0")
        if (hasCsd0 && !hasAdtsFlag) {
            return TrackFormatSetup(origFormat, stripAdtsHeader = false)
        }

        var sampleStartsWithAdts = false
        var synthesizedCsd0: ByteArray? = null
        if (!hasCsd0) {
            val peekExt = MediaExtractor()
            try {
                peekExt.setDataSource(sourceFile.absolutePath)
                if (trackIndex in 0 until peekExt.trackCount) {
                    peekExt.selectTrack(trackIndex)
                    val peekBuf = ByteBuffer.allocate(8192)
                    val sz = peekExt.readSampleData(peekBuf, 0)
                    if (sz >= 7) {
                        val b0 = peekBuf.get(0).toInt() and 0xFF
                        val b1 = peekBuf.get(1).toInt() and 0xFF
                        if (b0 == 0xFF && (b1 and 0xF6) == 0xF0) {
                            sampleStartsWithAdts = true
                            val b2 = peekBuf.get(2).toInt() and 0xFF
                            val b3 = peekBuf.get(3).toInt() and 0xFF
                            val aot = ((b2 ushr 6) and 0x03) + 1
                            val freqIdx = (b2 ushr 2) and 0x0F
                            val chanCfg = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
                            synthesizedCsd0 = byteArrayOf(
                                ((aot shl 3) or (freqIdx ushr 1)).toByte(),
                                (((freqIdx and 0x01) shl 7) or (chanCfg shl 3)).toByte()
                            )
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { peekExt.release() }
            }
        }

        val stripAdts = hasAdtsFlag || sampleStartsWithAdts
        if (!stripAdts && hasCsd0) {
            return TrackFormatSetup(origFormat, stripAdtsHeader = false)
        }

        val sampleRate = if (origFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            origFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 44100
        val channels = if (origFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            origFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else 2

        val clean = MediaFormat.createAudioFormat(mime, sampleRate, channels)
        when {
            hasCsd0 -> origFormat.getByteBuffer("csd-0")?.let { clean.setByteBuffer("csd-0", it) }
            synthesizedCsd0 != null -> clean.setByteBuffer("csd-0", ByteBuffer.wrap(synthesizedCsd0))
            else -> {
                val freqIdx = when (sampleRate) {
                    96000 -> 0
                    88200 -> 1
                    64000 -> 2
                    48000 -> 3
                    44100 -> 4
                    32000 -> 5
                    24000 -> 6
                    22050 -> 7
                    16000 -> 8
                    12000 -> 9
                    11025 -> 10
                    8000 -> 11
                    else -> 4
                }
                val chanCfg = channels.coerceIn(1, 7)
                val aot = 2 // AAC-LC
                val asc = byteArrayOf(
                    ((aot shl 3) or (freqIdx ushr 1)).toByte(),
                    (((freqIdx and 0x01) shl 7) or (chanCfg shl 3)).toByte()
                )
                clean.setByteBuffer("csd-0", ByteBuffer.wrap(asc))
            }
        }
        if (origFormat.containsKey(MediaFormat.KEY_AAC_PROFILE)) {
            clean.setInteger(MediaFormat.KEY_AAC_PROFILE, origFormat.getInteger(MediaFormat.KEY_AAC_PROFILE))
        }
        if (origFormat.containsKey(MediaFormat.KEY_BIT_RATE)) {
            clean.setInteger(MediaFormat.KEY_BIT_RATE, origFormat.getInteger(MediaFormat.KEY_BIT_RATE))
        }
        return TrackFormatSetup(clean, stripAdtsHeader = stripAdts)
    }

    private fun adtsHeaderLengthIfPresent(buf: ByteBuffer, sampleSize: Int): Int {
        if (sampleSize < 7) return 0
        val b0 = buf.get(0).toInt() and 0xFF
        val b1 = buf.get(1).toInt() and 0xFF
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return 0
        val b3 = buf.get(3).toInt() and 0xFF
        val b4 = buf.get(4).toInt() and 0xFF
        val b5 = buf.get(5).toInt() and 0xFF
        val frameLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
        if (frameLen != sampleSize) return 0
        val protectionAbsent = b1 and 0x01
        val headerLen = if (protectionAbsent == 1) 7 else 9
        return if (sampleSize > headerLen) headerLen else 0
    }

    private fun remuxSegmentedFmp4VideoWithAudio(
        videoInitFile: File,
        videoSegmentFiles: List<File>,
        audioInputFile: File?,
        outputMp4: File,
        workDir: File,
        includeEmbeddedAudio: Boolean = true,
        onProgress: ((Float) -> Unit)? = null
    ): RemuxResult {
        if (!videoInitFile.exists() || videoSegmentFiles.isEmpty()) return RemuxResult(false, 0, 0)
        var muxer: MediaMuxer? = null
        var audioExt: MediaExtractor? = null
        val tempSeg = File(workDir, "tmp_seg_vid.mp4")
        var videoSamples = 0
        var audioSamples = 0
        return try {
            val initBytes = videoInitFile.readBytes()
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var muxAudioTrack = -1
            var audioStripAdts = false
            var audioSrcTrack = -1
            if (audioInputFile != null && audioInputFile.exists() && audioInputFile.length() > 0L) {
                val cand = MediaExtractor()
                try {
                    cand.setDataSource(audioInputFile.absolutePath)
                    for (i in 0 until cand.trackCount) {
                        val fmt = cand.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            val setup = inspectAndSanitizeAudioFormat(audioInputFile, i, fmt)
                            val trackIdx = addTrackWithSanitizedFallback(muxer, setup.format)
                            if (trackIdx >= 0) {
                                muxAudioTrack = trackIdx
                                audioStripAdts = setup.stripAdtsHeader
                                audioSrcTrack = i
                                cand.selectTrack(i)
                                audioExt = cand
                                break
                            }
                        }
                    }
                    if (audioExt == null) cand.release()
                } catch (_: Throwable) {
                    runCatching { cand.release() }
                }
            }

            var muxVideoTrack = -1
            var muxStarted = false
            var maxInputSize = 4 * 1024 * 1024
            var buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()
            val intendedVideoPts = Mp4FormatAndTimingHelper.LongArrayBuilder()

            var maxVideoPts = Long.MIN_VALUE
            var lastWrittenVideoPts = -1L
            var forceMonotonicVideo = false
            var videoFrameDeltaUs = 33_333L
            var videoSegOffset = 0L
            var videoInitializedOffset = false

            var lastAudioPts = -1L
            var embAudioSegOffset = 0L
            var embAudioInitOffset = false
            var embAudioStripAdts = false
            val separateAudioMinPts = if (audioExt != null) peekStreamPtsWindow(audioInputFile!!, 12)?.minAudioPtsUs else null
            var separateAudioShiftUs = 0L
            var audioMore = audioExt != null && muxAudioTrack >= 0 && audioExt.sampleTrackIndex >= 0

            val segCopyBuf = ByteArray(128 * 1024)
            val totalVideoSegs = videoSegmentFiles.size.coerceAtLeast(1)
            var lastSegReportMs = 0L
            for ((segIdx, seg) in videoSegmentFiles.withIndex()) {
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastSegReportMs >= 250L || segIdx == totalVideoSegs - 1) {
                        lastSegReportMs = now
                        onProgress(((segIdx + 1).toFloat() / totalVideoSegs).coerceIn(0f, 1f))
                    }
                }
                if (!seg.exists() || seg.length() == 0L) continue
                val vExt = MediaExtractor()
                try {
                    FileOutputStream(tempSeg).use { out ->
                        out.write(initBytes)
                        seg.inputStream().use { inp ->
                            while (true) {
                                val r = inp.read(segCopyBuf)
                                if (r <= 0) break
                                out.write(segCopyBuf, 0, r)
                            }
                        }
                    }
                    vExt.setDataSource(tempSeg.absolutePath)
                    var vSrcIdx = -1
                    var embAudioSrcIdx = -1
                    for (i in 0 until vExt.trackCount) {
                        val fmt = vExt.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("video/") && vSrcIdx < 0) {
                            if (!muxStarted) {
                                val sanitizedVideoFmt = Mp4FormatAndTimingHelper.inspectAndSanitizeVideoFormat(fmt)
                                muxVideoTrack = addTrackWithSanitizedFallback(muxer, sanitizedVideoFmt)
                                if (muxVideoTrack < 0) return RemuxResult(false, 0, 0)
                                if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                                    val fps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
                                        ?: fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
                                    if (fps in 10f..120f) {
                                        videoFrameDeltaUs = (1_000_000f / fps).toLong().coerceIn(8_000L, 100_000L)
                                    }
                                }
                                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                    maxInputSize = maxOf(maxInputSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                                    if (buffer.capacity() < maxInputSize) {
                                        buffer = ByteBuffer.allocate(maxInputSize)
                                    }
                                }
                            }
                            vSrcIdx = i
                            vExt.selectTrack(i)
                        } else if (includeEmbeddedAudio && audioExt == null && mime.startsWith("audio/") && embAudioSrcIdx < 0) {
                            if (!muxStarted) {
                                val setup = inspectAndSanitizeAudioFormat(tempSeg, i, fmt)
                                val tIdx = addTrackWithSanitizedFallback(muxer, setup.format)
                                if (tIdx >= 0) {
                                    muxAudioTrack = tIdx
                                    embAudioStripAdts = setup.stripAdtsHeader
                                    embAudioSrcIdx = i
                                    vExt.selectTrack(i)
                                }
                            } else if (muxAudioTrack >= 0) {
                                embAudioSrcIdx = i
                                vExt.selectTrack(i)
                            }
                        }
                    }
                    if (!muxStarted && muxVideoTrack >= 0) {
                        muxer.start()
                        muxStarted = true
                    }
                    if (vSrcIdx < 0 || !muxStarted) continue

                    val segWindow = peekStreamPtsWindow(tempSeg, maxSamplesPerTrack = 16)
                    if (!videoInitializedOffset) {
                        val vMin = segWindow?.minVideoPtsUs ?: maxOf(0L, vExt.sampleTime)
                        val aMin = separateAudioMinPts ?: segWindow?.minAudioPtsUs
                        val (vShift, aShift) = Mp4FormatAndTimingHelper.computeInitialTrackShifts(vMin, aMin)
                        videoSegOffset = vShift
                        embAudioSegOffset = aShift
                        separateAudioShiftUs = aShift
                        videoInitializedOffset = true
                        if (embAudioSrcIdx >= 0) embAudioInitOffset = true
                    } else {
                        val vSegMin = segWindow?.minVideoPtsUs
                        val aSegMin = segWindow?.minAudioPtsUs
                        val candV = vSegMin?.let { it + videoSegOffset }
                        val candA = aSegMin?.let { it + embAudioSegOffset }
                        val vJump = candV != null && maxVideoPts != Long.MIN_VALUE &&
                            (candV + 1_500_000L < maxVideoPts || candV > maxVideoPts + 15_000_000L)
                        val aJump = candA != null && lastAudioPts >= 0L &&
                            (candA + 200_000L < lastAudioPts || candA > lastAudioPts + 15_000_000L)
                        if (embAudioSrcIdx >= 0 && vSegMin != null && aSegMin != null && kotlin.math.abs(vSegMin - aSegMin) <= 2_000_000L) {
                            if (vJump || aJump) {
                                val anchor = maxOf(
                                    if (maxVideoPts != Long.MIN_VALUE) maxVideoPts + videoFrameDeltaUs else 250_000L,
                                    if (lastAudioPts >= 0L) lastAudioPts + 21_333L else 250_000L
                                )
                                val sharedShift = anchor - minOf(vSegMin, aSegMin)
                                videoSegOffset = sharedShift
                                embAudioSegOffset = sharedShift
                            }
                        } else {
                            if (vJump && vSegMin != null) {
                                videoSegOffset = (maxVideoPts + videoFrameDeltaUs) - vSegMin
                            }
                            if (aJump && aSegMin != null) {
                                embAudioSegOffset = (lastAudioPts + 21_333L) - aSegMin
                            }
                        }
                    }

                    var segEndVideoPts = maxVideoPts
                    var segEndEmbAudioPts = lastAudioPts

                    while (vExt.sampleTrackIndex >= 0) {
                        val curTrack = vExt.sampleTrackIndex
                        val rawTime = maxOf(0L, vExt.sampleTime)

                        if (curTrack == embAudioSrcIdx && muxAudioTrack >= 0) {
                            buffer.clear()
                            val aSz = readSampleSafe(vExt, buffer) { newBuf -> buffer = newBuf }
                            if (aSz < 0) break
                            if (aSz > 0) {
                                val headerSkip = if (embAudioStripAdts) adtsHeaderLengthIfPresent(buffer, aSz) else 0
                                val finalASz = aSz - headerSkip
                                if (finalASz > 0) {
                                    var writeAPts = maxOf(0L, rawTime + embAudioSegOffset)
                                    if (writeAPts <= lastAudioPts) writeAPts = lastAudioPts + 21_333L
                                    lastAudioPts = writeAPts
                                    if (writeAPts > segEndEmbAudioPts) segEndEmbAudioPts = writeAPts
                                    buffer.position(headerSkip)
                                    buffer.limit(aSz)
                                    bufferInfo.offset = headerSkip
                                    bufferInfo.size = finalASz
                                    bufferInfo.presentationTimeUs = writeAPts
                                    bufferInfo.flags = 0
                                    runCatching {
                                        muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                                        audioSamples++
                                    }
                                }
                            }
                            if (!vExt.advance()) break
                            continue
                        }

                        val vPts = maxOf(0L, rawTime + videoSegOffset)

                        // Interleave separate audio samples up to current video PTS
                        while (audioMore && audioExt != null) {
                            val aPtsRaw = maxOf(0L, audioExt.sampleTime + separateAudioShiftUs)
                            if (aPtsRaw > vPts) break
                            buffer.clear()
                            val aSz = readSampleSafe(audioExt, buffer) { newBuf -> buffer = newBuf }
                            if (aSz < 0) {
                                audioMore = false
                                break
                            }
                            if (aSz > 0) {
                                val headerSkip = if (audioStripAdts) adtsHeaderLengthIfPresent(buffer, aSz) else 0
                                val finalASz = aSz - headerSkip
                                if (finalASz > 0) {
                                    var writeAPts = aPtsRaw
                                    if (writeAPts <= lastAudioPts) writeAPts = lastAudioPts + 21_333L
                                    lastAudioPts = writeAPts
                                    buffer.position(headerSkip)
                                    buffer.limit(aSz)
                                    bufferInfo.offset = headerSkip
                                    bufferInfo.size = finalASz
                                    bufferInfo.presentationTimeUs = writeAPts
                                    bufferInfo.flags = 0
                                    runCatching {
                                        muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                                        audioSamples++
                                    }
                                }
                            }
                            audioMore = audioExt.advance() && audioExt.sampleTrackIndex >= 0
                        }

                        buffer.clear()
                        val vSz = readSampleSafe(vExt, buffer) { newBuf -> buffer = newBuf }
                        if (vSz < 0) break
                        if (vSz > 0) {
                            val sampleIntendedPts = vPts
                            var writeVPts = vPts
                            if (forceMonotonicVideo && writeVPts <= lastWrittenVideoPts) {
                                writeVPts = lastWrittenVideoPts + 1L
                            } else if (writeVPts == lastWrittenVideoPts) {
                                writeVPts = lastWrittenVideoPts + 1L
                            }
                            @Suppress("DEPRECATION")
                            val rawFlags = vExt.sampleFlags
                            bufferInfo.offset = 0
                            bufferInfo.size = vSz
                            bufferInfo.presentationTimeUs = writeVPts
                            bufferInfo.flags = rawFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                            val writtenOk = try {
                                muxer.writeSampleData(muxVideoTrack, buffer, bufferInfo)
                                true
                            } catch (_: Throwable) {
                                if (!forceMonotonicVideo && writeVPts <= lastWrittenVideoPts) {
                                    forceMonotonicVideo = true
                                    writeVPts = lastWrittenVideoPts + 1L
                                    bufferInfo.presentationTimeUs = writeVPts
                                    runCatching {
                                        muxer.writeSampleData(muxVideoTrack, buffer, bufferInfo)
                                    }.isSuccess
                                } else false
                            }
                            if (writtenOk) {
                                intendedVideoPts.append(sampleIntendedPts)
                                videoSamples++
                                val prevWritten = lastWrittenVideoPts
                                lastWrittenVideoPts = writeVPts
                                if (prevWritten >= 0L) {
                                    val delta = writeVPts - prevWritten
                                    if (delta in 12_000L..85_000L) {
                                        videoFrameDeltaUs = delta
                                    }
                                }
                                if (writeVPts > maxVideoPts) maxVideoPts = writeVPts
                                if (writeVPts > segEndVideoPts) segEndVideoPts = writeVPts
                            }
                        }
                        if (!vExt.advance()) break
                    }
                    if (segEndVideoPts > maxVideoPts) maxVideoPts = segEndVideoPts
                    if (segEndEmbAudioPts > lastAudioPts) lastAudioPts = segEndEmbAudioPts
                } catch (_: Throwable) {
                    // Skip corrupt or truncated segment without aborting the entire video
                } finally {
                    runCatching { vExt.release() }
                }
            }

            // Flush any trailing separate audio samples
            while (muxStarted && audioMore && audioExt != null && muxAudioTrack >= 0) {
                buffer.clear()
                val aSz = readSampleSafe(audioExt, buffer) { newBuf -> buffer = newBuf }
                if (aSz < 0) break
                if (aSz > 0) {
                    val headerSkip = if (audioStripAdts) adtsHeaderLengthIfPresent(buffer, aSz) else 0
                    val finalASz = aSz - headerSkip
                    if (finalASz > 0) {
                        var writeAPts = maxOf(0L, audioExt.sampleTime + separateAudioShiftUs)
                        if (writeAPts <= lastAudioPts) writeAPts = lastAudioPts + 21_333L
                        lastAudioPts = writeAPts
                        buffer.position(headerSkip)
                        buffer.limit(aSz)
                        bufferInfo.offset = headerSkip
                        bufferInfo.size = finalASz
                        bufferInfo.presentationTimeUs = writeAPts
                        bufferInfo.flags = 0
                        runCatching {
                            muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                            audioSamples++
                        }
                    }
                }
                audioMore = audioExt.advance() && audioExt.sampleTrackIndex >= 0
            }

            if (muxStarted && videoSamples > 0) {
                muxer.stop()
                RemuxResult(
                    success = true,
                    videoSamples = videoSamples,
                    audioSamples = audioSamples,
                    videoIntendedPtsUs = intendedVideoPts.toArray(),
                    forceRepairCtts = forceMonotonicVideo
                )
            } else {
                RemuxResult(false, videoSamples, audioSamples)
            }
        } catch (_: Throwable) {
            RemuxResult(false, videoSamples, audioSamples)
        } finally {
            tempSeg.delete()
            runCatching { muxer?.release() }
            runCatching { audioExt?.release() }
        }
    }

    private fun remuxSegmentedTsVideoWithAudio(
        segmentFiles: List<File>,
        audioInputFile: File?,
        outputMp4: File,
        workDir: File,
        includeEmbeddedAudio: Boolean = true,
        onProgress: ((Float) -> Unit)? = null
    ): RemuxResult {
        if (segmentFiles.isEmpty()) return RemuxResult(false, 0, 0)
        var muxer: MediaMuxer? = null
        var audioExt: MediaExtractor? = null
        val tempSeg = File(workDir, "tmp_seg_ts.ts")
        var videoSamples = 0
        var audioSamples = 0
        return try {
            muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var muxAudioTrack = -1
            var audioStripAdts = false
            if (audioInputFile != null && audioInputFile.exists() && audioInputFile.length() > 0L) {
                val cand = MediaExtractor()
                try {
                    cand.setDataSource(audioInputFile.absolutePath)
                    for (i in 0 until cand.trackCount) {
                        val fmt = cand.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            val setup = inspectAndSanitizeAudioFormat(audioInputFile, i, fmt)
                            val trackIdx = addTrackWithSanitizedFallback(muxer, setup.format)
                            if (trackIdx >= 0) {
                                muxAudioTrack = trackIdx
                                audioStripAdts = setup.stripAdtsHeader
                                cand.selectTrack(i)
                                audioExt = cand
                                break
                            }
                        }
                    }
                    if (audioExt == null) cand.release()
                } catch (_: Throwable) {
                    runCatching { cand.release() }
                }
            }

            var muxVideoTrack = -1
            var muxStarted = false
            var maxInputSize = 4 * 1024 * 1024
            var buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()
            val intendedVideoPts = Mp4FormatAndTimingHelper.LongArrayBuilder()

            var maxVideoPts = Long.MIN_VALUE
            var lastWrittenVideoPts = -1L
            var forceMonotonicVideo = false
            var videoFrameDeltaUs = 33_333L
            var videoSegOffset = 0L
            var videoInitializedOffset = false

            var lastAudioPts = -1L
            var embAudioSegOffset = 0L
            var embAudioInitOffset = false
            var embAudioStripAdts = false
            val separateAudioMinPts = if (audioExt != null) peekStreamPtsWindow(audioInputFile!!, 12)?.minAudioPtsUs else null
            var separateAudioShiftUs = 0L
            var audioMore = audioExt != null && muxAudioTrack >= 0 && audioExt.sampleTrackIndex >= 0

            val headBuf = ByteArray(64 * 1024)
            val copyBuf = ByteArray(128 * 1024)
            val totalVideoSegs = segmentFiles.size.coerceAtLeast(1)
            var lastSegReportMs = 0L
            for ((segIdx, seg) in segmentFiles.withIndex()) {
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastSegReportMs >= 250L || segIdx == totalVideoSegs - 1) {
                        lastSegReportMs = now
                        onProgress(((segIdx + 1).toFloat() / totalVideoSegs).coerceIn(0f, 1f))
                    }
                }
                if (!seg.exists() || seg.length() < 188L) continue
                val vExt = MediaExtractor()
                try {
                    val syncOff = seg.inputStream().use { inp ->
                        val r = inp.read(headBuf)
                        if (r > 0) findMpegTsSyncOffset(headBuf, r) else -1
                    }
                    if (syncOff < 0) continue
                    val segPath = if (syncOff == 0) {
                        seg.absolutePath
                    } else {
                        seg.inputStream().use { inp ->
                            var skipRem = syncOff.toLong()
                            while (skipRem > 0L) {
                                val skipped = inp.skip(skipRem)
                                if (skipped <= 0L) break
                                skipRem -= skipped
                            }
                            FileOutputStream(tempSeg).use { out ->
                                while (true) {
                                    val r = inp.read(copyBuf)
                                    if (r <= 0) break
                                    out.write(copyBuf, 0, r)
                                }
                            }
                        }
                        tempSeg.absolutePath
                    }
                    val segFileRef = File(segPath)
                    vExt.setDataSource(segPath)
                    var vSrcIdx = -1
                    var embAudioSrcIdx = -1
                    for (i in 0 until vExt.trackCount) {
                        val fmt = vExt.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("video/") && vSrcIdx < 0) {
                            if (!muxStarted) {
                                val sanitizedVideoFmt = Mp4FormatAndTimingHelper.inspectAndSanitizeVideoFormat(fmt)
                                muxVideoTrack = addTrackWithSanitizedFallback(muxer, sanitizedVideoFmt)
                                if (muxVideoTrack < 0) return RemuxResult(false, 0, 0)
                                if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                                    val fps = runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
                                        ?: fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
                                    if (fps in 10f..120f) {
                                        videoFrameDeltaUs = (1_000_000f / fps).toLong().coerceIn(8_000L, 100_000L)
                                    }
                                }
                                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                    maxInputSize = maxOf(maxInputSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                                    if (buffer.capacity() < maxInputSize) {
                                        buffer = ByteBuffer.allocate(maxInputSize)
                                    }
                                }
                            }
                            vSrcIdx = i
                            vExt.selectTrack(i)
                        } else if (includeEmbeddedAudio && audioExt == null && mime.startsWith("audio/") && embAudioSrcIdx < 0) {
                            if (!muxStarted) {
                                val setup = inspectAndSanitizeAudioFormat(segFileRef, i, fmt)
                                val tIdx = addTrackWithSanitizedFallback(muxer, setup.format)
                                if (tIdx >= 0) {
                                    muxAudioTrack = tIdx
                                    embAudioStripAdts = setup.stripAdtsHeader
                                    embAudioSrcIdx = i
                                    vExt.selectTrack(i)
                                }
                            } else if (muxAudioTrack >= 0) {
                                embAudioSrcIdx = i
                                vExt.selectTrack(i)
                            }
                        }
                    }
                    if (!muxStarted && muxVideoTrack >= 0) {
                        muxer.start()
                        muxStarted = true
                    }
                    if (vSrcIdx < 0 || !muxStarted) continue

                    val segWindow = peekStreamPtsWindow(segFileRef, maxSamplesPerTrack = 18)
                    if (!videoInitializedOffset) {
                        val vMin = segWindow?.minVideoPtsUs ?: maxOf(0L, vExt.sampleTime)
                        val aMin = separateAudioMinPts ?: segWindow?.minAudioPtsUs
                        val (vShift, aShift) = Mp4FormatAndTimingHelper.computeInitialTrackShifts(vMin, aMin)
                        videoSegOffset = vShift
                        embAudioSegOffset = aShift
                        separateAudioShiftUs = aShift
                        videoInitializedOffset = true
                        if (embAudioSrcIdx >= 0) embAudioInitOffset = true
                    } else {
                        val vSegMin = segWindow?.minVideoPtsUs
                        val aSegMin = segWindow?.minAudioPtsUs
                        val candV = vSegMin?.let { it + videoSegOffset }
                        val candA = aSegMin?.let { it + embAudioSegOffset }
                        val vJump = candV != null && maxVideoPts != Long.MIN_VALUE &&
                            (candV + 1_500_000L < maxVideoPts || candV > maxVideoPts + 15_000_000L)
                        val aJump = candA != null && lastAudioPts >= 0L &&
                            (candA + 200_000L < lastAudioPts || candA > lastAudioPts + 15_000_000L)
                        if (embAudioSrcIdx >= 0 && vSegMin != null && aSegMin != null && kotlin.math.abs(vSegMin - aSegMin) <= 2_000_000L) {
                            if (vJump || aJump) {
                                val anchor = maxOf(
                                    if (maxVideoPts != Long.MIN_VALUE) maxVideoPts + videoFrameDeltaUs else 250_000L,
                                    if (lastAudioPts >= 0L) lastAudioPts + 21_333L else 250_000L
                                )
                                val sharedShift = anchor - minOf(vSegMin, aSegMin)
                                videoSegOffset = sharedShift
                                embAudioSegOffset = sharedShift
                            }
                        } else {
                            if (vJump && vSegMin != null) {
                                videoSegOffset = (maxVideoPts + videoFrameDeltaUs) - vSegMin
                            }
                            if (aJump && aSegMin != null) {
                                embAudioSegOffset = (lastAudioPts + 21_333L) - aSegMin
                            }
                        }
                    }

                    var segEndVideoPts = maxVideoPts
                    var segEndEmbAudioPts = lastAudioPts

                    while (vExt.sampleTrackIndex >= 0) {
                        val curTrack = vExt.sampleTrackIndex
                        val rawTime = maxOf(0L, vExt.sampleTime)

                        if (curTrack == embAudioSrcIdx && muxAudioTrack >= 0) {
                            buffer.clear()
                            val aSz = readSampleSafe(vExt, buffer) { newBuf -> buffer = newBuf }
                            if (aSz < 0) break
                            if (aSz > 0) {
                                val headerSkip = if (embAudioStripAdts) adtsHeaderLengthIfPresent(buffer, aSz) else 0
                                val finalASz = aSz - headerSkip
                                if (finalASz > 0) {
                                    var writeAPts = maxOf(0L, rawTime + embAudioSegOffset)
                                    if (writeAPts <= lastAudioPts) writeAPts = lastAudioPts + 21_333L
                                    lastAudioPts = writeAPts
                                    if (writeAPts > segEndEmbAudioPts) segEndEmbAudioPts = writeAPts
                                    buffer.position(headerSkip)
                                    buffer.limit(aSz)
                                    bufferInfo.offset = headerSkip
                                    bufferInfo.size = finalASz
                                    bufferInfo.presentationTimeUs = writeAPts
                                    bufferInfo.flags = 0
                                    runCatching {
                                        muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                                        audioSamples++
                                    }
                                }
                            }
                            if (!vExt.advance()) break
                            continue
                        }

                        val vPts = maxOf(0L, rawTime + videoSegOffset)

                        while (audioMore && audioExt != null) {
                            val aPtsRaw = maxOf(0L, audioExt.sampleTime + separateAudioShiftUs)
                            if (aPtsRaw > vPts) break
                            buffer.clear()
                            val aSz = readSampleSafe(audioExt, buffer) { newBuf -> buffer = newBuf }
                            if (aSz < 0) {
                                audioMore = false
                                break
                            }
                            if (aSz > 0) {
                                val headerSkip = if (audioStripAdts) adtsHeaderLengthIfPresent(buffer, aSz) else 0
                                val finalASz = aSz - headerSkip
                                if (finalASz > 0) {
                                    var writeAPts = aPtsRaw
                                    if (writeAPts <= lastAudioPts) writeAPts = lastAudioPts + 21_333L
                                    lastAudioPts = writeAPts
                                    buffer.position(headerSkip)
                                    buffer.limit(aSz)
                                    bufferInfo.offset = headerSkip
                                    bufferInfo.size = finalASz
                                    bufferInfo.presentationTimeUs = writeAPts
                                    bufferInfo.flags = 0
                                    runCatching {
                                        muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                                        audioSamples++
                                    }
                                }
                            }
                            audioMore = audioExt.advance() && audioExt.sampleTrackIndex >= 0
                        }

                        buffer.clear()
                        val vSz = readSampleSafe(vExt, buffer) { newBuf -> buffer = newBuf }
                        if (vSz < 0) break
                        if (vSz > 0) {
                            val sampleIntendedPts = vPts
                            var writeVPts = vPts
                            if (forceMonotonicVideo && writeVPts <= lastWrittenVideoPts) {
                                writeVPts = lastWrittenVideoPts + 1L
                            } else if (writeVPts == lastWrittenVideoPts) {
                                writeVPts = lastWrittenVideoPts + 1L
                            }
                            @Suppress("DEPRECATION")
                            val rawFlags = vExt.sampleFlags
                            bufferInfo.offset = 0
                            bufferInfo.size = vSz
                            bufferInfo.presentationTimeUs = writeVPts
                            bufferInfo.flags = rawFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                            val writtenOk = try {
                                muxer.writeSampleData(muxVideoTrack, buffer, bufferInfo)
                                true
                            } catch (_: Throwable) {
                                if (!forceMonotonicVideo && writeVPts <= lastWrittenVideoPts) {
                                    forceMonotonicVideo = true
                                    writeVPts = lastWrittenVideoPts + 1L
                                    bufferInfo.presentationTimeUs = writeVPts
                                    runCatching {
                                        muxer.writeSampleData(muxVideoTrack, buffer, bufferInfo)
                                    }.isSuccess
                                } else false
                            }
                            if (writtenOk) {
                                intendedVideoPts.append(sampleIntendedPts)
                                videoSamples++
                                val prevWritten = lastWrittenVideoPts
                                lastWrittenVideoPts = writeVPts
                                if (prevWritten >= 0L) {
                                    val delta = writeVPts - prevWritten
                                    if (delta in 12_000L..85_000L) {
                                        videoFrameDeltaUs = delta
                                    }
                                }
                                if (writeVPts > maxVideoPts) maxVideoPts = writeVPts
                                if (writeVPts > segEndVideoPts) segEndVideoPts = writeVPts
                            }
                        }
                        if (!vExt.advance()) break
                    }
                    if (segEndVideoPts > maxVideoPts) maxVideoPts = segEndVideoPts
                    if (segEndEmbAudioPts > lastAudioPts) lastAudioPts = segEndEmbAudioPts
                } catch (_: Throwable) {
                    // Skip corrupt TS segment or discontinuity reset cleanly
                } finally {
                    runCatching { vExt.release() }
                }
            }

            while (muxStarted && audioMore && audioExt != null && muxAudioTrack >= 0) {
                buffer.clear()
                val aSz = readSampleSafe(audioExt, buffer) { newBuf -> buffer = newBuf }
                if (aSz < 0) break
                if (aSz > 0) {
                    val headerSkip = if (audioStripAdts) adtsHeaderLengthIfPresent(buffer, aSz) else 0
                    val finalASz = aSz - headerSkip
                    if (finalASz > 0) {
                        var writeAPts = maxOf(0L, audioExt.sampleTime + separateAudioShiftUs)
                        if (writeAPts <= lastAudioPts) writeAPts = lastAudioPts + 21_333L
                        lastAudioPts = writeAPts
                        buffer.position(headerSkip)
                        buffer.limit(aSz)
                        bufferInfo.offset = headerSkip
                        bufferInfo.size = finalASz
                        bufferInfo.presentationTimeUs = writeAPts
                        bufferInfo.flags = 0
                        runCatching {
                            muxer.writeSampleData(muxAudioTrack, buffer, bufferInfo)
                            audioSamples++
                        }
                    }
                }
                audioMore = audioExt.advance() && audioExt.sampleTrackIndex >= 0
            }

            if (muxStarted && videoSamples > 0) {
                muxer.stop()
                RemuxResult(
                    success = true,
                    videoSamples = videoSamples,
                    audioSamples = audioSamples,
                    videoIntendedPtsUs = intendedVideoPts.toArray(),
                    forceRepairCtts = forceMonotonicVideo
                )
            } else {
                RemuxResult(false, videoSamples, audioSamples)
            }
        } catch (_: Throwable) {
            RemuxResult(false, videoSamples, audioSamples)
        } finally {
            tempSeg.delete()
            runCatching { muxer?.release() }
            runCatching { audioExt?.release() }
        }
    }

    private fun rebuildSegmentedAudioToM4a(
        initFile: File,
        segmentFiles: List<File>,
        outputM4a: File,
        workDir: File,
        onProgress: ((Float) -> Unit)? = null
    ): Boolean {
        if (!initFile.exists() || segmentFiles.isEmpty()) return false
        var muxer: MediaMuxer? = null
        val tempSeg = File(workDir, "tmp_seg_aud.mp4")
        return try {
            val initBytes = initFile.readBytes()
            var muxTrack = -1
            var stripAdts = false
            var maxInputSize = 512 * 1024
            var buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()
            var lastPts = -1L
            var segOffset = 0L
            var initializedOffset = false
            var totalSamples = 0

            val segCopyBuf = ByteArray(128 * 1024)
            val totalSegs = segmentFiles.size.coerceAtLeast(1)
            var lastSegReportMs = 0L
            for ((segIdx, seg) in segmentFiles.withIndex()) {
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastSegReportMs >= 250L || segIdx == totalSegs - 1) {
                        lastSegReportMs = now
                        onProgress(((segIdx + 1).toFloat() / totalSegs).coerceIn(0f, 1f))
                    }
                }
                if (!seg.exists() || seg.length() == 0L) continue
                val ext = MediaExtractor()
                try {
                    FileOutputStream(tempSeg).use { out ->
                        out.write(initBytes)
                        seg.inputStream().use { inp ->
                            while (true) {
                                val r = inp.read(segCopyBuf)
                                if (r <= 0) break
                                out.write(segCopyBuf, 0, r)
                            }
                        }
                    }
                    ext.setDataSource(tempSeg.absolutePath)
                    var selectedIdx = -1
                    for (i in 0 until ext.trackCount) {
                        val fmt = ext.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            if (muxer == null) {
                                val setup = inspectAndSanitizeAudioFormat(tempSeg, i, fmt)
                                stripAdts = setup.stripAdtsHeader
                                muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                                muxTrack = addTrackWithSanitizedFallback(muxer!!, setup.format)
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

                    var segAdjusted = false
                    while (ext.sampleTrackIndex >= 0) {
                        val rawTime = maxOf(0L, ext.sampleTime)
                        if (!initializedOffset) {
                            segOffset = -rawTime
                            initializedOffset = true
                            segAdjusted = true
                        } else if (!segAdjusted) {
                            val candPts = rawTime + segOffset
                            if (candPts + 200_000L < lastPts || candPts > lastPts + 15_000_000L) {
                                segOffset = (lastPts + 21_333L) - rawTime
                            }
                            segAdjusted = true
                        }

                        buffer.clear()
                        val sz = readSampleSafe(ext, buffer) { newBuf -> buffer = newBuf }
                        if (sz < 0) break
                        if (sz > 0 && muxTrack >= 0) {
                            val headerSkip = if (stripAdts) adtsHeaderLengthIfPresent(buffer, sz) else 0
                            val finalSz = sz - headerSkip
                            if (finalSz > 0) {
                                var pts = maxOf(0L, rawTime + segOffset)
                                if (pts <= lastPts) pts = lastPts + 21_333L
                                lastPts = pts
                                buffer.position(headerSkip)
                                buffer.limit(sz)
                                bufferInfo.offset = headerSkip
                                bufferInfo.size = finalSz
                                bufferInfo.presentationTimeUs = pts
                                bufferInfo.flags = 0
                                muxer!!.writeSampleData(muxTrack, buffer, bufferInfo)
                                totalSamples++
                            }
                        }
                        if (!ext.advance()) break
                    }
                } catch (_: Throwable) {
                    // Skip corrupt or truncated audio segment cleanly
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

    private fun transcodeSegmentedAudioToAacM4a(
        initFile: File,
        segmentFiles: List<File>,
        outputM4a: File,
        workDir: File,
        onProgress: ((Float) -> Unit)? = null
    ): Boolean {
        if (!initFile.exists() || segmentFiles.isEmpty()) return false
        val initBytes = initFile.readBytes()
        val tempSeg = File(workDir, "tmp_seg_dec.mp4")
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        return try {
            var decodedChannels = 2
            var outSampleRate = 48000
            var outChannels = 2
            var muxTrack = -1
            var muxStarted = false
            var lastEncPts = -1L
            var totalSamples = 0
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            val pcmQueue = ArrayDeque<Pair<ByteArray, Long>>()
            var decBaseOffset = 0L
            var decOffsetInitialized = false
            var lastDecodedPts = -1L

            fun ensureEncoderConfigured(sampleRate: Int, channels: Int) {
                if (encoder != null) return
                outSampleRate = sampleRate.coerceIn(8000, 48000)
                outChannels = channels.coerceIn(1, 2)
                val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, outSampleRate, outChannels).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
                }
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
                muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            }

            fun drainEncoder(flushEos: Boolean) {
                val enc = encoder ?: return
                val mx = muxer ?: return
                var eosSent = false
                var encodeDone = false
                var guard = 0
                while (!encodeDone && guard < 2000) {
                    guard++
                    if (pcmQueue.isNotEmpty() || (flushEos && !eosSent)) {
                        val encInIdx = enc.dequeueInputBuffer(5_000)
                        if (encInIdx >= 0) {
                            val encInBuf = enc.getInputBuffer(encInIdx)!!
                            encInBuf.clear()
                            if (pcmQueue.isNotEmpty()) {
                                val (chunk, pts) = pcmQueue.first()
                                if (chunk.size <= encInBuf.remaining()) {
                                    pcmQueue.removeFirst()
                                    encInBuf.put(chunk)
                                    enc.queueInputBuffer(encInIdx, 0, chunk.size, pts, 0)
                                } else {
                                    val take = encInBuf.remaining()
                                    encInBuf.put(chunk, 0, take)
                                    val rem = chunk.copyOfRange(take, chunk.size)
                                    pcmQueue.removeFirst()
                                    pcmQueue.addFirst(rem to pts)
                                    enc.queueInputBuffer(encInIdx, 0, take, pts, 0)
                                }
                            } else if (flushEos && !eosSent) {
                                enc.queueInputBuffer(encInIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eosSent = true
                            }
                        }
                    }

                    var drainedAny = false
                    while (true) {
                        val encOutIdx = enc.dequeueOutputBuffer(encInfo, 5_000)
                        if (encOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                        drainedAny = true
                        if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            if (!muxStarted) {
                                muxTrack = mx.addTrack(enc.outputFormat)
                                mx.start()
                                muxStarted = true
                            }
                        } else if (encOutIdx >= 0) {
                            val encOutBuf = enc.getOutputBuffer(encOutIdx)
                            if (encOutBuf != null && encInfo.size > 0 &&
                                (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxStarted
                            ) {
                                encOutBuf.position(encInfo.offset)
                                encOutBuf.limit(encInfo.offset + encInfo.size)
                                var pts = maxOf(0L, encInfo.presentationTimeUs)
                                if (pts <= lastEncPts) pts = lastEncPts + 1L
                                lastEncPts = pts
                                encInfo.presentationTimeUs = pts
                                encInfo.flags = 0
                                mx.writeSampleData(muxTrack, encOutBuf, encInfo)
                                totalSamples++
                            }
                            enc.releaseOutputBuffer(encOutIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encodeDone = true
                                break
                            }
                        }
                    }

                    if (!flushEos && pcmQueue.isEmpty() && !drainedAny) break
                }
            }

            val segCopyBuf = ByteArray(128 * 1024)
            val totalSegs = segmentFiles.size.coerceAtLeast(1)
            var lastSegReportMs = 0L
            for ((segIdx, seg) in segmentFiles.withIndex()) {
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastSegReportMs >= 250L || segIdx == totalSegs - 1) {
                        lastSegReportMs = now
                        onProgress(((segIdx + 1).toFloat() / totalSegs).coerceIn(0f, 1f))
                    }
                }
                if (!seg.exists() || seg.length() == 0L) continue
                val ext = MediaExtractor()
                try {
                    FileOutputStream(tempSeg).use { out ->
                        out.write(initBytes)
                        seg.inputStream().use { inp ->
                            while (true) {
                                val r = inp.read(segCopyBuf)
                                if (r <= 0) break
                                out.write(segCopyBuf, 0, r)
                            }
                        }
                    }
                    ext.setDataSource(tempSeg.absolutePath)
                    var inFmt: MediaFormat? = null
                    var trackIdx = -1
                    for (i in 0 until ext.trackCount) {
                        val fmt = ext.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            inFmt = fmt
                            trackIdx = i
                            break
                        }
                    }
                    if (trackIdx < 0 || inFmt == null) continue
                    ext.selectTrack(trackIdx)

                    if (decoder == null) {
                        val inMime = inFmt.getString(MediaFormat.KEY_MIME) ?: return false
                        decodedChannels = if (inFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        } else 2
                        outSampleRate = if (inFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
                        } else 48000
                        decoder = MediaCodec.createDecoderByType(inMime).apply {
                            configure(inFmt, null, null, 0)
                            start()
                        }
                    }

                    var segAdjusted = false
                    var moreInput = ext.sampleTrackIndex >= 0
                    var idleCycles = 0
                    while (moreInput || idleCycles < 4) {
                        if (moreInput) {
                            val inIdx = decoder!!.dequeueInputBuffer(5_000)
                            if (inIdx >= 0) {
                                val inBuf = decoder!!.getInputBuffer(inIdx)!!
                                inBuf.clear()
                                val sz = ext.readSampleData(inBuf, 0)
                                if (sz < 0) {
                                    moreInput = false
                                } else {
                                    val rawPts = maxOf(0L, ext.sampleTime)
                                    if (!decOffsetInitialized) {
                                        decBaseOffset = -rawPts
                                        decOffsetInitialized = true
                                        segAdjusted = true
                                    } else if (!segAdjusted) {
                                        if ((rawPts + decBaseOffset) + 200_000L < lastDecodedPts) {
                                            decBaseOffset = (lastDecodedPts + 21_333L) - rawPts
                                        }
                                        segAdjusted = true
                                    }
                                    val pts = maxOf(0L, rawPts + decBaseOffset)
                                    lastDecodedPts = pts
                                    decoder!!.queueInputBuffer(inIdx, 0, sz, pts, 0)
                                    moreInput = ext.advance() && ext.sampleTrackIndex >= 0
                                }
                            }
                        } else {
                            idleCycles++
                        }

                        val outIdx = decoder!!.dequeueOutputBuffer(decInfo, 5_000)
                        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val outFmt = decoder!!.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                decodedChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                outSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
                            }
                        } else if (outIdx >= 0) {
                            idleCycles = 0
                            val outBuf = decoder!!.getOutputBuffer(outIdx)
                            if (outBuf != null && decInfo.size > 0) {
                                val decOutFmt = runCatching { decoder!!.outputFormat }.getOrNull()
                                if (decOutFmt != null) {
                                    if (decOutFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                        decodedChannels = decOutFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                                    }
                                    if (decOutFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                        outSampleRate = decOutFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
                                    }
                                }
                                ensureEncoderConfigured(outSampleRate, decodedChannels.coerceIn(1, 2))
                                outBuf.position(decInfo.offset)
                                outBuf.limit(decInfo.offset + decInfo.size)
                                val rawPcm = ByteArray(decInfo.size)
                                outBuf.get(rawPcm)
                                val pcm = if (decodedChannels > 2 && outChannels == 2) {
                                    downmixPcm16ToStereo(rawPcm, decodedChannels)
                                } else rawPcm
                                pcmQueue.addLast(pcm to maxOf(0L, decInfo.presentationTimeUs))
                            }
                            decoder!!.releaseOutputBuffer(outIdx, false)
                            drainEncoder(flushEos = false)
                        }
                    }
                } catch (_: Throwable) {
                    // Skip corrupt or truncated audio segment cleanly
                } finally {
                    runCatching { ext.release() }
                }
            }

            if (decoder != null) {
                var eosQueued = false
                var decDone = false
                var flushGuard = 0
                var emptyPolls = 0
                while (!decDone && flushGuard < 500) {
                    flushGuard++
                    if (!eosQueued) {
                        val inIdx = decoder!!.dequeueInputBuffer(5_000)
                        if (inIdx >= 0) {
                            decoder!!.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosQueued = true
                        }
                    }
                    val outIdx = decoder!!.dequeueOutputBuffer(decInfo, 5_000)
                    if (outIdx >= 0) {
                        emptyPolls = 0
                        val outBuf = decoder!!.getOutputBuffer(outIdx)
                        if (outBuf != null && decInfo.size > 0) {
                            ensureEncoderConfigured(outSampleRate, decodedChannels.coerceIn(1, 2))
                            outBuf.position(decInfo.offset)
                            outBuf.limit(decInfo.offset + decInfo.size)
                            val rawPcm = ByteArray(decInfo.size)
                            outBuf.get(rawPcm)
                            val pcm = if (decodedChannels > 2 && outChannels == 2) {
                                downmixPcm16ToStereo(rawPcm, decodedChannels)
                            } else rawPcm
                            pcmQueue.addLast(pcm to maxOf(0L, decInfo.presentationTimeUs))
                        }
                        decoder!!.releaseOutputBuffer(outIdx, false)
                        drainEncoder(flushEos = false)
                        if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decDone = true
                        }
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        emptyPolls = 0
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && eosQueued) {
                        emptyPolls++
                        if (emptyPolls >= 20) break
                    }
                }
            }

            if (encoder != null) {
                drainEncoder(flushEos = true)
            }

            if (muxStarted && totalSamples > 0) {
                muxer!!.stop()
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        } finally {
            tempSeg.delete()
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
        }
    }

    private fun transcodeAudioFileToAacM4a(
        inputFile: File,
        outputM4a: File,
        preferredAudioTrackIndex: Int? = null
    ): Boolean {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            if (preferredAudioTrackIndex != null && preferredAudioTrackIndex in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(preferredAudioTrackIndex)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = preferredAudioTrackIndex
                    inputFormat = fmt
                }
            }
            if (audioTrackIndex < 0) {
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        inputFormat = fmt
                        break
                    }
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) return false

            val inMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return false
            var decodedSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
            } else 48000
            var decodedChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 2
            var outChannels = decodedChannels.coerceIn(1, 2)

            extractor.selectTrack(audioTrackIndex)
            decoder = MediaCodec.createDecoderByType(inMime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            var muxTrack = -1
            var muxStarted = false
            fun ensureEncoderReady() {
                if (encoder != null) return
                outChannels = decodedChannels.coerceIn(1, 2)
                val encFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    decodedSampleRate.coerceIn(8000, 48000),
                    outChannels
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
                }
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
                muxer = MediaMuxer(outputM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            }

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var eosSentToDecoder = false
            var decodeDone = false
            var encoderEosSent = false
            var encodeDone = false
            var lastEncPts = -1L
            var totalSamples = 0
            val pcmQueue = ArrayDeque<Pair<ByteArray, Long>>()

            while (!encodeDone) {
                if (!eosSentToDecoder) {
                    val inIdx = decoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        if (inputDone) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSentToDecoder = true
                        } else {
                            val inBuf = decoder.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val sz = extractor.readSampleData(inBuf, 0)
                            if (sz < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                                eosSentToDecoder = true
                            } else {
                                val pts = maxOf(0L, extractor.sampleTime)
                                decoder.queueInputBuffer(inIdx, 0, sz, pts, 0)
                                if (!extractor.advance()) {
                                    inputDone = true
                                }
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
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                decodedSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && decInfo.size > 0) {
                                val decOutFmt = runCatching { decoder.outputFormat }.getOrNull()
                                if (decOutFmt != null) {
                                    if (decOutFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                        decodedChannels = decOutFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                                    }
                                    if (decOutFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                        decodedSampleRate = decOutFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
                                    }
                                }
                                ensureEncoderReady()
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
                                if (encoder == null && pcmQueue.isEmpty()) {
                                    return false
                                }
                            }
                        }
                    }
                }

                val enc = encoder ?: continue
                val mx = muxer ?: continue

                while (pcmQueue.isNotEmpty() || (decodeDone && !encoderEosSent)) {
                    val encInIdx = enc.dequeueInputBuffer(10_000)
                    if (encInIdx < 0) break
                    val encInBuf = enc.getInputBuffer(encInIdx)!!
                    encInBuf.clear()
                    if (pcmQueue.isNotEmpty()) {
                        val (chunk, pts) = pcmQueue.first()
                        if (chunk.size <= encInBuf.remaining()) {
                            pcmQueue.removeFirst()
                            encInBuf.put(chunk)
                            enc.queueInputBuffer(encInIdx, 0, chunk.size, pts, 0)
                        } else {
                            val take = encInBuf.remaining()
                            encInBuf.put(chunk, 0, take)
                            val rem = chunk.copyOfRange(take, chunk.size)
                            pcmQueue.removeFirst()
                            pcmQueue.addFirst(rem to pts)
                            enc.queueInputBuffer(encInIdx, 0, take, pts, 0)
                        }
                    } else if (decodeDone && !encoderEosSent) {
                        enc.queueInputBuffer(encInIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderEosSent = true
                        break
                    }
                }

                while (true) {
                    val encOutIdx = enc.dequeueOutputBuffer(encInfo, 10_000)
                    if (encOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxStarted) {
                            muxTrack = mx.addTrack(enc.outputFormat)
                            mx.start()
                            muxStarted = true
                        }
                    } else if (encOutIdx >= 0) {
                        val encOutBuf = enc.getOutputBuffer(encOutIdx)
                        if (encOutBuf != null && encInfo.size > 0 &&
                            (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxStarted
                        ) {
                            encOutBuf.position(encInfo.offset)
                            encOutBuf.limit(encInfo.offset + encInfo.size)
                            var pts = maxOf(0L, encInfo.presentationTimeUs)
                            if (pts <= lastEncPts) pts = lastEncPts + 1L
                            lastEncPts = pts
                            encInfo.presentationTimeUs = pts
                            encInfo.flags = 0
                            mx.writeSampleData(muxTrack, encOutBuf, encInfo)
                            totalSamples++
                        }
                        enc.releaseOutputBuffer(encOutIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encodeDone = true
                            break
                        }
                    }
                }
            }

            if (muxStarted && totalSamples > 0) {
                muxer!!.stop()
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
        workDir: File,
        preferredAudioTrackIndex: Int? = null,
        onProgress: ((Float) -> Unit)? = null
    ): Pair<File, String> {
        val outM4a = File(workDir, "extracted_audio.m4a")
        val preferredOrd = preferredAudioTrackIndex?.let { resolveAudioOrdinalForExtractorIndex(inputFile, it) }
        val m3Res = Media3Remuxer.remuxSingleFileToMp4(
            inputFile = inputFile,
            outputFile = outM4a,
            audioOnly = true,
            preferredAudioOrdinal = preferredOrd,
            onProgress = onProgress
        )
        if (m3Res.success && m3Res.audioSamples > 0 && outM4a.exists() && outM4a.length() > 0L) {
            onProgress?.invoke(1f)
            return outM4a to "m4a"
        }
        outM4a.delete()

        val ok = tryRemuxWithMediaMuxer(
            inputFile = inputFile,
            outputFile = outM4a,
            audioOnly = true,
            preferredAudioTrackIndex = preferredAudioTrackIndex,
            onProgress = onProgress
        ).success
        return if (ok && outM4a.exists() && outM4a.length() > 0L) {
            onProgress?.invoke(1f)
            outM4a to "m4a"
        } else {
            outM4a.delete()
            if (transcodeAudioFileToAacM4a(inputFile, outM4a, preferredAudioTrackIndex) && outM4a.exists() && outM4a.length() > 0L) {
                onProgress?.invoke(1f)
                outM4a to "m4a"
            } else {
                outM4a.delete()
                inputFile to "mp4"
            }
        }
    }

    private fun resolveAudioOrdinalForExtractorIndex(file: File, extractorTrackIndex: Int): Int? {
        if (extractorTrackIndex < 0) return null
        val probe = MediaExtractor()
        return try {
            probe.setDataSource(file.absolutePath)
            var audioOrd = 0
            for (i in 0 until probe.trackCount) {
                val mime = probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    if (i == extractorTrackIndex) return audioOrd
                    audioOrd++
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { probe.release() }
        }
    }

    /**
     * Remuxes a multi-audio-track MP4/video keeping only the requested embedded audio track index.
     */
    fun selectAudioTrackInVideoFile(
        inputFile: File,
        workDir: File,
        preferredAudioTrackIndex: Int,
        onProgress: ((Float) -> Unit)? = null
    ): Pair<File, String> {
        if (preferredAudioTrackIndex < 0) return inputFile to "mp4"
        var audioTrackCount = 0
        var targetAudioOrd = -1
        var hasRequestedAudio = false
        val probe = MediaExtractor()
        try {
            probe.setDataSource(inputFile.absolutePath)
            for (i in 0 until probe.trackCount) {
                val mime = probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    if (i == preferredAudioTrackIndex) {
                        hasRequestedAudio = true
                        targetAudioOrd = audioTrackCount
                    }
                    audioTrackCount++
                }
            }
        } catch (_: Throwable) {
            return inputFile to "mp4"
        } finally {
            runCatching { probe.release() }
        }
        if (audioTrackCount <= 1 || !hasRequestedAudio) {
            onProgress?.invoke(1f)
            return inputFile to "mp4"
        }
        val outMp4 = File(workDir, "selected_audio_output.mp4")
        val m3Res = Media3Remuxer.remuxSingleFileToMp4(
            inputFile = inputFile,
            outputFile = outMp4,
            audioOnly = false,
            preferredAudioOrdinal = targetAudioOrd.takeIf { it >= 0 },
            onProgress = onProgress
        )
        if (m3Res.success && m3Res.videoSamples > 0 && m3Res.audioSamples > 0 &&
            outMp4.exists() && outMp4.length() > 0L
        ) {
            moveMoovToFrontFastStart(mp4File = outMp4, workDir = workDir)
            onProgress?.invoke(1f)
            return outMp4 to "mp4"
        }
        outMp4.delete()

        val res = tryRemuxWithMediaMuxer(
            inputFile = inputFile,
            outputFile = outMp4,
            audioOnly = false,
            preferredAudioTrackIndex = preferredAudioTrackIndex,
            onProgress = onProgress
        )
        return if (res.success && res.videoSamples > 0 && outMp4.exists() && outMp4.length() > 0L) {
            moveMoovToFrontFastStart(
                mp4File = outMp4,
                workDir = workDir,
                videoIntendedPtsUs = res.videoIntendedPtsUs,
                forceRepairCtts = res.forceRepairCtts
            )
            onProgress?.invoke(1f)
            outMp4 to "mp4"
        } else {
            outMp4.delete()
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
        audioInputFile: File? = null,
        outputFormat: Int = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
        preferredAudioTrackIndex: Int? = null,
        onProgress: ((Float) -> Unit)? = null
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

            muxer = MediaMuxer(outputFile.absolutePath, outputFormat)
            val videoTrackMap = mutableMapOf<Int, Int>()
            val audioTrackMap = mutableMapOf<Int, Int>()
            val primaryAdtsTracks = mutableSetOf<Int>()
            val separateAdtsTracks = mutableSetOf<Int>()
            var maxInputSize = 4 * 1024 * 1024
            var totalDurationUs = 0L

            audioExtractor?.let { aExt ->
                for (i in 0 until aExt.trackCount) {
                    val format = aExt.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        val setup = if (outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) {
                            inspectAndSanitizeAudioFormat(audioInputFile!!, i, format)
                        } else {
                            TrackFormatSetup(format, stripAdtsHeader = false)
                        }
                        val muxTrackIndex = addTrackWithSanitizedFallback(muxer, setup.format)
                        if (muxTrackIndex >= 0) {
                            audioTrackMap[i] = muxTrackIndex
                            if (setup.stripAdtsHeader) separateAdtsTracks.add(i)
                            aExt.selectTrack(i)
                            if (format.containsKey(MediaFormat.KEY_DURATION)) {
                                totalDurationUs = maxOf(totalDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                            }
                            if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                            }
                        }
                    }
                }
            }

            val useSeparateAudio = audioTrackMap.isNotEmpty()
            val hasPreferredEmbeddedAudio = preferredAudioTrackIndex != null &&
                preferredAudioTrackIndex in 0 until trackCount &&
                videoExtractor.getTrackFormat(preferredAudioTrackIndex).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            val primaryMimePerTrack = mutableMapOf<Int, String>()
            for (i in 0 until trackCount) {
                val format = videoExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val include = when {
                    audioOnly -> mime.startsWith("audio/") && (!hasPreferredEmbeddedAudio || i == preferredAudioTrackIndex)
                    useSeparateAudio -> mime.startsWith("video/")
                    else -> mime.startsWith("video/") ||
                        (mime.startsWith("audio/") && (!hasPreferredEmbeddedAudio || i == preferredAudioTrackIndex))
                }
                if (include) {
                    val setup = when {
                        mime.startsWith("audio/") && outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 ->
                            inspectAndSanitizeAudioFormat(inputFile, i, format)
                        mime.startsWith("video/") && outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 ->
                            TrackFormatSetup(Mp4FormatAndTimingHelper.inspectAndSanitizeVideoFormat(format), stripAdtsHeader = false)
                        else -> TrackFormatSetup(format, stripAdtsHeader = false)
                    }
                    val muxTrackIndex = addTrackWithSanitizedFallback(muxer, setup.format)
                    if (muxTrackIndex >= 0) {
                        videoTrackMap[i] = muxTrackIndex
                        primaryMimePerTrack[i] = mime
                        if (setup.stripAdtsHeader) primaryAdtsTracks.add(i)
                        videoExtractor.selectTrack(i)
                        if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            totalDurationUs = maxOf(totalDurationUs, format.getLong(MediaFormat.KEY_DURATION))
                        }
                        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                            maxInputSize = maxOf(maxInputSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        }
                    }
                }
            }

            if (videoTrackMap.isEmpty() && audioTrackMap.isEmpty()) return RemuxResult(false, 0, 0)

            var videoMore = videoTrackMap.isNotEmpty() && videoExtractor.sampleTrackIndex >= 0
            var audioMore = audioExtractor != null && audioTrackMap.isNotEmpty() && audioExtractor!!.sampleTrackIndex >= 0

            val primaryWindow = if (!audioOnly && outputFormat == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) {
                peekStreamPtsWindow(inputFile, maxSamplesPerTrack = 18)
            } else null
            val sepAudioWindow = if (!audioOnly && audioExtractor != null && audioInputFile != null) {
                peekStreamPtsWindow(audioInputFile, maxSamplesPerTrack = 12)
            } else null

            val vMinAnchor = primaryWindow?.minVideoPtsUs ?: if (videoMore) videoExtractor.sampleTime.takeIf { it >= 0L } else null
            val aMinAnchor = when {
                audioExtractor != null -> sepAudioWindow?.minAudioPtsUs ?: if (audioMore) audioExtractor!!.sampleTime.takeIf { it >= 0L } else null
                !audioOnly -> primaryWindow?.minAudioPtsUs
                else -> null
            }
            val (initialVideoShiftUs, initialAudioShiftUs) = Mp4FormatAndTimingHelper.computeInitialTrackShifts(
                vMinPtsUs = vMinAnchor,
                aMinPtsUs = aMinAnchor,
                targetAnchorUs = 250_000L
            )

            muxer.start()
            var buffer = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()

            val primaryMaxTrack = (videoTrackMap.keys.maxOrNull() ?: -1) + 1
            val primaryMuxMap = IntArray(primaryMaxTrack) { -1 }
            val primaryIsVideo = BooleanArray(primaryMaxTrack)
            val primaryNeedsAdtsStrip = BooleanArray(primaryMaxTrack)
            val maxMuxTrackCount = ((videoTrackMap.values + audioTrackMap.values).maxOrNull() ?: -1) + 1
            val trackFrameDeltaUs = LongArray(maxMuxTrackCount) { 33_333L }
            for ((srcIdx, mIdx) in videoTrackMap) {
                primaryMuxMap[srcIdx] = mIdx
                val isVid = primaryMimePerTrack[srcIdx].orEmpty().startsWith("video/")
                primaryIsVideo[srcIdx] = isVid
                primaryNeedsAdtsStrip[srcIdx] = primaryAdtsTracks.contains(srcIdx)
                if (isVid) {
                    val srcFmt = videoExtractor.getTrackFormat(srcIdx)
                    if (srcFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        val fps = runCatching { srcFmt.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
                            ?: runCatching { srcFmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrNull()
                        if (fps != null && fps in 10f..120f) {
                            trackFrameDeltaUs[mIdx] = (1_000_000f / fps).toLong().coerceIn(8_000L, 100_000L)
                        }
                    }
                } else {
                    trackFrameDeltaUs[mIdx] = 21_333L
                }
            }

            val sepMaxTrack = (audioTrackMap.keys.maxOrNull() ?: -1) + 1
            val sepMuxMap = IntArray(sepMaxTrack) { -1 }
            val sepNeedsAdtsStrip = BooleanArray(sepMaxTrack)
            for ((srcIdx, mIdx) in audioTrackMap) {
                sepMuxMap[srcIdx] = mIdx
                sepNeedsAdtsStrip[srcIdx] = separateAdtsTracks.contains(srcIdx)
                trackFrameDeltaUs[mIdx] = 21_333L
            }

            val trackMaxPts = LongArray(maxMuxTrackCount) { Long.MIN_VALUE }
            val trackLastWrittenPts = LongArray(maxMuxTrackCount) { -1L }
            val trackShiftUs = LongArray(maxMuxTrackCount) { 0L }
            val trackForceMonotonic = BooleanArray(maxMuxTrackCount) { false }
            for ((srcIdx, mIdx) in videoTrackMap) {
                trackShiftUs[mIdx] = if (primaryIsVideo[srcIdx]) initialVideoShiftUs else initialAudioShiftUs
            }
            for ((_, mIdx) in audioTrackMap) {
                trackShiftUs[mIdx] = initialAudioShiftUs
            }
            var pendingEmbeddedDiscEpochRaw = Long.MIN_VALUE
            var pendingEmbeddedDiscShiftUs = 0L
            var pendingEmbeddedDiscTriggerTrack = -1
            val intendedVideoPts = Mp4FormatAndTimingHelper.LongArrayBuilder()
            val expectedTotalBytes = (inputFile.length() + (audioInputFile?.length() ?: 0L)).coerceAtLeast(1L)
            var writtenPayloadBytes = 0L
            var lastProgressReportMs = 0L

            while (videoMore || audioMore) {
                val vAdjTime = if (videoMore) {
                    val tr = videoExtractor.sampleTrackIndex
                    val mIdx = if (tr in 0 until primaryMaxTrack) primaryMuxMap[tr] else -1
                    val sh = if (mIdx >= 0) trackShiftUs[mIdx] else initialVideoShiftUs
                    maxOf(0L, videoExtractor.sampleTime + sh)
                } else Long.MAX_VALUE
                val aAdjTime = if (audioMore) {
                    val tr = audioExtractor!!.sampleTrackIndex
                    val mIdx = if (tr in 0 until sepMaxTrack) sepMuxMap[tr] else -1
                    val sh = if (mIdx >= 0) trackShiftUs[mIdx] else initialAudioShiftUs
                    maxOf(0L, audioExtractor!!.sampleTime + sh)
                } else Long.MAX_VALUE
                val pickVideo = when {
                    videoMore && audioMore -> vAdjTime <= aAdjTime
                    videoMore -> true
                    else -> false
                }
                val activeExtractor = if (pickVideo) videoExtractor else audioExtractor!!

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

                val muxTrack = if (pickVideo) {
                    if (sampleTrack < primaryMaxTrack) primaryMuxMap[sampleTrack] else -1
                } else {
                    if (sampleTrack < sepMaxTrack) sepMuxMap[sampleTrack] else -1
                }
                if (muxTrack >= 0 && sampleSize > 0) {
                    val stripAdts = if (pickVideo) {
                        sampleTrack < primaryMaxTrack && primaryNeedsAdtsStrip[sampleTrack]
                    } else {
                        sampleTrack < sepMaxTrack && sepNeedsAdtsStrip[sampleTrack]
                    }
                    val headerSkip = if (stripAdts) adtsHeaderLengthIfPresent(buffer, sampleSize) else 0
                    val finalSize = sampleSize - headerSkip
                    if (finalSize > 0) {
                        val isVideoTrack = pickVideo && sampleTrack < primaryMaxTrack && primaryIsVideo[sampleTrack]
                        val rawSampleUs = maxOf(0L, activeExtractor.sampleTime)
                        var pts = rawSampleUs + trackShiftUs[muxTrack]
                        val prevMax = trackMaxPts[muxTrack]
                        if (prevMax != Long.MIN_VALUE) {
                            val discBackwardLimit = if (isVideoTrack) 1_500_000L else 200_000L
                            if (pts + discBackwardLimit < prevMax || pts > prevMax + 15_000_000L) {
                                if (audioExtractor == null &&
                                    pendingEmbeddedDiscTriggerTrack >= 0 &&
                                    pendingEmbeddedDiscTriggerTrack != muxTrack &&
                                    kotlin.math.abs(rawSampleUs - pendingEmbeddedDiscEpochRaw) <= 2_000_000L &&
                                    rawSampleUs + pendingEmbeddedDiscShiftUs > prevMax
                                ) {
                                    trackShiftUs[muxTrack] = pendingEmbeddedDiscShiftUs
                                } else {
                                    val anchor = if (audioExtractor == null) {
                                        val globalPrevMax = trackMaxPts.filter { it != Long.MIN_VALUE }.maxOrNull() ?: prevMax
                                        globalPrevMax + trackFrameDeltaUs[muxTrack].coerceIn(8_000L, 100_000L)
                                    } else {
                                        prevMax + trackFrameDeltaUs[muxTrack].coerceIn(8_000L, 100_000L)
                                    }
                                    val newShift = anchor - rawSampleUs
                                    trackShiftUs[muxTrack] = newShift
                                    if (audioExtractor == null) {
                                        pendingEmbeddedDiscEpochRaw = rawSampleUs
                                        pendingEmbeddedDiscShiftUs = newShift
                                        pendingEmbeddedDiscTriggerTrack = muxTrack
                                    }
                                }
                                pts = rawSampleUs + trackShiftUs[muxTrack]
                            }
                        }
                        if (pts < 0L) pts = 0L

                        val intendedPtsUs = pts
                        val lastWritten = trackLastWrittenPts[muxTrack]
                        if (!isVideoTrack) {
                            if (pts <= lastWritten) {
                                pts = lastWritten + trackFrameDeltaUs[muxTrack].coerceAtLeast(10_000L)
                            }
                        } else if (trackForceMonotonic[muxTrack]) {
                            if (pts <= lastWritten) {
                                pts = lastWritten + 1L
                            }
                        } else if (pts == lastWritten) {
                            // Guard only exact duplicate timestamp collision; keep real out-of-order B-frame PTS intact
                            pts = lastWritten + 1L
                        }

                        buffer.position(headerSkip)
                        buffer.limit(sampleSize)
                        bufferInfo.offset = headerSkip
                        bufferInfo.size = finalSize
                        bufferInfo.presentationTimeUs = pts
                        @Suppress("DEPRECATION")
                        val rawFlags = activeExtractor.sampleFlags
                        bufferInfo.flags = if (isVideoTrack) {
                            rawFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                        var wroteOk = false
                        try {
                            muxer.writeSampleData(muxTrack, buffer, bufferInfo)
                            wroteOk = true
                        } catch (_: Exception) {
                            if (isVideoTrack && !trackForceMonotonic[muxTrack] && pts <= lastWritten) {
                                trackForceMonotonic[muxTrack] = true
                                pts = lastWritten + 1L
                                bufferInfo.presentationTimeUs = pts
                                wroteOk = runCatching {
                                    muxer.writeSampleData(muxTrack, buffer, bufferInfo)
                                }.isSuccess
                            }
                        }
                        if (wroteOk) {
                            if (lastWritten >= 0L) {
                                val delta = pts - lastWritten
                                if (isVideoTrack && delta in 12_000L..85_000L) {
                                    trackFrameDeltaUs[muxTrack] = delta
                                } else if (!isVideoTrack && delta in 5_000L..60_000L) {
                                    trackFrameDeltaUs[muxTrack] = delta
                                }
                            }
                            trackLastWrittenPts[muxTrack] = pts
                            if (pts > trackMaxPts[muxTrack]) {
                                trackMaxPts[muxTrack] = pts
                            }
                            writtenPayloadBytes += finalSize
                            if (isVideoTrack) {
                                intendedVideoPts.append(intendedPtsUs)
                                videoSamples++
                            } else {
                                audioSamples++
                            }
                            if (onProgress != null && (((videoSamples + audioSamples) and 511) == 0)) {
                                val now = System.currentTimeMillis()
                                if (now - lastProgressReportMs >= 250L) {
                                    lastProgressReportMs = now
                                    val curPtsUs = if (pickVideo && vAdjTime != Long.MAX_VALUE) vAdjTime else pts
                                    val frac = if (totalDurationUs > 0L && curPtsUs > 0L) {
                                        (curPtsUs.toDouble() / totalDurationUs).toFloat().coerceIn(0f, 0.99f)
                                    } else {
                                        (writtenPayloadBytes.toDouble() / expectedTotalBytes).toFloat().coerceIn(0f, 0.99f)
                                    }
                                    onProgress(frac)
                                }
                            }
                        }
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
            onProgress?.invoke(1f)
            val anyForceMonotonic = primaryMuxMap.any { it >= 0 && trackForceMonotonic[it] }
            RemuxResult(
                success = true,
                videoSamples = videoSamples,
                audioSamples = audioSamples,
                videoIntendedPtsUs = if (intendedVideoPts.size > 0) intendedVideoPts.toArray() else null,
                forceRepairCtts = anyForceMonotonic
            )
        } catch (_: Exception) {
            RemuxResult(false, videoSamples, audioSamples)
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor?.release() }
        }
    }

    fun findMpegTsSyncOffset(header: ByteArray, len: Int = header.size): Int {
        if (len <= 0) return -1
        val capped = minOf(len, header.size)
        if (header[0] == 0x47.toByte() && (capped < 189 || header[188] == 0x47.toByte())) {
            return 0
        }
        val scanEnd3 = minOf(capped - 377, 65535)
        if (scanEnd3 >= 0) {
            for (k in 0..scanEnd3) {
                if (header[k] == 0x47.toByte() &&
                    header[k + 188] == 0x47.toByte() &&
                    header[k + 376] == 0x47.toByte()
                ) {
                    return k
                }
            }
        }
        if (capped >= 191 && hasDisguisedImageHeader(header, capped)) {
            val scanEnd2 = minOf(capped - 189, 32768)
            for (k in 2..scanEnd2) {
                if (header[k] == 0x47.toByte() && header[k + 188] == 0x47.toByte()) {
                    return k
                }
            }
        }
        return -1
    }

    private fun hasDisguisedImageHeader(buf: ByteArray, len: Int): Boolean {
        if (len < 4) return false
        val b0 = buf[0].toInt() and 0xFF
        val b1 = buf[1].toInt() and 0xFF
        val b2 = buf[2].toInt() and 0xFF
        val b3 = buf[3].toInt() and 0xFF
        return (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) || // PNG
            (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) || // GIF
            (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) || // JPEG
            (b0 == 0x42 && b1 == 0x4D) // BMP
    }

    private fun startsWithHtmlOrJsonError(buf: ByteArray, len: Int): Boolean {
        val sample = String(buf, 0, minOf(len, 512), Charsets.UTF_8).trimStart()
        return sample.startsWith("<!doctype", ignoreCase = true) ||
            sample.startsWith("<html", ignoreCase = true) ||
            sample.startsWith("<error", ignoreCase = true) ||
            sample.startsWith("<?xml", ignoreCase = true) ||
            sample.startsWith("{") ||
            sample.startsWith("[")
    }

    fun looksLikeMpegTsFile(file: File): Boolean {
        if (!file.exists() || file.length() < 188L) return false
        return try {
            val buf = ByteArray(64 * 1024)
            val read = file.inputStream().use { it.read(buf) }
            read > 0 && findMpegTsSyncOffset(buf, read) >= 0
        } catch (_: Exception) {
            false
        }
    }

    fun looksLikeMp4File(file: File): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        return try {
            val buf = ByteArray(64)
            val read = file.inputStream().use { it.read(buf) }
            if (read < 8) return false
            val validBoxes = setOf("ftyp", "styp", "moov", "moof", "free", "wide", "mdat", "sidx")
            val topType = String(buf, 4, 4, Charsets.US_ASCII)
            topType in validBoxes
        } catch (_: Exception) {
            false
        }
    }

    fun looksLikeWebmFile(file: File): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        return try {
            val buf = ByteArray(4)
            val read = file.inputStream().use { it.read(buf) }
            read == 4 &&
                (buf[0].toInt() and 0xFF) == 0x1A &&
                (buf[1].toInt() and 0xFF) == 0x45 &&
                (buf[2].toInt() and 0xFF) == 0xDF &&
                (buf[3].toInt() and 0xFF) == 0xA3
        } catch (_: Exception) {
            false
        }
    }

    fun containsEncryptedMp4Track(file: File): Boolean {
        if (!looksLikeMp4File(file)) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                inspectMp4RangeForEncryptionBox(raf, 0L, raf.length(), depth = 0, moofBudget = intArrayOf(3)) != null
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Fail-safe check: returns null ONLY when bytes form a valid MP4 init/segment
     * with NO CENC/Widevine encryption boxes (encv, enca, sinf, schm, tenc).
     * Otherwise returns a short reason token (e.g. "encv", "sinf", "NOT_MP4", "TOO_SHORT").
     */
    fun inspectMp4EncryptionBox(bytes: ByteArray): String? {
        if (bytes.size < 16) return "TOO_SHORT(${bytes.size})"
        val tmp = try {
            File.createTempFile("mp4init_", ".bin")
        } catch (_: Throwable) {
            return "TMP_ERR"
        }
        return try {
            tmp.writeBytes(bytes)
            if (!looksLikeMp4File(tmp)) {
                val head = bytes.copyOfRange(0, minOf(8, bytes.size))
                    .joinToString("") { b -> if (b in 32..126) b.toInt().toChar().toString() else "." }
                return "NOT_MP4:$head"
            }
            RandomAccessFile(tmp, "r").use { raf ->
                inspectMp4RangeForEncryptionBox(raf, 0L, raf.length(), depth = 0, moofBudget = intArrayOf(3))
            }
        } catch (t: Throwable) {
            "ERR:${t.javaClass.simpleName}"
        } finally {
            tmp.delete()
        }
    }

    /**
     * Fail-safe check: returns true ONLY when bytes form a valid MP4 init segment
     * with NO CENC/Widevine encryption boxes (encv, enca, sinf, schm, tenc).
     */
    fun isVerifiedClearMp4Init(bytes: ByteArray): Boolean = inspectMp4EncryptionBox(bytes) == null

    private fun inspectMp4RangeForEncryptionBox(
        raf: RandomAccessFile,
        startPos: Long,
        endPos: Long,
        depth: Int,
        moofBudget: IntArray
    ): String? {
        if (depth > 8 || startPos >= endPos) return null
        val hdr = ByteArray(16)
        var pos = startPos
        while (pos + 8L <= endPos) {
            raf.seek(pos)
            if (raf.read(hdr, 0, 8) < 8) break
            val size32 = ((hdr[0].toLong() and 0xFF) shl 24) or
                ((hdr[1].toLong() and 0xFF) shl 16) or
                ((hdr[2].toLong() and 0xFF) shl 8) or
                (hdr[3].toLong() and 0xFF)
            val type = String(hdr, 4, 4, Charsets.US_ASCII)
            var headerSize = 8L
            var boxSize = size32
            if (size32 == 1L) {
                if (pos + 16L > endPos || raf.read(hdr, 8, 8) < 8) break
                headerSize = 16L
                boxSize = ((hdr[8].toLong() and 0xFF) shl 56) or
                    ((hdr[9].toLong() and 0xFF) shl 48) or
                    ((hdr[10].toLong() and 0xFF) shl 40) or
                    ((hdr[11].toLong() and 0xFF) shl 32) or
                    ((hdr[12].toLong() and 0xFF) shl 24) or
                    ((hdr[13].toLong() and 0xFF) shl 16) or
                    ((hdr[14].toLong() and 0xFF) shl 8) or
                    (hdr[15].toLong() and 0xFF)
            } else if (size32 == 0L) {
                boxSize = endPos - pos
            }
            if (boxSize < headerSize || pos + boxSize > endPos) break
            val boxEnd = pos + boxSize
            when (type) {
                "encv", "enca", "sinf", "schm", "tenc" -> return type
                "stsd" -> {
                    val childStart = pos + headerSize + 8L
                    if (childStart < boxEnd) {
                        inspectMp4RangeForEncryptionBox(raf, childStart, boxEnd, depth + 1, moofBudget)?.let { return it }
                    }
                }
                "moov", "trak", "mdia", "minf", "stbl", "traf" -> {
                    inspectMp4RangeForEncryptionBox(raf, pos + headerSize, boxEnd, depth + 1, moofBudget)?.let { return it }
                }
                "moof" -> {
                    if (moofBudget[0] > 0) {
                        moofBudget[0]--
                        inspectMp4RangeForEncryptionBox(raf, pos + headerSize, boxEnd, depth + 1, moofBudget)?.let { return it }
                    }
                }
            }
            pos = boxEnd
        }
        return null
    }

    fun convertMpegTsToMp4IfNeeded(
        inputFile: File,
        workDir: File,
        onProgress: ((Float) -> Unit)? = null
    ): Pair<File, String> {
        val outMp4 = File(workDir, "direct_ts_remux.mp4")
        val m3Res = Media3Remuxer.remuxSingleFileToMp4(
            inputFile = inputFile,
            outputFile = outMp4,
            audioOnly = false,
            onProgress = onProgress
        )
        if (m3Res.success && m3Res.videoSamples > 0 && (!m3Res.sawSourceAudioTrack || m3Res.audioSamples > 0) &&
            outMp4.exists() && outMp4.length() > 0L
        ) {
            moveMoovToFrontFastStart(mp4File = outMp4, workDir = workDir)
            onProgress?.invoke(1f)
            return outMp4 to "mp4"
        }
        outMp4.delete()

        val cleanTs = File(workDir, "direct_clean.ts")
        val syncOff = try {
            val head = ByteArray(64 * 1024)
            val r = inputFile.inputStream().use { it.read(head) }
            if (r > 0) findMpegTsSyncOffset(head, r) else -1
        } catch (_: Exception) {
            -1
        }
        val tsSource = if (syncOff > 0) {
            val buf = ByteArray(256 * 1024)
            inputFile.inputStream().use { inp ->
                var rem = syncOff.toLong()
                while (rem > 0L) {
                    val sk = inp.skip(rem)
                    if (sk <= 0L) break
                    rem -= sk
                }
                FileOutputStream(cleanTs).use { out ->
                    while (true) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                    }
                }
            }
            cleanTs
        } else {
            inputFile
        }
        val res = tryRemuxWithMediaMuxer(
            inputFile = tsSource,
            outputFile = outMp4,
            audioOnly = false,
            onProgress = onProgress
        )
        return if (res.success && res.videoSamples > 0 && outMp4.exists() && outMp4.length() > 0L) {
            if (tsSource == cleanTs) cleanTs.delete()
            moveMoovToFrontFastStart(
                mp4File = outMp4,
                workDir = workDir,
                videoIntendedPtsUs = res.videoIntendedPtsUs,
                forceRepairCtts = res.forceRepairCtts
            )
            outMp4 to "mp4"
        } else {
            outMp4.delete()
            if (tsSource == cleanTs && cleanTs.exists() && cleanTs.length() > 0L) {
                cleanTs to "ts"
            } else {
                inputFile to "ts"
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
            runCatching { retriever.release() }
        }
    }

    fun hasValidLargeMp4Container(file: File): Boolean {
        val len = file.length()
        if (len <= 0xFFFFFFFFL) return true
        return try {
            RandomAccessFile(file, "r").use { raf ->
                hasValidLargeMp4ContainerForLength(raf, len)
            }
        } catch (_: Throwable) {
            false
        }
    }

    internal fun hasValidLargeMp4ContainerForLength(raf: RandomAccessFile, totalLength: Long): Boolean {
        if (totalLength <= 0xFFFFFFFFL) return true
        val state = BooleanArray(3) // [0]=sawMoov, [1]=sawStco, [2]=sawCo64
        scanLargeMp4Boxes(raf, 0L, totalLength, depth = 0, state = state)
        return state[0] && (state[2] || !state[1])
    }

    private fun scanLargeMp4Boxes(
        raf: RandomAccessFile,
        startPos: Long,
        endPos: Long,
        depth: Int,
        state: BooleanArray
    ) {
        if (depth > 8 || startPos >= endPos) return
        val hdr = ByteArray(16)
        var pos = startPos
        while (pos + 8L <= endPos) {
            raf.seek(pos)
            if (raf.read(hdr, 0, 8) < 8) break
            val size32 = ((hdr[0].toLong() and 0xFF) shl 24) or
                ((hdr[1].toLong() and 0xFF) shl 16) or
                ((hdr[2].toLong() and 0xFF) shl 8) or
                (hdr[3].toLong() and 0xFF)
            val type = String(hdr, 4, 4, Charsets.US_ASCII)
            var headerSize = 8L
            var boxSize = size32
            if (size32 == 1L) {
                if (pos + 16L > endPos || raf.read(hdr, 8, 8) < 8) break
                headerSize = 16L
                boxSize = ((hdr[8].toLong() and 0xFF) shl 56) or
                    ((hdr[9].toLong() and 0xFF) shl 48) or
                    ((hdr[10].toLong() and 0xFF) shl 40) or
                    ((hdr[11].toLong() and 0xFF) shl 32) or
                    ((hdr[12].toLong() and 0xFF) shl 24) or
                    ((hdr[13].toLong() and 0xFF) shl 16) or
                    ((hdr[14].toLong() and 0xFF) shl 8) or
                    (hdr[15].toLong() and 0xFF)
            } else if (size32 == 0L) {
                boxSize = endPos - pos
            }
            if (boxSize < headerSize || pos + boxSize > endPos) break
            val boxEnd = pos + boxSize
            when (type) {
                "moov" -> {
                    state[0] = true
                    scanLargeMp4Boxes(raf, pos + headerSize, boxEnd, depth + 1, state)
                }
                "trak", "mdia", "minf", "stbl" -> {
                    scanLargeMp4Boxes(raf, pos + headerSize, boxEnd, depth + 1, state)
                }
                "stco" -> state[1] = true
                "co64" -> state[2] = true
            }
            pos = boxEnd
        }
    }

    private data class TopLevelMp4Box(
        val type: String,
        val startOffset: Long,
        val headerSize: Long,
        val totalSize: Long
    )

    fun moveMoovToFrontFastStart(
        mp4File: File,
        workDir: File = mp4File.parentFile ?: mp4File,
        videoIntendedPtsUs: LongArray? = null,
        forceRepairCtts: Boolean = false,
        onProgress: ((Float) -> Unit)? = null
    ): Boolean {
        if (!mp4File.exists() || mp4File.length() < 32L) return false
        val totalLen = mp4File.length()
        val topBoxes = mutableListOf<TopLevelMp4Box>()
        try {
            RandomAccessFile(mp4File, "r").use { raf ->
                val hdr = ByteArray(16)
                var pos = 0L
                while (pos + 8L <= totalLen) {
                    raf.seek(pos)
                    if (raf.read(hdr, 0, 8) < 8) return false
                    val size32 = readUInt32(hdr, 0)
                    val type = String(hdr, 4, 4, Charsets.US_ASCII)
                    var headerSize = 8L
                    var boxSize = size32
                    if (size32 == 1L) {
                        if (pos + 16L > totalLen || raf.read(hdr, 8, 8) < 8) return false
                        headerSize = 16L
                        boxSize = readInt64(hdr, 8)
                    } else if (size32 == 0L) {
                        boxSize = totalLen - pos
                    }
                    if (boxSize < headerSize || pos + boxSize > totalLen) return false
                    topBoxes.add(TopLevelMp4Box(type, pos, headerSize, boxSize))
                    pos += boxSize
                }
                if (pos != totalLen) return false
            }
        } catch (_: Throwable) {
            return false
        }

        if (topBoxes.any { it.type == "moof" }) return false
        val allowedTopTypes = setOf("ftyp", "free", "skip", "wide", "mdat", "moov")
        if (topBoxes.any { it.type !in allowedTopTypes }) return false
        val ftypBoxes = topBoxes.filter { it.type == "ftyp" }
        val mdatBoxes = topBoxes.filter { it.type == "mdat" }
        val moovBoxes = topBoxes.filter { it.type == "moov" }
        if (ftypBoxes.size != 1 || mdatBoxes.size != 1 || moovBoxes.size != 1) return false

        val ftyp = ftypBoxes[0]
        val mdat = mdatBoxes[0]
        val moov = moovBoxes[0]
        if (moov.startOffset < mdat.startOffset) {
            onProgress?.invoke(1f)
            return false
        }
        if (ftyp.totalSize !in 8L..(1024L * 1024L) || moov.totalSize !in 16L..(96L * 1024L * 1024L)) {
            return false
        }
        val targetDir = (mp4File.parentFile ?: workDir).takeIf { it.exists() } ?: workDir
        val usable = runCatching { targetDir.usableSpace }.getOrDefault(0L)
        if (usable > 0L && usable < totalLen + 64L * 1024L * 1024L) {
            return false
        }

        val ftypBytes = ByteArray(ftyp.totalSize.toInt())
        val moovBytes = ByteArray(moov.totalSize.toInt())
        try {
            RandomAccessFile(mp4File, "r").use { raf ->
                raf.seek(ftyp.startOffset)
                raf.readFully(ftypBytes)
                raf.seek(moov.startOffset)
                raf.readFully(moovBytes)
            }
        } catch (_: Throwable) {
            return false
        }

        val patchedMoov = transformMoovForFastStart(
            moovBytes = moovBytes,
            moovHeaderSize = moov.headerSize.toInt(),
            ftypLen = ftypBytes.size.toLong(),
            oldMdatStart = mdat.startOffset,
            videoIntendedPtsUs = videoIntendedPtsUs,
            forceRepairCtts = forceRepairCtts
        ) ?: return false

        val expectedSize = ftypBytes.size.toLong() + patchedMoov.size.toLong() + mdat.totalSize
        val tmpOut = File(targetDir, "${mp4File.name}.faststart.tmp")
        return try {
            val copyBuf = ByteArray(1024 * 1024)
            FileOutputStream(tmpOut).use { out ->
                out.write(ftypBytes)
                out.write(patchedMoov)
                FileInputStream(mp4File).use { inp ->
                    var skipRem = mdat.startOffset
                    while (skipRem > 0L) {
                        val sk = inp.skip(skipRem)
                        if (sk > 0L) {
                            skipRem -= sk
                        } else {
                            val r = inp.read(copyBuf, 0, minOf(copyBuf.size.toLong(), skipRem).toInt())
                            if (r <= 0) throw IllegalStateException("Unexpected EOF skipping to mdat")
                            skipRem -= r
                        }
                    }
                    var rem = mdat.totalSize
                    var copied = 0L
                    var lastReportMs = 0L
                    while (rem > 0L) {
                        val toRead = minOf(copyBuf.size.toLong(), rem).toInt()
                        val r = inp.read(copyBuf, 0, toRead)
                        if (r <= 0) throw IllegalStateException("Unexpected EOF copying mdat")
                        out.write(copyBuf, 0, r)
                        rem -= r
                        copied += r
                        if (onProgress != null && mdat.totalSize > 0L) {
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 250L || rem == 0L) {
                                lastReportMs = now
                                onProgress((copied.toFloat() / mdat.totalSize.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
                out.fd.sync()
            }
            if (!tmpOut.exists() || tmpOut.length() != expectedSize || !hasValidLargeMp4Container(tmpOut)) {
                tmpOut.delete()
                return false
            }
            if (!mp4File.delete()) {
                tmpOut.delete()
                return false
            }
            if (!tmpOut.renameTo(mp4File)) {
                tmpOut.copyTo(mp4File, overwrite = true)
                tmpOut.delete()
            }
            true
        } catch (_: Throwable) {
            tmpOut.delete()
            false
        } finally {
            if (tmpOut.exists() && tmpOut != mp4File) {
                tmpOut.delete()
            }
        }
    }

    internal fun transformMoovForFastStart(
        moovBytes: ByteArray,
        moovHeaderSize: Int,
        ftypLen: Long,
        oldMdatStart: Long,
        videoIntendedPtsUs: LongArray? = null,
        forceRepairCtts: Boolean = false
    ): ByteArray? {
        if (moovHeaderSize !in setOf(8, 16) || moovBytes.size <= moovHeaderSize) return null
        val timingRepairedChildren = Mp4FormatAndTimingHelper.repairVideoTimingInMoovIfNeeded(
            moovChildrenBytes = moovBytes.copyOfRange(moovHeaderSize, moovBytes.size),
            videoIntendedPtsUs = videoIntendedPtsUs,
            forceRepairCtts = forceRepairCtts
        )
        val workingChildrenData = timingRepairedChildren
        val workingStart = 0
        val workingEnd = workingChildrenData.size

        val stats = longArrayOf(-1L, 0L) // [0]=maxStcoOffset, [1]=totalUpgradeDelta
        if (!scanMoovStcoOffsets(workingChildrenData, workingStart, workingEnd, depth = 0, stats = stats)) {
            return null
        }
        val maxStco = stats[0]
        val maxUpgradeDelta = stats[1]
        val rawMoovChildrenSize = workingEnd.toLong()
        val tentativeNewMoovSize = 8L + rawMoovChildrenSize + maxUpgradeDelta
        val tentativeShift = (ftypLen + tentativeNewMoovSize) - oldMdatStart
        val upgradeStcoToCo64 = maxStco >= 0L && (maxStco + tentativeShift) > 0xFFFFFFFFL

        val newChildrenSize = computeMoovChildrenSize(
            data = workingChildrenData,
            start = workingStart,
            end = workingEnd,
            depth = 0,
            upgradeStcoToCo64 = upgradeStcoToCo64
        )
        if (newChildrenSize <= 0L || 8L + newChildrenSize > 128L * 1024L * 1024L) return null
        val newMoovSize = 8L + newChildrenSize
        val exactShift = (ftypLen + newMoovSize) - oldMdatStart

        val childrenOut = java.io.ByteArrayOutputStream(newChildrenSize.toInt())
        if (!writeRewrittenMoovChildren(
                data = workingChildrenData,
                start = workingStart,
                end = workingEnd,
                depth = 0,
                shiftDelta = exactShift,
                upgradeStcoToCo64 = upgradeStcoToCo64,
                out = childrenOut
            )
        ) {
            return null
        }
        if (childrenOut.size().toLong() != newChildrenSize) return null

        val finalOut = java.io.ByteArrayOutputStream(newMoovSize.toInt())
        writeUInt32(finalOut, newMoovSize)
        finalOut.write(byteArrayOf('m'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte()))
        finalOut.write(childrenOut.toByteArray())
        return finalOut.toByteArray()
    }

    private fun scanMoovStcoOffsets(
        data: ByteArray,
        start: Int,
        end: Int,
        depth: Int,
        stats: LongArray
    ): Boolean {
        if (depth > 8) return false
        var pos = start
        while (pos + 8 <= end) {
            val size32 = readUInt32(data, pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            var hdrSize = 8
            var boxSize = size32
            if (size32 == 1L) {
                if (pos + 16 > end) return false
                hdrSize = 16
                boxSize = readInt64(data, pos + 8)
            } else if (size32 == 0L) {
                boxSize = (end - pos).toLong()
            }
            if (boxSize < hdrSize || pos.toLong() + boxSize > end.toLong()) return false
            val boxEnd = pos + boxSize.toInt()
            when (type) {
                "trak", "mdia", "minf", "stbl" -> {
                    if (!scanMoovStcoOffsets(data, pos + hdrSize, boxEnd, depth + 1, stats)) return false
                }
                "stco" -> {
                    val bodyStart = pos + hdrSize
                    if (bodyStart + 8 > boxEnd) return false
                    val entryCount = readUInt32(data, bodyStart + 4)
                    if (bodyStart + 8L + entryCount * 4L > boxEnd.toLong()) return false
                    for (i in 0 until entryCount.toInt()) {
                        val off = readUInt32(data, bodyStart + 8 + i * 4)
                        if (off > stats[0]) stats[0] = off
                    }
                    stats[1] += entryCount * 4L
                }
            }
            pos = boxEnd
        }
        return pos == end
    }

    private fun computeMoovChildrenSize(
        data: ByteArray,
        start: Int,
        end: Int,
        depth: Int,
        upgradeStcoToCo64: Boolean
    ): Long {
        if (depth > 8) return -1L
        var pos = start
        var total = 0L
        while (pos + 8 <= end) {
            val size32 = readUInt32(data, pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            var hdrSize = 8
            var boxSize = size32
            if (size32 == 1L) {
                if (pos + 16 > end) return -1L
                hdrSize = 16
                boxSize = readInt64(data, pos + 8)
            } else if (size32 == 0L) {
                boxSize = (end - pos).toLong()
            }
            if (boxSize < hdrSize || pos.toLong() + boxSize > end.toLong()) return -1L
            val boxEnd = pos + boxSize.toInt()
            total += when (type) {
                "trak", "mdia", "minf", "stbl" -> {
                    val subSize = computeMoovChildrenSize(data, pos + hdrSize, boxEnd, depth + 1, upgradeStcoToCo64)
                    if (subSize < 0L) return -1L
                    8L + subSize
                }
                "stco" -> {
                    val bodyStart = pos + hdrSize
                    if (bodyStart + 8 > boxEnd) return -1L
                    val entryCount = readUInt32(data, bodyStart + 4)
                    if (upgradeStcoToCo64) 16L + entryCount * 8L else 16L + entryCount * 4L
                }
                "co64" -> {
                    val bodyStart = pos + hdrSize
                    if (bodyStart + 8 > boxEnd) return -1L
                    val entryCount = readUInt32(data, bodyStart + 4)
                    16L + entryCount * 8L
                }
                else -> (boxEnd - pos).toLong()
            }
            pos = boxEnd
        }
        return if (pos == end) total else -1L
    }

    private fun writeRewrittenMoovChildren(
        data: ByteArray,
        start: Int,
        end: Int,
        depth: Int,
        shiftDelta: Long,
        upgradeStcoToCo64: Boolean,
        out: java.io.ByteArrayOutputStream
    ): Boolean {
        if (depth > 8) return false
        var pos = start
        while (pos + 8 <= end) {
            val size32 = readUInt32(data, pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            var hdrSize = 8
            var boxSize = size32
            if (size32 == 1L) {
                if (pos + 16 > end) return false
                hdrSize = 16
                boxSize = readInt64(data, pos + 8)
            } else if (size32 == 0L) {
                boxSize = (end - pos).toLong()
            }
            if (boxSize < hdrSize || pos.toLong() + boxSize > end.toLong()) return false
            val boxEnd = pos + boxSize.toInt()
            when (type) {
                "trak", "mdia", "minf", "stbl" -> {
                    val subOut = java.io.ByteArrayOutputStream()
                    if (!writeRewrittenMoovChildren(
                            data,
                            pos + hdrSize,
                            boxEnd,
                            depth + 1,
                            shiftDelta,
                            upgradeStcoToCo64,
                            subOut
                        )
                    ) {
                        return false
                    }
                    writeUInt32(out, 8L + subOut.size())
                    out.write(type.toByteArray(Charsets.US_ASCII))
                    out.write(subOut.toByteArray())
                }
                "stco" -> {
                    val bodyStart = pos + hdrSize
                    if (bodyStart + 8 > boxEnd) return false
                    val entryCount = readUInt32(data, bodyStart + 4)
                    if (bodyStart + 8L + entryCount * 4L > boxEnd.toLong()) return false
                    if (upgradeStcoToCo64) {
                        writeUInt32(out, 16L + entryCount * 8L)
                        out.write(byteArrayOf('c'.code.toByte(), 'o'.code.toByte(), '6'.code.toByte(), '4'.code.toByte()))
                        out.write(data, bodyStart, 8)
                        for (i in 0 until entryCount.toInt()) {
                            val shifted = readUInt32(data, bodyStart + 8 + i * 4) + shiftDelta
                            if (shifted < 0L) return false
                            writeInt64(out, shifted)
                        }
                    } else {
                        writeUInt32(out, 16L + entryCount * 4L)
                        out.write(byteArrayOf('s'.code.toByte(), 't'.code.toByte(), 'c'.code.toByte(), 'o'.code.toByte()))
                        out.write(data, bodyStart, 8)
                        for (i in 0 until entryCount.toInt()) {
                            val shifted = readUInt32(data, bodyStart + 8 + i * 4) + shiftDelta
                            if (shifted !in 0L..0xFFFFFFFFL) return false
                            writeUInt32(out, shifted)
                        }
                    }
                }
                "co64" -> {
                    val bodyStart = pos + hdrSize
                    if (bodyStart + 8 > boxEnd) return false
                    val entryCount = readUInt32(data, bodyStart + 4)
                    if (bodyStart + 8L + entryCount * 8L > boxEnd.toLong()) return false
                    writeUInt32(out, 16L + entryCount * 8L)
                    out.write(byteArrayOf('c'.code.toByte(), 'o'.code.toByte(), '6'.code.toByte(), '4'.code.toByte()))
                    out.write(data, bodyStart, 8)
                    for (i in 0 until entryCount.toInt()) {
                        val shifted = readInt64(data, bodyStart + 8 + i * 8) + shiftDelta
                        if (shifted < 0L) return false
                        writeInt64(out, shifted)
                    }
                }
                else -> out.write(data, pos, boxEnd - pos)
            }
            pos = boxEnd
        }
        return pos == end
    }

    private fun readUInt32(buf: ByteArray, off: Int): Long {
        return ((buf[off].toLong() and 0xFF) shl 24) or
            ((buf[off + 1].toLong() and 0xFF) shl 16) or
            ((buf[off + 2].toLong() and 0xFF) shl 8) or
            (buf[off + 3].toLong() and 0xFF)
    }

    private fun readInt64(buf: ByteArray, off: Int): Long {
        return ((buf[off].toLong() and 0xFF) shl 56) or
            ((buf[off + 1].toLong() and 0xFF) shl 48) or
            ((buf[off + 2].toLong() and 0xFF) shl 40) or
            ((buf[off + 3].toLong() and 0xFF) shl 32) or
            ((buf[off + 4].toLong() and 0xFF) shl 24) or
            ((buf[off + 5].toLong() and 0xFF) shl 16) or
            ((buf[off + 6].toLong() and 0xFF) shl 8) or
            (buf[off + 7].toLong() and 0xFF)
    }

    private fun writeUInt32(out: java.io.ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    private fun writeInt64(out: java.io.ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 56) and 0xFF).toInt())
        out.write(((value ushr 48) and 0xFF).toInt())
        out.write(((value ushr 40) and 0xFF).toInt())
        out.write(((value ushr 32) and 0xFF).toInt())
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    fun hasPlayableMediaTrack(file: File, expectedExt: String? = null): Boolean {
        if (!file.exists() || file.length() < 512L) return false
        if (containsEncryptedMp4Track(file)) return false
        when (expectedExt?.lowercase()) {
            "mp4", "m4a", "m4v" -> {
                if (!looksLikeMp4File(file)) return false
                if (!hasValidLargeMp4Container(file)) return false
            }
            "webm" -> if (!looksLikeWebmFile(file)) return false
            "ts" -> if (!looksLikeMpegTsFile(file)) return false
        }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var targetTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    targetTrack = i
                    break
                } else if (targetTrack < 0 && mime.startsWith("audio/")) {
                    targetTrack = i
                }
            }
            if (targetTrack >= 0) {
                val trackFormat = extractor.getTrackFormat(targetTrack)
                val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    trackFormat.getLong(MediaFormat.KEY_DURATION)
                } else {
                    readDurationMs(file) * 1000L
                }
                extractor.selectTrack(targetTrack)
                var sampleBuf = ByteBuffer.allocate(1024 * 1024)
                val firstSampleSize = readSampleSafe(extractor, sampleBuf) { grown -> sampleBuf = grown }
                if (firstSampleSize > 0) {
                    val checkMidpointSeek = expectedExt?.lowercase() in setOf("mp4", "m4a", "m4v", "webm") &&
                        durationUs >= 10_000_000L
                    if (checkMidpointSeek) {
                        extractor.seekTo(durationUs / 2L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        if (extractor.sampleTrackIndex < 0) return false
                        val midSampleSize = readSampleSafe(extractor, sampleBuf) { grown -> sampleBuf = grown }
                        if (midSampleSize <= 0) return false
                        if (file.length() > 0xFFFFFFFFL && durationUs >= 20_000_000L) {
                            extractor.seekTo((durationUs * 95L) / 100L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                            if (extractor.sampleTrackIndex < 0) return false
                            val tailSampleSize = readSampleSafe(extractor, sampleBuf) { grown -> sampleBuf = grown }
                            if (tailSampleSize <= 0) return false
                        }
                    }
                    return true
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { extractor.release() }
        }
        return false
    }

    fun compareSourceAndUriHeadTail(context: Context, sourceFile: File, savedUri: Uri): String? {
        val expectedSize = sourceFile.length()
        if (expectedSize <= 0L) return "Source file is empty"
        val resolver = context.contentResolver

        val reportedLen = runCatching {
            resolver.openAssetFileDescriptor(savedUri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        if (reportedLen >= 0L && reportedLen != expectedSize) {
            return "Saved file size mismatch ($reportedLen of $expectedSize B)"
        }

        val chunkLen = minOf(4096L, expectedSize).toInt()
        val maxStart = (expectedSize - chunkLen).coerceAtLeast(0L)
        val probeOffsets = buildList {
            add(0L)
            if (maxStart > chunkLen * 4L) {
                for (pct in intArrayOf(15, 30, 50, 70, 85)) {
                    val off = ((maxStart * pct) / 100L).coerceIn(1L, maxStart - 1L)
                    if (off !in this) add(off)
                }
            }
            if (maxStart > 0L && maxStart !in this) add(maxStart)
        }
        val expectedChunks = ArrayList<Pair<Long, ByteArray>>(probeOffsets.size)
        RandomAccessFile(sourceFile, "r").use { raf ->
            for (off in probeOffsets) {
                val buf = ByteArray(chunkLen)
                raf.seek(off)
                raf.readFully(buf)
                expectedChunks.add(off to buf)
            }
        }
        val srcHead = expectedChunks.first().second

        val pfd = runCatching { resolver.openFileDescriptor(savedUri, "r") }.getOrNull()
        if (pfd != null) {
            val statLen = pfd.statSize
            if (statLen >= 0L && statLen != expectedSize) {
                runCatching { pfd.close() }
                return "Saved descriptor size mismatch ($statLen of $expectedSize B)"
            }
            val nonSeekable = android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { fis ->
                val ch = fis.channel
                val seekOk = runCatching {
                    ch.position(0L)
                    true
                }.getOrDefault(false)
                if (!seekOk) {
                    true
                } else {
                    for ((idx, pair) in expectedChunks.withIndex()) {
                        val (off, expectedBytes) = pair
                        val probeBuf = ByteBuffer.allocate(chunkLen)
                        ch.position(off)
                        while (probeBuf.hasRemaining()) {
                            if (ch.read(probeBuf) < 0) break
                        }
                        if (probeBuf.position() != chunkLen || !expectedBytes.contentEquals(probeBuf.array())) {
                            return when {
                                idx == 0 -> "Storage corrupted file header bytes"
                                off == maxStart -> "Storage corrupted end of file bytes"
                                else -> "Storage corrupted file data at ${((off * 100L) / expectedSize)}%"
                            }
                        }
                    }
                    false
                }
            }
            if (nonSeekable) {
                val dstHead = ByteArray(chunkLen)
                val read = resolver.openInputStream(savedUri)?.use { inp ->
                    var off = 0
                    while (off < chunkLen) {
                        val r = inp.read(dstHead, off, chunkLen - off)
                        if (r <= 0) break
                        off += r
                    }
                    off
                } ?: return "Cannot open saved file for read verification"
                if (read != chunkLen || !srcHead.contentEquals(dstHead)) {
                    return "Storage corrupted file header bytes"
                }
            }
        } else {
            val dstHead = ByteArray(chunkLen)
            val read = resolver.openInputStream(savedUri)?.use { inp ->
                var off = 0
                while (off < chunkLen) {
                    val r = inp.read(dstHead, off, chunkLen - off)
                    if (r <= 0) break
                    off += r
                }
                off
            } ?: return "Cannot open saved file for read verification"
            if (read != chunkLen || !srcHead.contentEquals(dstHead)) {
                return "Storage corrupted file header bytes"
            }
        }
        return null
    }

    fun verifySavedMediaUri(
        context: Context,
        savedUri: Uri,
        sourceFile: File,
        expectedExt: String
    ): String? {
        compareSourceAndUriHeadTail(context, sourceFile, savedUri)?.let { return it }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, savedUri, null)
            var targetTrack = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    targetTrack = i
                    break
                } else if (targetTrack < 0 && mime.startsWith("audio/")) {
                    targetTrack = i
                }
            }
            if (targetTrack < 0) {
                return "No playable track found in saved file"
            }
            val trackFormat = extractor.getTrackFormat(targetTrack)
            val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(context, savedUri)
                    (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
                } catch (_: Exception) {
                    0L
                } finally {
                    runCatching { r.release() }
                }
            }
            extractor.selectTrack(targetTrack)
            var sampleBuf = ByteBuffer.allocate(1024 * 1024)
            val firstSampleSize = readSampleSafe(extractor, sampleBuf) { grown -> sampleBuf = grown }
            if (firstSampleSize <= 0) {
                return "Saved file has no readable media samples"
            }
            val checkMidpointSeek = expectedExt.lowercase() in setOf("mp4", "m4a", "m4v", "webm") &&
                durationUs >= 10_000_000L
            if (checkMidpointSeek) {
                val checkpoints = if (sourceFile.length() > 0xFFFFFFFFL && durationUs >= 20_000_000L) {
                    intArrayOf(25, 50, 75, 95)
                } else {
                    intArrayOf(50)
                }
                for (pct in checkpoints) {
                    extractor.seekTo((durationUs * pct.toLong()) / 100L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    if (extractor.sampleTrackIndex < 0) {
                        return if (pct >= 90 && sourceFile.length() > 0xFFFFFFFFL) {
                            "Saved file cannot seek past 4 GB boundary"
                        } else {
                            "Saved file cannot seek to $pct%"
                        }
                    }
                    val sampleSize = readSampleSafe(extractor, sampleBuf) { grown -> sampleBuf = grown }
                    if (sampleSize <= 0) {
                        return if (pct >= 90 && sourceFile.length() > 0xFFFFFFFFL) {
                            "Saved file sample past 4 GB boundary unreadable"
                        } else {
                            "Saved file sample at $pct% unreadable"
                        }
                    }
                }
            }
            return null
        } catch (t: Throwable) {
            return "Saved file failed container check: ${t.message ?: t.javaClass.simpleName}"
        } finally {
            runCatching { extractor.release() }
        }
    }
}
