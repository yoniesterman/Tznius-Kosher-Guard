package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.data.model.VisionStrictness
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.exp

enum class ClassifierVerdict {
    SAFE,
    MODESTY_VIOLATION,
    BORDERLINE,
    UNAVAILABLE
}

data class ClassifierOutcome(
    val verdict: ClassifierVerdict,
    val unsafeProbability: Float = 0f,
    val reason: String = ""
)

/**
 * Bundled TensorFlow Lite modesty / NSFW classifier engine.
 *
 * Loads `app/src/main/assets/modesty_classifier.tflite` via zero-copy mmap when present.
 * When the optional `.tflite` asset is absent or returns a borderline probability, callers
 * cleanly fall back to [TzniusAnatomyAnalyzer] (ML Kit Pose + Face + Selfie Segmentation).
 */
class ModestyClassifierEngine(context: Context? = null) {

    private val lock = Any()
    private var interpreter: Interpreter? = null
    private var inputWidth: Int = DEFAULT_INPUT_SIZE
    private var inputHeight: Int = DEFAULT_INPUT_SIZE
    private var inputDataType: DataType = DataType.FLOAT32
    private var outputNumClasses: Int = 2

    @Volatile
    var isModelLoaded: Boolean = false
        private set

    @Volatile
    var statusSummary: String = "Model missing (add assets/$MODEL_ASSET_NAME) — using Anatomical ML fallback"
        private set

    init {
        if (context != null) {
            loadModelFromAssets(context.applicationContext)
        }
    }

    private fun loadModelFromAssets(appContext: Context) {
        val assetList = runCatching { appContext.assets.list("").orEmpty().toSet() }.getOrDefault(emptySet())
        if (MODEL_ASSET_NAME !in assetList) {
            isModelLoaded = false
            statusSummary = "Asset $MODEL_ASSET_NAME not bundled — using Anatomical ML fallback"
            return
        }

        try {
            val mapped = mmapAssetFile(appContext, MODEL_ASSET_NAME)
            val options = Interpreter.Options().apply {
                setNumThreads(2)
            }
            val interp = Interpreter(mapped, options)
            val inTensor = interp.getInputTensor(0)
            val inShape = inTensor.shape() // Expected [1, H, W, 3]
            if (inShape.size >= 4 && inShape[1] > 0 && inShape[2] > 0) {
                inputHeight = inShape[1].coerceIn(64, 512)
                inputWidth = inShape[2].coerceIn(64, 512)
            }
            inputDataType = inTensor.dataType()

            val outShape = interp.getOutputTensor(0).shape()
            outputNumClasses = if (outShape.isNotEmpty()) outShape.last().coerceIn(1, 16) else 2

            interpreter = interp
            isModelLoaded = true
            statusSummary = "Loaded $MODEL_ASSET_NAME (${inputWidth}x$inputHeight ${inputDataType.name}, $outputNumClasses classes)"
            Log.i(TAG, statusSummary)
        } catch (e: Exception) {
            isModelLoaded = false
            statusSummary = "TFLite load error (${e.message ?: e.javaClass.simpleName}) — using Anatomical ML fallback"
            Log.w(TAG, statusSummary, e)
        }
    }

    private fun mmapAssetFile(context: Context, assetName: String): MappedByteBuffer {
        context.assets.openFd(assetName).use { fd ->
            FileInputStream(fd.fileDescriptor).use { fis ->
                val channel = fis.channel
                return channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }

    fun classify(bitmap: Bitmap, strictness: VisionStrictness): ClassifierOutcome {
        val interp = interpreter
        if (!isModelLoaded || interp == null) {
            return ClassifierOutcome(
                verdict = ClassifierVerdict.UNAVAILABLE,
                unsafeProbability = 0f,
                reason = statusSummary
            )
        }

        val scaled = if (bitmap.width != inputWidth || bitmap.height != inputHeight) {
            Bitmap.createScaledBitmap(bitmap, inputWidth, inputHeight, true)
        } else {
            bitmap
        }

        return try {
            val inputBuffer = buildInputBuffer(scaled, inputWidth, inputHeight, inputDataType)
            val outputArray = Array(1) { FloatArray(outputNumClasses) }
            synchronized(lock) {
                interp.run(inputBuffer, outputArray)
            }
            interpretOutputScores(outputArray[0], strictness)
        } catch (e: Exception) {
            Log.w(TAG, "TFLite inference error: ${e.message}", e)
            ClassifierOutcome(
                verdict = ClassifierVerdict.UNAVAILABLE,
                unsafeProbability = 0f,
                reason = "TFLite error: ${e.message ?: e.javaClass.simpleName}"
            )
        } finally {
            if (scaled !== bitmap) {
                scaled.recycle()
            }
        }
    }

    private fun buildInputBuffer(
        bitmap: Bitmap,
        w: Int,
        h: Int,
        dataType: DataType
    ): ByteBuffer {
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        return if (dataType == DataType.UINT8) {
            val buf = ByteBuffer.allocateDirect(w * h * 3).order(ByteOrder.nativeOrder())
            for (c in pixels) {
                buf.put(((c shr 16) and 0xFF).toByte())
                buf.put(((c shr 8) and 0xFF).toByte())
                buf.put((c and 0xFF).toByte())
            }
            buf.rewind()
            buf
        } else {
            val buf = ByteBuffer.allocateDirect(4 * w * h * 3).order(ByteOrder.nativeOrder())
            for (c in pixels) {
                buf.putFloat(((c shr 16) and 0xFF) / 255f)
                buf.putFloat(((c shr 8) and 0xFF) / 255f)
                buf.putFloat((c and 0xFF) / 255f)
            }
            buf.rewind()
            buf
        }
    }

    fun close() {
        synchronized(lock) {
            runCatching { interpreter?.close() }
            interpreter = null
            isModelLoaded = false
        }
    }

    companion object {
        private const val TAG = "ModestyClassifierEngine"
        const val MODEL_ASSET_NAME = "modesty_classifier.tflite"
        private const val DEFAULT_INPUT_SIZE = 224

        /**
         * Deterministic score interpreter converting model logits/probabilities into
         * [ClassifierVerdict.SAFE], [ClassifierVerdict.MODESTY_VIOLATION], or
         * [ClassifierVerdict.BORDERLINE] based on [VisionStrictness].
         */
        fun interpretOutputScores(
            rawScores: FloatArray,
            strictness: VisionStrictness
        ): ClassifierOutcome {
            if (rawScores.isEmpty()) {
                return ClassifierOutcome(ClassifierVerdict.UNAVAILABLE, 0f, "Empty model output")
            }

            val unsafeProb = if (rawScores.size == 1) {
                val v = rawScores[0]
                if (v in 0f..1f) v else (1f / (1f + exp(-v.toDouble()))).toFloat()
            } else {
                val probs = normalizeToProbabilities(rawScores)
                // Convention: index 0 = safe/modest; indices 1..N-1 = exposed/suggestive/nsfw
                (1f - probs[0]).coerceIn(0f, 1f)
            }

            val (lowBorder, highViolation) = when (strictness) {
                VisionStrictness.STRICT -> 0.30f to 0.55f
                VisionStrictness.STANDARD -> 0.38f to 0.68f
                VisionStrictness.MODERATE -> 0.45f to 0.78f
            }

            val pct = (unsafeProb * 100f).toInt()
            return when {
                unsafeProb >= highViolation -> ClassifierOutcome(
                    verdict = ClassifierVerdict.MODESTY_VIOLATION,
                    unsafeProbability = unsafeProb,
                    reason = "On-device AI classifier flagged photo (${pct}% risk)"
                )
                unsafeProb < lowBorder -> ClassifierOutcome(
                    verdict = ClassifierVerdict.SAFE,
                    unsafeProbability = unsafeProb,
                    reason = "On-device AI classifier cleared photo (${pct}% risk)"
                )
                else -> ClassifierOutcome(
                    verdict = ClassifierVerdict.BORDERLINE,
                    unsafeProbability = unsafeProb,
                    reason = "Borderline AI score (${pct}%) — running anatomical check"
                )
            }
        }

        private fun normalizeToProbabilities(raw: FloatArray): FloatArray {
            val allInUnitRange = raw.all { it in 0f..1f }
            val sum = raw.sum()
            if (allInUnitRange && sum in 0.96f..1.04f) {
                return raw
            }
            val maxVal = raw.maxOrNull() ?: 0f
            val exps = DoubleArray(raw.size) { i -> exp((raw[i] - maxVal).toDouble()) }
            val expSum = exps.sum().coerceAtLeast(1e-9)
            return FloatArray(raw.size) { i -> (exps[i] / expSum).toFloat() }
        }
    }
}
