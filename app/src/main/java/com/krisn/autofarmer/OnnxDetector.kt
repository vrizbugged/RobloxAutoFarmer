package com.krisn.autofarmer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import java.io.File
import java.nio.FloatBuffer

data class DetectedBox(
    val clsId: Int,
    val label: String,
    val conf: Float,
    val box: RectF,
    val cx: Float,
    val cy: Float,
    val isCollectible: Boolean = false
)

data class DetectionResult(
    val playerX: Float?,
    val drops: List<DetectedBox>,
    val allBoxes: List<DetectedBox>,
    val inferenceMs: Long
)

data class DetectorConfig(
    val gemsConf: Float = 0.20f,
    val seedConf: Float = 0.12f,
    val blockConf: Float = 0.22f,
    val playerConf: Float = 0.25f,
    val dropBlockSizeRatio: Float = 0.72f,
    val collectGems: Boolean = true,
    val collectSeeds: Boolean = true,
    val collectDropBlocks: Boolean = true,
    val zoneHalfWidthPx: Float = 450f
)

class OnnxDetector(private val context: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private var session: OrtSession
    private var inputName: String
    var modelSourceName: String = "Built-in assets/best.onnx"
        private set

    var classNames: List<String> = loadClassNames()
        private set

    init {
        val loaded = createSessionFromStorageOrAssets()
        session = loaded.first
        inputName = session.inputNames.first()
        modelSourceName = loaded.second
    }

    private fun loadClassNames(): List<String> {
        val customClasses = File(context.filesDir, "custom_classes.txt")
        if (customClasses.exists()) {
            val lines = customClasses.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isNotEmpty()) return lines
        }
        return listOf("blocks", "breaking blocks", "bricks-seed-detection", "gems", "player")
    }

    private fun createSessionFromStorageOrAssets(): Pair<OrtSession, String> {
        val customModel = File(context.filesDir, "custom_best.onnx")
        return if (customModel.exists() && customModel.length() > 1024L) {
            val bytes = customModel.readBytes()
            env.createSession(bytes, OrtSession.SessionOptions()) to "Custom (${customModel.length() / 1024} KB)"
        } else {
            val bytes = context.assets.open("best.onnx").readBytes()
            env.createSession(bytes, OrtSession.SessionOptions()) to "Built-in best.onnx"
        }
    }

    fun reloadModelAndClasses() {
        session.close()
        classNames = loadClassNames()
        val loaded = createSessionFromStorageOrAssets()
        session = loaded.first
        inputName = session.inputNames.first()
        modelSourceName = loaded.second
    }

    fun detect(bitmap: Bitmap, cfg: DetectorConfig, centerRefX: Float): DetectionResult {
        val t0 = System.currentTimeMillis()
        val origW = bitmap.width.toFloat()
        val origH = bitmap.height.toFloat()
        val resized = Bitmap.createScaledBitmap(bitmap, 320, 320, true)

        val pixels = IntArray(320 * 320)
        resized.getPixels(pixels, 0, 320, 0, 0, 320, 320)

        val floatBuffer = FloatBuffer.allocate(3 * 320 * 320)
        val planeSize = 320 * 320
        for (i in 0 until planeSize) {
            val p = pixels[i]
            floatBuffer.put(i, ((p shr 16) and 0xFF) / 255.0f)
            floatBuffer.put(planeSize + i, ((p shr 8) and 0xFF) / 255.0f)
            floatBuffer.put(2 * planeSize + i, (p and 0xFF) / 255.0f)
        }
        floatBuffer.rewind()

        val tensor = OnnxTensor.createTensor(env, floatBuffer, longArrayOf(1, 3, 320, 320))
        val output = session.run(mapOf(inputName to tensor))
        @Suppress("UNCHECKED_CAST")
        val raw = (output[0].value as Array<Array<FloatArray>>)[0]
        val numCols = raw[0].size

        val candidates = mutableListOf<DetectedBox>()
        for (c in 0 until numCols) {
            var bestCls = 0
            var bestConf = 0f
            for (r in 4 until raw.size) {
                if (raw[r][c] > bestConf) {
                    bestConf = raw[r][c]
                    bestCls = r - 4
                }
            }
            val name = classNames.getOrElse(bestCls) { "cls_$bestCls" }
            val minThresh = when {
                name.contains("gem", ignoreCase = true) -> cfg.gemsConf
                name.contains("seed", ignoreCase = true) -> cfg.seedConf
                name.contains("player", ignoreCase = true) -> cfg.playerConf
                else -> cfg.blockConf
            }
            if (bestConf < minThresh) continue

            val cx = (raw[0][c] / 320f) * origW
            val cy = (raw[1][c] / 320f) * origH
            val bw = (raw[2][c] / 320f) * origW
            val bh = (raw[3][c] / 320f) * origH
            val rect = RectF(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
            candidates.add(DetectedBox(bestCls, name, bestConf, rect, cx, cy))
        }

        val kept = nms(candidates, 0.45f)

        val maxBlockSize = kept.filter { it.label == "blocks" }
            .maxOfOrNull { maxOf(it.box.width(), it.box.height()) }
            ?: (origH * 0.06f)

        var playerX: Float? = null
        val drops = mutableListOf<DetectedBox>()
        val finalBoxes = mutableListOf<DetectedBox>()

        val minZoneX = centerRefX - cfg.zoneHalfWidthPx
        val maxZoneX = centerRefX + cfg.zoneHalfWidthPx

        for (d in kept) {
            val isGem = d.label.contains("gem", ignoreCase = true)
            val isSeed = d.label.contains("seed", ignoreCase = true)
            val isPlayer = d.label.contains("player", ignoreCase = true)
            val boxMaxDim = maxOf(d.box.width(), d.box.height())

            val isDroppedBlock = (d.label == "blocks" || d.label.contains("drop", ignoreCase = true)) &&
                (boxMaxDim < maxBlockSize * cfg.dropBlockSizeRatio || boxMaxDim < origH * 0.048f)

            val wantedType = (isGem && cfg.collectGems) ||
                (isSeed && cfg.collectSeeds) ||
                (isDroppedBlock && cfg.collectDropBlocks)

            val inZone = d.cx in minZoneX..maxZoneX
            val collectible = wantedType && inZone

            val displayLabel = if (isDroppedBlock && d.label == "blocks") "drop-blk" else d.label
            val tagged = d.copy(label = displayLabel, isCollectible = collectible)
            finalBoxes.add(tagged)

            if (isPlayer) {
                if (playerX == null) playerX = tagged.cx
            } else if (collectible) {
                drops.add(tagged)
            }
        }

        tensor.close()
        output.close()
        if (resized != bitmap) resized.recycle()
        val elapsed = System.currentTimeMillis() - t0
        return DetectionResult(playerX, drops, finalBoxes, elapsed)
    }

    private fun nms(boxes: List<DetectedBox>, iouThresh: Float): List<DetectedBox> {
        val sorted = boxes.sortedByDescending { it.conf }.toMutableList()
        val result = mutableListOf<DetectedBox>()
        while (sorted.isNotEmpty()) {
            val top = sorted.removeAt(0)
            result.add(top)
            sorted.removeAll { it.clsId == top.clsId && iou(top.box, it.box) > iouThresh }
        }
        return result
    }

    private fun iou(a: RectF, b: RectF): Float {
        val interL = maxOf(a.left, b.left)
        val interT = maxOf(a.top, b.top)
        val interR = minOf(a.right, b.right)
        val interB = minOf(a.bottom, b.bottom)
        val interArea = maxOf(0f, interR - interL) * maxOf(0f, interB - interT)
        val unionArea = (a.width() * a.height()) + (b.width() * b.height()) - interArea
        return if (unionArea <= 0f) 0f else interArea / unionArea
    }

    fun close() {
        session.close()
        env.close()
    }
}
