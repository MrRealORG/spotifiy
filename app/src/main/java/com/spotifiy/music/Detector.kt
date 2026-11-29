package com.spotifiy.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/** One detection, already mapped into real screen pixels. */
data class Det(
    val l: Float, val t: Float, val r: Float, val b: Float,
    val score: Float
) {
    val cx: Float get() = (l + r) * 0.5f
    val cy: Float get() = (t + b) * 0.5f
    val w: Float get() = r - l
    val h: Float get() = b - t
}

/**
 * TensorFlow Lite target detector.
 *
 * Loads assets/model.tflite. Accepts either:
 *   - standard 4-tensor SSD output [boxes, classes, scores, count]
 *   - single tensor [1,N,6] rows = (x1,y1,x2,y2,score,class)
 *
 * Does its own letterbox, then maps detections back into screen pixels.
 */
class Detector(context: Context) {

    private var interpreter: Interpreter? = null
    var inputW = 320
        private set
    var inputH = 320
        private set
    var ready = false
        private set
    var lastError: String? = null
        private set

    private var inBuf: ByteBuffer? = null
    private var outBufs: Array<ByteBuffer?> = emptyArray()

    /** class ids accepted as targets — person, resolved from labels.txt when present */
    private var personClasses: Set<Int> = setOf(0, 1)

    init {
        try {
            val model = loadModel(context, "model.tflite")
            val opts = Interpreter.Options().apply {
                setNumThreads(4)
                setUseXNNPACK(true)
            }
            val itp = Interpreter(model, opts)
            val inShape = itp.getInputTensor(0).shape()   // [1,h,w,3]
            inputH = inShape[1]
            inputW = inShape[2]
            // uint8 models eat 3 bytes/px, float32 models eat 3 floats/px
            val elemBytes =
                if (itp.getInputTensor(0).dataType() == org.tensorflow.lite.DataType.FLOAT32) 4 else 1
            inBuf = ByteBuffer.allocateDirect(inputW * inputH * 3 * elemBytes).order(ByteOrder.nativeOrder())
            outBufs = Array(itp.outputTensorCount) { i ->
                ByteBuffer.allocateDirect(itp.getOutputTensor(i).numBytes())
                    .order(ByteOrder.nativeOrder())
            }
            interpreter = itp
            personClasses = loadPersonClasses(context)
            ready = true
        } catch (t: Throwable) {
            lastError = t.message ?: "model load failed"
            ready = false
        }
    }

    private fun loadModel(ctx: Context, name: String): MappedByteBuffer {
        ctx.assets.openFd(name).use { afd ->
            FileInputStream(afd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
            }
        }
    }

    /**
     * Which class ids count as a person.
     * Exports disagree on indexing (0-based vs 1-based) and the label file may
     * be a plain list or labelmap pbtxt with id gaps — resolve person and
     * accept only the neighbouring indices so either convention hits.
     */
    private fun loadPersonClasses(ctx: Context): Set<Int> {
        return try {
            val text = ctx.assets.open("labels.txt").bufferedReader().readText()
                .removePrefix("﻿")   // stray BOM would break the placeholder check
            // pbtxt labelmap: "id: N" ... "name: 'x'" pairs (ids may have gaps)
            val pb = Regex("id:\\s*(\\d+)[\\s\\S]*?name:\\s*'([^']+)'").findAll(text)
                .map { it.groupValues[1].toInt() to it.groupValues[2] }.toList()
            // plain labelmap: one name per line, index = class index
            val plain = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.contains(':') }
            val idx = if (pb.isNotEmpty())
                pb.firstOrNull { it.second.equals("person", ignoreCase = true) }?.first?.minus(1)
            else
                plain.indexOfFirst { it.equals("person", ignoreCase = true) }.takeIf { it >= 0 }

            when {
                idx == null -> setOf(0, 1)   // no/unknown label map: person is class 0 or 1
                // TF1-style labelmap opens with a placeholder ("???" / "background"):
                // the model emits 0-based ids over labels[1..], so person is
                // idx-1. idx is kept as the 1-based fallback — that slot is
                // bicycle-shaped, which never appears in a match.
                plain.firstOrNull() == "???" ||
                plain.firstOrNull().equals("background", ignoreCase = true) ->
                    setOf(idx - 1, idx).filter { it >= 0 }.toSet()
                // plain list without placeholder: keep the +-1 window
                else -> setOf(idx - 1, idx, idx + 1).filter { it >= 0 }.toSet()
            }
        } catch (_: Throwable) {
            setOf(0, 1)
        }
    }

    /**
     * Runs inference on the current frame.
     * @param frame full-resolution captured bitmap (portrait screen)
     * @return detections in screen pixel space
     */
    fun detect(frame: Bitmap, screenW: Int, screenH: Int): List<Det> {
        val itp = interpreter ?: return emptyList()

        // --- letterbox into model input, remembering the mapping ---
        val sw = frame.width.toFloat()
        val sh = frame.height.toFloat()
        // frame px -> real screen px (capture runs at reduced resolution)
        val fx = screenW / sw
        val fy = screenH / sh
        val scale = min(inputW / sw, inputH / sh)
        val nw = (sw * scale)
        val nh = (sh * scale)
        val padX = (inputW - nw) * 0.5f
        val padY = (inputH - nh) * 0.5f

        val canvasBmp = Bitmap.createBitmap(inputW, inputH, Bitmap.Config.ARGB_8888)
        val cv = Canvas(canvasBmp)
        cv.drawColor(Color.BLACK)
        val m = android.graphics.Matrix().apply { setScale(nw, nh) }
        cv.drawBitmap(frame, m, Paint(Paint.FILTER_BITMAP_FLAG))

        // --- fill input tensor ---
        val ib = inBuf ?: return emptyList()
        ib.rewind()
        val pixels = IntArray(inputW * inputH)
        canvasBmp.getPixels(pixels, 0, inputW, 0, 0, inputW, inputH)
        if (itp.getInputTensor(0).dataType() == org.tensorflow.lite.DataType.UINT8) {
            // every standard quantized-image config (scale 1/255, 1 or 2/255)
            // dequantizes a pixel back to its own raw byte — the old
            // "normalize to [0,1] first" path corrupted inputs whenever
            // scale was 1 or 2/255 (pixel/255 instead of pixel).
            for (p in pixels) {
                ib.put((p shr 16 and 0xFF).toByte())
                ib.put((p shr 8 and 0xFF).toByte())
                ib.put((p and 0xFF).toByte())
            }
        } else {
            // float32 models: [0,1] RGB
            for (p in pixels) {
                ib.putFloat((p shr 16 and 0xFF) / 255f)
                ib.putFloat((p shr 8 and 0xFF) / 255f)
                ib.putFloat((p and 0xFF) / 255f)
            }
        }
        ib.rewind()
        canvasBmp.recycle()

        outBufs.forEach { it?.rewind() }
        try {
            // runForMultipleInputsOutputs is the only overload that accepts
            // a positional array of ByteBuffers as outputs
            itp.runForMultipleInputsOutputs(
                arrayOf<Any>(ib),
                outBufs.mapIndexed { i, b -> i to (b as Any) }.toMap()
            )
        } catch (t: Throwable) {
            lastError = t.message
            return emptyList()
        }

        // --- read outputs back as float arrays ---
        val tensors = outBufs.mapIndexed { i, buf ->
            buf!!
            val tensor = itp.getOutputTensor(i)
            val shape = tensor.shape()
            val flat = FloatArray(tensor.numElements())
            when (tensor.dataType()) {
                org.tensorflow.lite.DataType.FLOAT32 -> {
                    buf.rewind()
                    val fb = buf.asFloatBuffer()
                    for (i2 in flat.indices) flat[i2] = fb.get(i2)
                }
                org.tensorflow.lite.DataType.UINT8 -> {
                    buf.rewind()
                    val qp = tensor.quantizationParams()
                    for (i2 in flat.indices) {
                        val v = buf.get(i2).toInt() and 0xFF
                        flat[i2] = (v - qp.zeroPoint) * qp.scale
                    }
                }
                else -> return emptyList()
            }
            Triple(shape, flat, numElements(shape))
        }

        val dets = mutableListOf<Det>()
        var top = 0f   // best person-class score seen this frame, pre-threshold

        // --- case A: standard SSD output [boxes, classes, scores, count] ---
        val boxesIdx = tensors.indexOfFirst { it.first.size == 3 && it.first[2] == 4 }
        if (boxesIdx >= 0) {
            val boxes = tensors[boxesIdx].second
            val nBoxes = boxes.size / 4
            // classes/scores are the OTHER tensors with exactly N elements.
            // matching by length drops the [1] count tensor no matter what
            // order the model emits its outputs in — the old positional
            // getOrNull(0/1) could grab the count tensor instead of scores.
            val rest = tensors.filterIndexed { i, t -> i != boxesIdx && t.second.size == nBoxes }
            if (rest.isEmpty()) return emptyList()
            val a = rest[0].second
            val b = rest.getOrNull(1)?.second
            val scores: FloatArray
            val classes: FloatArray
            if (b == null) { scores = a; classes = FloatArray(a.size) }   // scores-only: single-class model
            else {
                // classes are whole numbers, scores are not
                val aNonIntegral = a.any { it != kotlin.math.floor(it) }
                if (aNonIntegral) { scores = a; classes = b } else { scores = b; classes = a }
            }
            val n = min(scores.size, nBoxes)
            for (i in 0 until n) {
                if (classes[i].toInt() !in personClasses) continue   // people only
                val sc = scores[i]
                if (sc > top) top = sc
                if (sc < Prefs.minConf) continue
                val bx1 = boxes[i * 4 + 1]; val by1 = boxes[i * 4 + 0]
                val bx2 = boxes[i * 4 + 3]; val by2 = boxes[i * 4 + 2]
                dets += mapBox(bx1, by1, bx2, by2, sc, padX, padY, scale, sw, sh, fx, fy)
            }
        } else {
            // --- case B: single [1,N,6] tensor ---
            val best = tensors.maxByOrNull { it.third } ?: return emptyList()
            val f = best.second
            val stride = 6
            for (off in 0 until f.size - stride + 1 step stride) {
                if (f[off + 5].toInt() !in personClasses) continue
                val sc = f[off + 4]
                if (sc > top) top = sc
                if (sc < Prefs.minConf) continue
                dets += mapBox(f[off], f[off + 1], f[off + 2], f[off + 3], sc, padX, padY, scale, sw, sh, fx, fy)
            }
        }

        Stats.topScore = top

        if (!Prefs.fullBodyModel) {
            // head-only model: keep only the single most confident detection set
            return dets.sortedByDescending { it.score }.take(4)
        }
        return dets
    }

    private fun mapBox(
        nx1: Float, ny1: Float, nx2: Float, ny2: Float, score: Float,
        padX: Float, padY: Float, scale: Float,
        sw: Float, sh: Float, fx: Float, fy: Float
    ): Det {
        // models emit normalized [0,1] over the letterboxed input ->
        // frame px -> real screen px (fx/fy = screenW/frameW)
        val x1 = (nx1 * inputW - padX) / scale * fx
        val y1 = (ny1 * inputH - padY) / scale * fy
        val x2 = (nx2 * inputW - padX) / scale * fx
        val y2 = (ny2 * inputH - padY) / scale * fy
        return Det(
            min(x1, x2).coerceIn(0f, sw * fx), min(y1, y2).coerceIn(0f, sh * fy),
            max(x1, x2).coerceIn(0f, sw * fx), max(y1, y2).coerceIn(0f, sh * fy),
            score
        )
    }

    private fun numElements(shape: IntArray): Int = shape.fold(1) { acc, d -> acc * max(1, d) }

    fun close() {
        interpreter?.close()
        interpreter = null
        ready = false
    }
}
