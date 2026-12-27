package com.hallan.hotmanager

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

object VideoBgExporter {
    fun export(
        source: File,
        output: File,
        startMs: Long,
        endMs: Long,
        locationIdx: Int,
        customBg: Bitmap?,
        onProgress: (Int) -> Unit
    ) {
        require(locationIdx in 2 until LocationSceneRenderer.LOCATIONS.size) { "Choose a background location first" }
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var personSegmenter: OfflineAi.PersonSegmenter? = null
        var scene: Bitmap? = null
        var muxerStarted = false
        var videoTrack = -1
        var audioTrack = -1
        try {
            retriever.setDataSource(source.absolutePath)
            extractor.setDataSource(source.absolutePath)
            val videoTrackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("Video track not found")
            val videoFormat = extractor.getTrackFormat(videoTrackIndex)
            val sourceWidth = videoFormat.getInteger(MediaFormat.KEY_WIDTH)
            val sourceHeight = videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val scale = min(1f, 720f / max(sourceWidth, sourceHeight))
            val width = max(2, ((sourceWidth * scale).toInt() / 2) * 2)
            val height = max(2, ((sourceHeight * scale).toInt() / 2) * 2)
            val rotation = if (videoFormat.containsKey("rotation-degrees")) videoFormat.getInteger("rotation-degrees") else 0
            val clipStartUs = startMs.coerceAtLeast(0L) * 1000L
            val clipEndUs = endMs.coerceAtLeast(startMs + 1L) * 1000L
            val frameIntervalUs = 1_000_000L / 15L
            val frameCount = max(1L, (clipEndUs - clipStartUs + frameIntervalUs - 1) / frameIntervalUs)
            val audioIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: -1

            val outFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfoCompat.FLEXIBLE_YUV420)
                setInteger(MediaFormat.KEY_BIT_RATE, max(1_500_000, width * height * 4))
                setInteger(MediaFormat.KEY_FRAME_RATE, 15)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            encoder = videoEncoder
            val videoMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = videoMuxer
            if (rotation in setOf(90, 180, 270)) videoMuxer.setOrientationHint(rotation)
            if (audioIndex >= 0) audioTrack = videoMuxer.addTrack(extractor.getTrackFormat(audioIndex))
            personSegmenter = OfflineAi.newPersonSegmenter()
            val info = MediaCodec.BufferInfo()

            fun startMuxerIfReady(format: MediaFormat) {
                if (muxerStarted) return
                videoTrack = videoMuxer.addTrack(format)
                videoMuxer.start()
                muxerStarted = true
            }

            fun drain(endOfStream: Boolean) {
                var sawEnd = false
                while (!sawEnd) {
                    val index = videoEncoder.dequeueOutputBuffer(info, if (endOfStream) 10_000L else 0L)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) return
                        }
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> startMuxerIfReady(videoEncoder.outputFormat)
                        index >= 0 -> {
                            val buffer = videoEncoder.getOutputBuffer(index)
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                            if (info.size > 0) {
                                check(muxerStarted) { "Video encoder output arrived before format setup" }
                                val outputBuffer = checkNotNull(buffer) { "Encoder returned an empty video buffer" }
                                outputBuffer.position(info.offset)
                                outputBuffer.limit(info.offset + info.size)
                                videoMuxer.writeSampleData(videoTrack, outputBuffer, info)
                            }
                            sawEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            videoEncoder.releaseOutputBuffer(index, false)
                        }
                    }
                }
            }

            for (frameNo in 0 until frameCount) {
                val ptsUs = clipStartUs + frameNo * frameIntervalUs
                if (ptsUs >= clipEndUs) break
                val decoded = if (Build.VERSION.SDK_INT >= 27) {
                    runCatching { retriever.getScaledFrameAtTime(ptsUs, MediaMetadataRetriever.OPTION_CLOSEST, width, height) }.getOrNull()
                } else null
                val frame = decoded ?: retriever.getFrameAtTime(ptsUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: error("Could not decode video frame at ${ptsUs / 1000} ms")
                val working = if (frame.width != width || frame.height != height) {
                    Bitmap.createScaledBitmap(frame, width, height, true).also { if (it !== frame) frame.recycle() }
                } else frame
                try {
                    val mask = personSegmenter.segmentMask(working)
                        ?: error("AI subject detection failed at ${ptsUs / 1000} ms")
                    try {
                        if (scene == null) {
                            scene = LocationSceneRenderer.renderScene(width, height, locationIdx, 101, customBg, working, 0f)
                        }
                        val composite = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            val canvas = Canvas(composite)
                            canvas.drawBitmap(scene!!, 0f, 0f, null)
                            val foreground = BgCutoutEngine.cutForeground(working, mask)
                            try {
                                canvas.drawBitmap(foreground, null, Rect(0, 0, width, height), null)
                            } finally {
                                foreground.recycle()
                            }
                            val inputIndex = videoEncoder.dequeueInputBuffer(10_000L)
                            check(inputIndex >= 0) { "Video encoder stalled" }
                            val image = videoEncoder.getInputImage(inputIndex) ?: error("Flexible YUV input is unavailable")
                            try {
                                writeYuv420(image, composite)
                            } finally {
                                image.close()
                            }
                            videoEncoder.queueInputBuffer(inputIndex, 0, 0, frameNo * frameIntervalUs, 0)
                        } finally {
                            composite.recycle()
                        }
                    } finally {
                        mask.recycle()
                    }
                } finally {
                    working.recycle()
                }
                drain(false)
                onProgress(((frameNo + 1) * 95L / frameCount).toInt())
            }

            val eosIndex = videoEncoder.dequeueInputBuffer(10_000L)
            check(eosIndex >= 0) { "Video encoder did not accept end-of-stream" }
            videoEncoder.queueInputBuffer(eosIndex, 0, 0, frameCount * frameIntervalUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            check(muxerStarted) { "Video encoder produced no output" }

            if (audioIndex >= 0) {
                extractor.selectTrack(audioIndex)
                extractor.seekTo(clipStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val audioFormat = extractor.getTrackFormat(audioIndex)
                val maxInput = if (audioFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 256 * 1024
                val audioBuffer = ByteBuffer.allocate(max(256 * 1024, maxInput))
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    audioBuffer.clear()
                    audioInfo.offset = 0
                    audioInfo.size = extractor.readSampleData(audioBuffer, 0)
                    if (audioInfo.size < 0) break
                    val sampleTime = extractor.sampleTime
                    if (sampleTime >= clipEndUs) break
                    if (sampleTime >= clipStartUs) {
                        audioInfo.presentationTimeUs = sampleTime - clipStartUs
                        audioInfo.flags = extractor.sampleFlags
                        audioBuffer.position(0)
                        audioBuffer.limit(audioInfo.size)
                        videoMuxer.writeSampleData(audioTrack, audioBuffer, audioInfo)
                    }
                    if (!extractor.advance()) break
                }
            }
            onProgress(100)
        } finally {
            runCatching { personSegmenter?.close() }
            runCatching { scene?.recycle() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            runCatching { retriever.release() }
        }
    }

    private fun writeYuv420(image: android.media.Image, bitmap: Bitmap) {
        val planes = image.planes
        val pixels = IntArray(bitmap.width)
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val yRow = yPlane.rowStride
        val uvRow = uPlane.rowStride
        val uvPixel = uPlane.pixelStride
        for (row in 0 until bitmap.height) {
            bitmap.getPixels(pixels, 0, bitmap.width, 0, row, bitmap.width, 1)
            for (col in 0 until bitmap.width) {
                val color = pixels[col]
                val r = (color shr 16) and 0xff
                val g = (color shr 8) and 0xff
                val b = color and 0xff
                yBuffer.put(row * yRow + col, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
                if (row % 2 == 0 && col % 2 == 0) {
                    val uvIndex = row / 2 * uvRow + col / 2 * uvPixel
                    uBuffer.put(uvIndex, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
                    vBuffer.put(uvIndex, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
                }
            }
        }
    }

    private object MediaCodecInfoCompat {
        const val FLEXIBLE_YUV420 = 0x7F420888
    }
}
