package com.krisn.autofarmer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.nio.FloatBuffer

data class DetectionResult(val playerX: Float?, val drops: List<Pair<Float, Float>>)

class OnnxDetector(context: Context) {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val classNames = listOf("blocks", "breaking blocks", "bricks-seed-detection", "gems", "player")

    init {
        val modelBytes = context.assets.open("best.onnx").readBytes()
        session = env.createSession(modelBytes, OrtSession.SessionOptions())
        inputName = session.inputNames.first()
    }

    fun detect(bitmap: Bitmap, spot1X: Float, spot2X: Float): DetectionResult {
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
        val raw = (output[0].value as Array<Array<FloatArray>>)[0] // [9, 2100]
        val numCols = raw[0].size

        var playerX: Float? = null
        val drops = mutableListOf<Pair<Float, Float>>()
        val minX = minOf(spot1X, spot2X) - 60f
        val maxX = maxOf(spot1X, spot2X) + 60f

        for (c in 0 until numCols) {
            var bestCls = 0
            var bestConf = 0f
            for (r in 4 until raw.size) {
                if (raw[r][c] > bestConf) {
                    bestConf = raw[r][c]
                    bestCls = r - 4
                }
            }
            if (bestConf < 0.25f) continue

            val cx = (raw[0][c] / 320f) * origW
            val cy = (raw[1][c] / 320f) * origH
            val name = classNames.getOrElse(bestCls) { "" }

            if (name.contains("player")) {
                playerX = cx
            } else if ((name == "gems" || name == "bricks-seed-detection") && cx in minX..maxX) {
                drops.add(cx to cy)
            }
        }

        tensor.close()
        output.close()
        if (resized != bitmap) resized.recycle()
        return DetectionResult(playerX, drops)
    }

    fun close() {
        session.close()
        env.close()
    }
}
