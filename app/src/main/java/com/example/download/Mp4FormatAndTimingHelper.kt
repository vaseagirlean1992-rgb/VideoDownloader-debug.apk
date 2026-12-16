package com.example.download

import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToLong

internal object Mp4FormatAndTimingHelper {

    data class H264SpsInfo(
        val codedWidth: Int,
        val codedHeight: Int,
        val croppedWidth: Int,
        val croppedHeight: Int,
        val cropLeftPx: Int,
        val cropRightPx: Int,
        val cropTopPx: Int,
        val cropBottomPx: Int
    )

    data class VideoTimingTables(
        val sttsEntries: List<Pair<Long, Long>>, // (sampleCount, sampleDeltaTicks)
        val cttsEntries: List<Pair<Long, Long>>, // (sampleCount, unsignedOffsetTicks)
        val mediaTimeOffsetTicks: Long
    )

    class LongArrayBuilder(initialCapacity: Int = 4096) {
        private var data = LongArray(initialCapacity.coerceAtLeast(16))
        var size: Int = 0
            private set

        fun append(value: Long) {
            if (size >= data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        fun toArray(): LongArray = data.copyOf(size)
    }

    /**
     * Computes additive timestamp shifts (videoShiftUs, audioShiftUs) so earliest displayable
     * video and audio frames align cleanly at [targetAnchorUs] without clamping leading samples.
     */
    fun computeInitialTrackShifts(
        vMinPtsUs: Long?,
        aMinPtsUs: Long?,
        targetAnchorUs: Long = 250_000L
    ): Pair<Long, Long> {
        return when {
            vMinPtsUs != null && aMinPtsUs != null -> {
                if (abs(vMinPtsUs - aMinPtsUs) <= 2_000_000L) {
                    val sharedShift = targetAnchorUs - minOf(vMinPtsUs, aMinPtsUs)
                    sharedShift to sharedShift
                } else {
                    (targetAnchorUs - vMinPtsUs) to (targetAnchorUs - aMinPtsUs)
                }
            }
            vMinPtsUs != null -> (targetAnchorUs - vMinPtsUs) to 0L
            aMinPtsUs != null -> 0L to (targetAnchorUs - aMinPtsUs)
            else -> 0L to 0L
        }
    }

    /**
     * Parses H.264 Sequence Parameter Set (SPS) from Annex-B bytes, raw NAL bytes, or avcC config
     * to extract true coded vs frame-cropped dimensions.
     */
    fun parseH264SpsCropInfo(csdBytes: ByteArray): H264SpsInfo? {
        val nalPayload = extractFirstH264SpsNal(csdBytes) ?: return null
        val rbsp = stripEmulationPreventionBytes(nalPayload)
        if (rbsp.size < 4) return null
        val reader = BitReader(rbsp)
        return try {
            reader.skipBits(8) // forbidden_zero_bit + nal_ref_idc + nal_unit_type
            val profileIdc = reader.readBits(8)
            reader.skipBits(16) // constraint flags + level_idc
            reader.readUe() // seq_parameter_set_id

            var chromaFormatIdc = 1
            var separateColourPlane = false
            if (profileIdc == 100 || profileIdc == 110 || profileIdc == 122 || profileIdc == 244 ||
                profileIdc == 44 || profileIdc == 83 || profileIdc == 86 || profileIdc == 118 ||
                profileIdc == 128 || profileIdc == 138 || profileIdc == 139 || profileIdc == 134 || profileIdc == 135
            ) {
                chromaFormatIdc = reader.readUe()
                if (chromaFormatIdc == 3) {
                    separateColourPlane = reader.readBit() == 1
                }
                reader.readUe() // bit_depth_luma_minus8
                reader.readUe() // bit_depth_chroma_minus8
                reader.skipBits(1) // qpprime_y_zero_transform_bypass_flag
                val seqScalingMatrixPresent = reader.readBit()
                if (seqScalingMatrixPresent == 1) {
                    val count = if (chromaFormatIdc != 3) 8 else 12
                    for (i in 0 until count) {
                        if (reader.readBit() == 1) {
                            val listSize = if (i < 6) 16 else 64
                            var lastScale = 8
                            var nextScale = 8
                            for (j in 0 until listSize) {
                                if (nextScale != 0) {
                                    val deltaScale = reader.readSe()
                                    nextScale = (lastScale + deltaScale + 256) and 0xFF
                                }
                                lastScale = if (nextScale == 0) lastScale else nextScale
                            }
                        }
                    }
                }
            }

            reader.readUe() // log2_max_frame_num_minus4
            val picOrderCntType = reader.readUe()
            if (picOrderCntType == 0) {
                reader.readUe() // log2_max_pic_order_cnt_lsb_minus4
            } else if (picOrderCntType == 1) {
                reader.skipBits(1) // delta_pic_order_always_zero_flag
                reader.readSe() // offset_for_non_ref_pic
                reader.readSe() // offset_for_top_to_bottom_field
                val cycleLen = reader.readUe().coerceIn(0, 256)
                for (i in 0 until cycleLen) {
                    reader.readSe()
                }
            }

            reader.readUe() // max_num_ref_frames
            reader.skipBits(1) // gaps_in_frame_num_value_allowed_flag
            val picWidthInMbsMinus1 = reader.readUe()
            val picHeightInMapUnitsMinus1 = reader.readUe()
            val frameMbsOnlyFlag = reader.readBit()
            if (frameMbsOnlyFlag == 0) {
                reader.skipBits(1) // mb_adaptive_frame_field_flag
            }
            reader.skipBits(1) // direct_8x8_inference_flag
            val frameCroppingFlag = reader.readBit()
            var cropLeft = 0
            var cropRight = 0
            var cropTop = 0
            var cropBottom = 0
            if (frameCroppingFlag == 1) {
                cropLeft = reader.readUe()
                cropRight = reader.readUe()
                cropTop = reader.readUe()
                cropBottom = reader.readUe()
            }

            val codedWidth = (picWidthInMbsMinus1 + 1) * 16
            val codedHeight = (2 - frameMbsOnlyFlag) * (picHeightInMapUnitsMinus1 + 1) * 16
            val chromaArrayType = if (separateColourPlane) 0 else chromaFormatIdc
            val cropUnitX: Int
            val cropUnitY: Int
            if (chromaArrayType == 0) {
                cropUnitX = 1
                cropUnitY = 2 - frameMbsOnlyFlag
            } else {
                val subWidthC = if (chromaFormatIdc == 3) 1 else 2
                val subHeightC = if (chromaFormatIdc == 1) 2 else 1
                cropUnitX = subWidthC
                cropUnitY = subHeightC * (2 - frameMbsOnlyFlag)
            }
            val cropLeftPx = cropLeft * cropUnitX
            val cropRightPx = cropRight * cropUnitX
            val cropTopPx = cropTop * cropUnitY
            val cropBottomPx = cropBottom * cropUnitY
            val croppedWidth = codedWidth - cropLeftPx - cropRightPx
            val croppedHeight = codedHeight - cropTopPx - cropBottomPx
            if (codedWidth <= 0 || codedHeight <= 0 || croppedWidth <= 0 || croppedHeight <= 0) {
                null
            } else {
                H264SpsInfo(
                    codedWidth = codedWidth,
                    codedHeight = codedHeight,
                    croppedWidth = croppedWidth,
                    croppedHeight = croppedHeight,
                    cropLeftPx = cropLeftPx,
                    cropRightPx = cropRightPx,
                    cropTopPx = cropTopPx,
                    cropBottomPx = cropBottomPx
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Resolves exact cropped visible video dimensions from [format] (H.264 SPS + MediaFormat crop keys)
     * and returns a clean MediaFormat for MediaMuxer without coded padding mismatch or raw surface crop keys.
     */
    fun inspectAndSanitizeVideoFormat(origFormat: MediaFormat): MediaFormat {
        val mime = origFormat.getString(MediaFormat.KEY_MIME) ?: return origFormat
        if (!mime.startsWith("video/")) return origFormat

        val origW = if (origFormat.containsKey(MediaFormat.KEY_WIDTH)) origFormat.getInteger(MediaFormat.KEY_WIDTH) else 0
        val origH = if (origFormat.containsKey(MediaFormat.KEY_HEIGHT)) origFormat.getInteger(MediaFormat.KEY_HEIGHT) else 0

        val csd0Bytes = origFormat.getByteBuffer("csd-0")?.let { buf ->
            val dup = buf.duplicate()
            ByteArray(dup.remaining()).also { dup.get(it) }
        }
        val spsInfo = if (mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) && csd0Bytes != null) {
            parseH264SpsCropInfo(csd0Bytes)
        } else null

        val fmtCropW = if (origFormat.containsKey("crop-left") && origFormat.containsKey("crop-right")) {
            val l = origFormat.getInteger("crop-left")
            val r = origFormat.getInteger("crop-right")
            if (l >= 0 && r >= l) (r - l + 1) else 0
        } else 0
        val fmtCropH = if (origFormat.containsKey("crop-top") && origFormat.containsKey("crop-bottom")) {
            val t = origFormat.getInteger("crop-top")
            val b = origFormat.getInteger("crop-bottom")
            if (t >= 0 && b >= t) (b - t + 1) else 0
        } else 0

        val targetW = when {
            spsInfo != null && spsInfo.croppedWidth in 16..8192 -> spsInfo.croppedWidth
            fmtCropW in 16..8192 && (origW <= 0 || fmtCropW <= origW) -> fmtCropW
            else -> origW
        }
        val targetH = when {
            spsInfo != null && spsInfo.croppedHeight in 16..8192 -> spsInfo.croppedHeight
            fmtCropH in 16..8192 && (origH <= 0 || fmtCropH <= origH) -> fmtCropH
            else -> origH
        }
        if (targetW <= 0 || targetH <= 0) return origFormat

        val clean = MediaFormat.createVideoFormat(mime, targetW, targetH)
        for (csdKey in arrayOf("csd-0", "csd-1", "csd-2")) {
            if (origFormat.containsKey(csdKey)) {
                origFormat.getByteBuffer(csdKey)?.let { buf ->
                    val dup = buf.duplicate()
                    val copy = ByteArray(dup.remaining())
                    dup.get(copy)
                    clean.setByteBuffer(csdKey, ByteBuffer.wrap(copy))
                }
            }
        }
        if (origFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
            val floatFps = runCatching { origFormat.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
            if (floatFps != null) {
                clean.setFloat(MediaFormat.KEY_FRAME_RATE, floatFps)
            } else {
                runCatching { origFormat.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrNull()?.let { intFps ->
                    clean.setInteger(MediaFormat.KEY_FRAME_RATE, intFps)
                }
            }
        }
        val intKeys = arrayOf(
            MediaFormat.KEY_BIT_RATE,
            MediaFormat.KEY_ROTATION,
            MediaFormat.KEY_COLOR_STANDARD,
            MediaFormat.KEY_COLOR_TRANSFER,
            MediaFormat.KEY_COLOR_RANGE,
            MediaFormat.KEY_PROFILE,
            MediaFormat.KEY_LEVEL,
            MediaFormat.KEY_MAX_INPUT_SIZE
        )
        for (key in intKeys) {
            if (origFormat.containsKey(key)) {
                runCatching { clean.setInteger(key, origFormat.getInteger(key)) }
            }
        }
        // Only keep display-width / display-height if it differs genuinely from coded size (e.g. anamorphic SAR),
        // never if extractor stamped coded uncropped height (816/1088) onto display-height.
        if (origFormat.containsKey("display-width") && origFormat.containsKey("display-height")) {
            val dw = runCatching { origFormat.getInteger("display-width") }.getOrDefault(0)
            val dh = runCatching { origFormat.getInteger("display-height") }.getOrDefault(0)
            val matchesCodedPadding = spsInfo != null && dw == spsInfo.codedWidth && dh == spsInfo.codedHeight &&
                (spsInfo.croppedWidth != dw || spsInfo.croppedHeight != dh)
            if (dw > 0 && dh > 0 && !matchesCodedPadding) {
                clean.setInteger("display-width", dw)
                clean.setInteger("display-height", dh)
            }
        }
        return clean
    }

    /**
     * Resolves visible (width, height) pair for discontinuity compatibility comparison.
     */
    fun extractVisibleVideoDimensions(format: MediaFormat): Pair<Int, Int> {
        val sanitized = inspectAndSanitizeVideoFormat(format)
        val w = if (sanitized.containsKey(MediaFormat.KEY_WIDTH)) sanitized.getInteger(MediaFormat.KEY_WIDTH) else 0
        val h = if (sanitized.containsKey(MediaFormat.KEY_HEIGHT)) sanitized.getInteger(MediaFormat.KEY_HEIGHT) else 0
        return w to h
    }

    /**
     * Computes exact non-drifting MP4 stts + version-0 ctts + edts offset tables for an out-of-order
     * (B-frame) video track given intended presentation timestamps in decode order.
     */
    fun computeVideoTimingTables(
        intendedPtsUs: LongArray,
        timescale: Int
    ): VideoTimingTables? {
        val n = intendedPtsUs.size
        if (n < 2 || timescale <= 0) return null
        var hasOutOfOrder = false
        var runningMax = intendedPtsUs[0]
        for (i in 1 until n) {
            if (intendedPtsUs[i] < runningMax) {
                hasOutOfOrder = true
                break
            }
            if (intendedPtsUs[i] > runningMax) runningMax = intendedPtsUs[i]
        }
        if (!hasOutOfOrder) return null

        val sortedPts = intendedPtsUs.copyOf().also { it.sort() }
        val originUs = sortedPts[0]
        val dtsTicks = LongArray(n)
        val ptsTicksNoBias = LongArray(n)
        for (i in 0 until n) {
            dtsTicks[i] = ((sortedPts[i] - originUs).toDouble() * timescale / 1_000_000.0).roundToLong()
            if (i > 0 && dtsTicks[i] <= dtsTicks[i - 1]) {
                dtsTicks[i] = dtsTicks[i - 1] + 1L
            }
            ptsTicksNoBias[i] = ((intendedPtsUs[i] - originUs).toDouble() * timescale / 1_000_000.0).roundToLong()
        }

        var minDiff = 0L
        var minPtsTick = Long.MAX_VALUE
        for (i in 0 until n) {
            val diff = ptsTicksNoBias[i] - dtsTicks[i]
            if (diff < minDiff) minDiff = diff
            if (ptsTicksNoBias[i] < minPtsTick) minPtsTick = ptsTicksNoBias[i]
        }
        val biasTicks = (-minDiff).coerceAtLeast(0L)

        val sttsEntries = ArrayList<Pair<Long, Long>>()
        var curDelta = (dtsTicks[1] - dtsTicks[0]).coerceAtLeast(1L)
        var curDeltaCount = 0L
        val nonZeroDeltas = ArrayList<Long>(minOf(n, 64))
        for (i in 0 until n) {
            val d = if (i < n - 1) {
                (dtsTicks[i + 1] - dtsTicks[i]).coerceAtLeast(1L).also {
                    if (nonZeroDeltas.size < 64) nonZeroDeltas.add(it)
                }
            } else {
                curDelta
            }
            if (curDeltaCount == 0L) {
                curDelta = d
                curDeltaCount = 1L
            } else if (d == curDelta) {
                curDeltaCount++
            } else {
                sttsEntries.add(curDeltaCount to curDelta)
                curDelta = d
                curDeltaCount = 1L
            }
        }
        if (curDeltaCount > 0L) {
            sttsEntries.add(curDeltaCount to curDelta)
        }

        val cttsEntries = ArrayList<Pair<Long, Long>>()
        var curOff = (ptsTicksNoBias[0] + biasTicks - dtsTicks[0]).coerceAtLeast(0L)
        var curOffCount = 1L
        for (i in 1 until n) {
            val off = (ptsTicksNoBias[i] + biasTicks - dtsTicks[i]).coerceAtLeast(0L)
            if (off == curOff) {
                curOffCount++
            } else {
                cttsEntries.add(curOffCount to curOff)
                curOff = off
                curOffCount = 1L
            }
        }
        cttsEntries.add(curOffCount to curOff)

        val mediaTimeOffset = (minPtsTick + biasTicks).coerceAtLeast(0L)
        return VideoTimingTables(
            sttsEntries = sttsEntries,
            cttsEntries = cttsEntries,
            mediaTimeOffsetTicks = mediaTimeOffset
        )
    }

    /**
     * Repairs stts + ctts + edts/elst inside raw moov children bytes for the first video track
     * when MediaMuxer clamped B-frames or omitted the ctts composition-offset atom.
     */
    fun repairVideoTimingInMoovIfNeeded(
        moovChildrenBytes: ByteArray,
        videoIntendedPtsUs: LongArray?,
        forceRepairCtts: Boolean
    ): ByteArray {
        if (videoIntendedPtsUs == null || videoIntendedPtsUs.size < 4) return moovChildrenBytes
        val topBoxes = parseChildBoxes(moovChildrenBytes, 0, moovChildrenBytes.size) ?: return moovChildrenBytes
        val out = ByteArrayOutputStream(moovChildrenBytes.size + 4096)
        var mvhdTimescale = 1000L
        for (box in topBoxes) {
            if (box.type == "mvhd") {
                mvhdTimescale = parseMvhdTimescale(moovChildrenBytes, box.bodyStart, box.end).coerceAtLeast(1L)
                break
            }
        }
        var patched = false
        for (box in topBoxes) {
            if (!patched && box.type == "trak") {
                val rewrittenTrak = tryPatchVideoTrak(
                    data = moovChildrenBytes,
                    start = box.bodyStart,
                    end = box.end,
                    mvhdTimescale = mvhdTimescale,
                    intendedPtsUs = videoIntendedPtsUs,
                    forceRepairCtts = forceRepairCtts
                )
                if (rewrittenTrak != null) {
                    writeContainerBox(out, "trak", rewrittenTrak)
                    patched = true
                    continue
                }
            }
            out.write(moovChildrenBytes, box.start, box.end - box.start)
        }
        return if (patched) out.toByteArray() else moovChildrenBytes
    }

    private data class BoxSlice(
        val type: String,
        val start: Int,
        val bodyStart: Int,
        val end: Int
    )

    private fun parseChildBoxes(data: ByteArray, start: Int, end: Int): List<BoxSlice>? {
        val list = ArrayList<BoxSlice>()
        var pos = start
        while (pos + 8 <= end) {
            val size32 = readU32(data, pos)
            val type = String(data, pos + 4, 4, Charsets.US_ASCII)
            var hdr = 8
            var boxSize = size32
            if (size32 == 1L) {
                if (pos + 16 > end) return null
                hdr = 16
                boxSize = readI64(data, pos + 8)
            } else if (size32 == 0L) {
                boxSize = (end - pos).toLong()
            }
            if (boxSize < hdr || pos.toLong() + boxSize > end.toLong()) return null
            val boxEnd = pos + boxSize.toInt()
            list.add(BoxSlice(type, pos, pos + hdr, boxEnd))
            pos = boxEnd
        }
        return if (pos == end) list else null
    }

    private fun tryPatchVideoTrak(
        data: ByteArray,
        start: Int,
        end: Int,
        mvhdTimescale: Long,
        intendedPtsUs: LongArray,
        forceRepairCtts: Boolean
    ): ByteArray? {
        val children = parseChildBoxes(data, start, end) ?: return null
        val mdiaBox = children.firstOrNull { it.type == "mdia" } ?: return null
        val mdiaChildren = parseChildBoxes(data, mdiaBox.bodyStart, mdiaBox.end) ?: return null
        val hdlrBox = mdiaChildren.firstOrNull { it.type == "hdlr" } ?: return null
        if (!isVideoHdlr(data, hdlrBox.bodyStart, hdlrBox.end)) return null

        val mdhdBox = mdiaChildren.firstOrNull { it.type == "mdhd" } ?: return null
        val mdhdTimescale = parseMdhdTimescale(data, mdhdBox.bodyStart, mdhdBox.end)
        if (mdhdTimescale <= 0L || mdhdTimescale > Int.MAX_VALUE) return null

        val minfBox = mdiaChildren.firstOrNull { it.type == "minf" } ?: return null
        val minfChildren = parseChildBoxes(data, minfBox.bodyStart, minfBox.end) ?: return null
        val stblBox = minfChildren.firstOrNull { it.type == "stbl" } ?: return null
        val stblChildren = parseChildBoxes(data, stblBox.bodyStart, stblBox.end) ?: return null

        val cttsBox = stblChildren.firstOrNull { it.type == "ctts" }
        val sttsBox = stblChildren.firstOrNull { it.type == "stts" }
        val existingCttsDegenerate = cttsBox != null && isSingleConstantEntryTable(data, cttsBox.bodyStart, cttsBox.end)
        val existingSttsCompressed = sttsBox != null && hasSubMillisecondDeltaInStts(data, sttsBox.bodyStart, sttsBox.end)
        if (cttsBox != null && !forceRepairCtts && !existingCttsDegenerate && !existingSttsCompressed) {
            return null
        }

        val stszBox = stblChildren.firstOrNull { it.type == "stsz" } ?: return null
        val stszSampleCount = parseStszSampleCount(data, stszBox.bodyStart, stszBox.end)
        if (stszSampleCount != intendedPtsUs.size) return null

        val tables = computeVideoTimingTables(intendedPtsUs, mdhdTimescale.toInt()) ?: return null

        val stblOut = ByteArrayOutputStream()
        var wroteCtts = false
        for (sb in stblChildren) {
            when (sb.type) {
                "stts" -> {
                    writeSttsBox(stblOut, tables.sttsEntries)
                    if (!wroteCtts) {
                        writeCttsBox(stblOut, tables.cttsEntries)
                        wroteCtts = true
                    }
                }
                "ctts" -> {
                    if (!wroteCtts) {
                        writeCttsBox(stblOut, tables.cttsEntries)
                        wroteCtts = true
                    }
                }
                else -> stblOut.write(data, sb.start, sb.end - sb.start)
            }
        }
        if (!wroteCtts) {
            writeCttsBox(stblOut, tables.cttsEntries)
        }
        val newStblBytes = stblOut.toByteArray()

        val minfOut = ByteArrayOutputStream()
        for (mb in minfChildren) {
            if (mb.type == "stbl") {
                writeContainerBox(minfOut, "stbl", newStblBytes)
            } else {
                minfOut.write(data, mb.start, mb.end - mb.start)
            }
        }
        val newMinfBytes = minfOut.toByteArray()

        val mdiaOut = ByteArrayOutputStream()
        for (mb in mdiaChildren) {
            if (mb.type == "minf") {
                writeContainerBox(mdiaOut, "minf", newMinfBytes)
            } else {
                mdiaOut.write(data, mb.start, mb.end - mb.start)
            }
        }
        val newMdiaBytes = mdiaOut.toByteArray()

        val tkhdBox = children.firstOrNull { it.type == "tkhd" }
        val tkhdDuration = tkhdBox?.let { parseTkhdDuration(data, it.bodyStart, it.end) } ?: 0L
        val edtsBox = children.firstOrNull { it.type == "edts" }
        val totalTrackTicks = tables.sttsEntries.sumOf { it.first * it.second }
        val fallbackDurationMvhd = ((totalTrackTicks.toDouble() / mdhdTimescale.toDouble()) * mvhdTimescale.toDouble())
            .roundToLong()
            .coerceAtLeast(1L)
        val effectiveDurationMvhd = if (tkhdDuration > 0L) tkhdDuration else fallbackDurationMvhd
        val newEdtsBytes = if (tables.mediaTimeOffsetTicks > 0L) {
            if (edtsBox != null) {
                shiftElstMediaTimeInEdts(data, edtsBox.bodyStart, edtsBox.end, tables.mediaTimeOffsetTicks)
            } else {
                buildSingleEntryEdts(effectiveDurationMvhd, tables.mediaTimeOffsetTicks)
            }
        } else {
            null
        }

        val trakOut = ByteArrayOutputStream()
        var wroteEdts = false
        for (tb in children) {
            when (tb.type) {
                "edts" -> {
                    if (newEdtsBytes != null) {
                        writeContainerBox(trakOut, "edts", newEdtsBytes)
                    } else {
                        trakOut.write(data, tb.start, tb.end - tb.start)
                    }
                    wroteEdts = true
                }
                "mdia" -> {
                    if (!wroteEdts && newEdtsBytes != null) {
                        writeContainerBox(trakOut, "edts", newEdtsBytes)
                        wroteEdts = true
                    }
                    writeContainerBox(trakOut, "mdia", newMdiaBytes)
                }
                else -> trakOut.write(data, tb.start, tb.end - tb.start)
            }
        }
        return trakOut.toByteArray()
    }

    private fun isVideoHdlr(data: ByteArray, bodyStart: Int, bodyEnd: Int): Boolean {
        if (bodyStart + 12 > bodyEnd) return false
        return String(data, bodyStart + 8, 4, Charsets.US_ASCII) == "vide"
    }

    private fun parseMvhdTimescale(data: ByteArray, bodyStart: Int, bodyEnd: Int): Long {
        if (bodyStart + 4 > bodyEnd) return 1000L
        val version = data[bodyStart].toInt() and 0xFF
        val off = if (version == 1) bodyStart + 20 else bodyStart + 12
        return if (off + 4 <= bodyEnd) readU32(data, off) else 1000L
    }

    private fun parseMdhdTimescale(data: ByteArray, bodyStart: Int, bodyEnd: Int): Long {
        if (bodyStart + 4 > bodyEnd) return 0L
        val version = data[bodyStart].toInt() and 0xFF
        val off = if (version == 1) bodyStart + 20 else bodyStart + 12
        return if (off + 4 <= bodyEnd) readU32(data, off) else 0L
    }

    private fun parseTkhdDuration(data: ByteArray, bodyStart: Int, bodyEnd: Int): Long {
        if (bodyStart + 4 > bodyEnd) return 0L
        val version = data[bodyStart].toInt() and 0xFF
        return if (version == 1) {
            if (bodyStart + 36 <= bodyEnd) readI64(data, bodyStart + 28) else 0L
        } else {
            if (bodyStart + 24 <= bodyEnd) readU32(data, bodyStart + 20) else 0L
        }
    }

    private fun parseStszSampleCount(data: ByteArray, bodyStart: Int, bodyEnd: Int): Int {
        if (bodyStart + 12 > bodyEnd) return -1
        return readU32(data, bodyStart + 8).toInt()
    }

    private fun isSingleConstantEntryTable(data: ByteArray, bodyStart: Int, bodyEnd: Int): Boolean {
        if (bodyStart + 8 > bodyEnd) return false
        return readU32(data, bodyStart + 4) <= 1L
    }

    private fun hasSubMillisecondDeltaInStts(data: ByteArray, bodyStart: Int, bodyEnd: Int): Boolean {
        if (bodyStart + 8 > bodyEnd) return false
        val count = readU32(data, bodyStart + 4).toInt().coerceAtMost(4096)
        for (i in 0 until count) {
            val pos = bodyStart + 8 + i * 8
            if (pos + 8 > bodyEnd) break
            val delta = readU32(data, pos + 4)
            if (delta in 1L..5L) return true
        }
        return false
    }

    private fun shiftElstMediaTimeInEdts(
        data: ByteArray,
        bodyStart: Int,
        bodyEnd: Int,
        addMediaTimeTicks: Long
    ): ByteArray? {
        val sub = parseChildBoxes(data, bodyStart, bodyEnd) ?: return null
        val out = ByteArrayOutputStream()
        var touched = false
        for (b in sub) {
            if (b.type == "elst" && !touched) {
                val patchedElst = patchElstBoxBody(data, b.bodyStart, b.end, addMediaTimeTicks)
                if (patchedElst != null) {
                    writeContainerBox(out, "elst", patchedElst)
                    touched = true
                    continue
                }
            }
            out.write(data, b.start, b.end - b.start)
        }
        return if (touched) out.toByteArray() else null
    }

    private fun patchElstBoxBody(
        data: ByteArray,
        bodyStart: Int,
        bodyEnd: Int,
        addMediaTimeTicks: Long
    ): ByteArray? {
        if (bodyStart + 8 > bodyEnd) return null
        val version = data[bodyStart].toInt() and 0xFF
        val entryCount = readU32(data, bodyStart + 4).toInt()
        val entrySize = if (version == 1) 20 else 12
        if (entryCount <= 0 || bodyStart + 8 + entryCount * entrySize > bodyEnd) return null

        val copy = data.copyOfRange(bodyStart, bodyEnd)
        for (i in 0 until entryCount) {
            val base = 8 + i * entrySize
            if (version == 1) {
                val mediaTime = readI64(copy, base + 8)
                if (mediaTime >= 0L) {
                    writeI64InPlace(copy, base + 8, mediaTime + addMediaTimeTicks)
                }
            } else {
                val mediaTime = readI32(copy, base + 4)
                if (mediaTime >= 0) {
                    val updated = mediaTime.toLong() + addMediaTimeTicks
                    if (updated > Int.MAX_VALUE) return null
                    writeU32InPlace(copy, base + 4, updated)
                }
            }
        }
        return copy
    }

    private fun buildSingleEntryEdts(tkhdDuration: Long, mediaTimeTicks: Long): ByteArray {
        val elstBody = ByteArrayOutputStream(20)
        elstBody.write(0) // version 0
        elstBody.write(0); elstBody.write(0); elstBody.write(0)
        writeU32(elstBody, 1L) // entry_count
        writeU32(elstBody, tkhdDuration.coerceAtLeast(1L))
        writeU32(elstBody, mediaTimeTicks.coerceAtLeast(0L))
        elstBody.write(0); elstBody.write(1); elstBody.write(0); elstBody.write(0) // media_rate = 1.0 (0x00010000)

        val edtsBody = ByteArrayOutputStream(28)
        writeContainerBox(edtsBody, "elst", elstBody.toByteArray())
        return edtsBody.toByteArray()
    }

    private fun writeSttsBox(out: ByteArrayOutputStream, entries: List<Pair<Long, Long>>) {
        val payloadSize = 8L + entries.size.toLong() * 8L
        writeU32(out, 8L + payloadSize)
        out.write(byteArrayOf('s'.code.toByte(), 't'.code.toByte(), 't'.code.toByte(), 's'.code.toByte()))
        out.write(0); out.write(0); out.write(0); out.write(0) // version+flags
        writeU32(out, entries.size.toLong())
        for ((cnt, delta) in entries) {
            writeU32(out, cnt)
            writeU32(out, delta)
        }
    }

    private fun writeCttsBox(out: ByteArrayOutputStream, entries: List<Pair<Long, Long>>) {
        val payloadSize = 8L + entries.size.toLong() * 8L
        writeU32(out, 8L + payloadSize)
        out.write(byteArrayOf('c'.code.toByte(), 't'.code.toByte(), 't'.code.toByte(), 's'.code.toByte()))
        out.write(0); out.write(0); out.write(0); out.write(0) // version=0 (unsigned offsets), flags=0
        writeU32(out, entries.size.toLong())
        for ((cnt, off) in entries) {
            writeU32(out, cnt)
            writeU32(out, off.coerceAtLeast(0L))
        }
    }

    private fun writeContainerBox(out: ByteArrayOutputStream, type: String, body: ByteArray) {
        writeU32(out, 8L + body.size.toLong())
        out.write(type.toByteArray(Charsets.US_ASCII), 0, 4)
        out.write(body)
    }

    private fun extractFirstH264SpsNal(data: ByteArray): ByteArray? {
        if (data.size < 4) return null
        // Check avcC record format: configurationVersion == 1, profileCompatibility, numSps in byte[5] & 0x1F
        if (data[0] == 1.toByte() && data.size >= 8 && (data[4].toInt() and 0xFC) == 0xFC) {
            val numSps = data[5].toInt() and 0x1F
            var pos = 6
            for (i in 0 until numSps) {
                if (pos + 2 > data.size) break
                val len = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
                pos += 2
                if (len > 0 && pos + len <= data.size) {
                    if ((data[pos].toInt() and 0x1F) == 7) {
                        return data.copyOfRange(pos, pos + len)
                    }
                    pos += len
                } else break
            }
        }

        // Check Annex-B stream
        var i = 0
        var nalStart = -1
        while (i < data.size) {
            val isStart4 = i + 3 < data.size && data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()
            val isStart3 = !isStart4 && i + 2 < data.size && data[i] == 0.toByte() &&
                data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()
            if (isStart4 || isStart3) {
                if (nalStart >= 0 && (data[nalStart].toInt() and 0x1F) == 7) {
                    return data.copyOfRange(nalStart, i)
                }
                val scLen = if (isStart4) 4 else 3
                nalStart = i + scLen
                i += scLen
            } else {
                i++
            }
        }
        if (nalStart >= 0 && nalStart < data.size && (data[nalStart].toInt() and 0x1F) == 7) {
            return data.copyOfRange(nalStart, data.size)
        }
        if ((data[0].toInt() and 0x1F) == 7) {
            return data
        }
        return null
    }

    private fun stripEmulationPreventionBytes(nal: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(nal.size)
        var zeros = 0
        for (b in nal) {
            val v = b.toInt() and 0xFF
            if (zeros >= 2 && v == 0x03) {
                zeros = 0
                continue
            }
            out.write(v)
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private class BitReader(private val bytes: ByteArray) {
        private var byteOffset = 0
        private var bitOffset = 0

        fun readBit(): Int {
            if (byteOffset >= bytes.size) throw IndexOutOfBoundsException("EOF")
            val b = (bytes[byteOffset].toInt() ushr (7 - bitOffset)) and 0x01
            bitOffset++
            if (bitOffset == 8) {
                bitOffset = 0
                byteOffset++
            }
            return b
        }

        fun readBits(count: Int): Int {
            var v = 0
            for (i in 0 until count) {
                v = (v shl 1) or readBit()
            }
            return v
        }

        fun skipBits(count: Int) {
            var rem = count
            while (rem > 0) {
                if (byteOffset >= bytes.size) throw IndexOutOfBoundsException("EOF")
                val avail = 8 - bitOffset
                if (rem >= avail) {
                    rem -= avail
                    byteOffset++
                    bitOffset = 0
                } else {
                    bitOffset += rem
                    rem = 0
                }
            }
        }

        fun readUe(): Int {
            var leadingZeros = 0
            while (readBit() == 0) {
                leadingZeros++
                if (leadingZeros > 30) throw IllegalArgumentException("Invalid Exp-Golomb code")
            }
            if (leadingZeros == 0) return 0
            return ((1 shl leadingZeros) - 1) + readBits(leadingZeros)
        }

        fun readSe(): Int {
            val code = readUe()
            val sign = if ((code and 1) == 1) 1 else -1
            return sign * ((code + 1) ushr 1)
        }
    }

    private fun readU32(buf: ByteArray, off: Int): Long {
        return ((buf[off].toLong() and 0xFF) shl 24) or
            ((buf[off + 1].toLong() and 0xFF) shl 16) or
            ((buf[off + 2].toLong() and 0xFF) shl 8) or
            (buf[off + 3].toLong() and 0xFF)
    }

    private fun readI32(buf: ByteArray, off: Int): Int {
        return ((buf[off].toInt() and 0xFF) shl 24) or
            ((buf[off + 1].toInt() and 0xFF) shl 16) or
            ((buf[off + 2].toInt() and 0xFF) shl 8) or
            (buf[off + 3].toInt() and 0xFF)
    }

    private fun readI64(buf: ByteArray, off: Int): Long {
        return ((buf[off].toLong() and 0xFF) shl 56) or
            ((buf[off + 1].toLong() and 0xFF) shl 48) or
            ((buf[off + 2].toLong() and 0xFF) shl 40) or
            ((buf[off + 3].toLong() and 0xFF) shl 32) or
            ((buf[off + 4].toLong() and 0xFF) shl 24) or
            ((buf[off + 5].toLong() and 0xFF) shl 16) or
            ((buf[off + 6].toLong() and 0xFF) shl 8) or
            (buf[off + 7].toLong() and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    private fun writeU32InPlace(buf: ByteArray, off: Int, value: Long) {
        buf[off] = ((value ushr 24) and 0xFF).toByte()
        buf[off + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[off + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[off + 3] = (value and 0xFF).toByte()
    }

    private fun writeI64InPlace(buf: ByteArray, off: Int, value: Long) {
        buf[off] = ((value ushr 56) and 0xFF).toByte()
        buf[off + 1] = ((value ushr 48) and 0xFF).toByte()
        buf[off + 2] = ((value ushr 40) and 0xFF).toByte()
        buf[off + 3] = ((value ushr 32) and 0xFF).toByte()
        buf[off + 4] = ((value ushr 24) and 0xFF).toByte()
        buf[off + 5] = ((value ushr 16) and 0xFF).toByte()
        buf[off + 6] = ((value ushr 8) and 0xFF).toByte()
        buf[off + 7] = (value and 0xFF).toByte()
    }
}
