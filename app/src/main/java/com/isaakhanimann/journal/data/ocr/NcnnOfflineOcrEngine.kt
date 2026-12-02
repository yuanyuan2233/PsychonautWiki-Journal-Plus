package com.isaakhanimann.journal.data.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import com.equationl.ncnnandroidppocr.OCR
import com.equationl.ncnnandroidppocr.bean.Device
import com.equationl.ncnnandroidppocr.bean.DrawModel
import com.equationl.ncnnandroidppocr.bean.ImageSize
import com.equationl.ncnnandroidppocr.bean.ModelType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * 基于腾讯 ncnn + PP-OCRv5 Mobile 的纯离线开源 OCR 推理实现（零闭源 SDK、零联网）。
 *
 * 模型加载优先级：
 * 1. 应用私有目录 `filesDir/ocr_models/ppocrv5_mobile/`（预留给未来 OCR_MODEL 分片包按需下载/SAF 导入）；
 * 2. 应用内 `assets/` 下预置的 PP_OCRv5_mobile_{det,rec}.ncnn.{param,bin}（供最小化 Demo 直接验证）。
 */
@Singleton
class NcnnOfflineOcrEngine @Inject constructor(
    @ApplicationContext private val appContext: Context
) : OfflineOcrEngine {

    private val engineMutex = Mutex()
    private var ocrInstance: OCR? = null

    @Volatile
    private var initialized: Boolean = false

    private val externalModelDir: File
        get() = File(File(appContext.filesDir, "ocr_models"), "ppocrv5_mobile")

    override suspend fun isModelReady(): Boolean = withContext(Dispatchers.IO) {
        if (initialized) return@withContext true
        hasExternalModelFiles() || hasAssetModelFiles()
    }

    override suspend fun recognizeTextBlocks(frame: OfflineOcrFrameInput): List<DrugBoxTextBlock> =
        withContext(Dispatchers.Default) {
            if (frame.imageBytes.isEmpty()) return@withContext emptyList()
            engineMutex.withLock {
                if (!ensureInitializedLocked()) {
                    Log.w(TAG, "ncnn PP-OCRv5 model is not ready; returning empty text blocks")
                    return@withLock emptyList()
                }
                val decoded = decodeAndNormalizeBitmap(frame.imageBytes, frame.rotationDegrees)
                    ?: return@withLock emptyList()
                try {
                    val result = ocrInstance?.detectBitmap(decoded, DrawModel.None)
                        ?: return@withLock emptyList()
                    result.textLines
                        .asSequence()
                        .filter { it.text.isNotBlank() }
                        .map { line ->
                            val pts = line.points
                            val left = pts.minOfOrNull { it.x.toFloat() } ?: 0f
                            val top = pts.minOfOrNull { it.y.toFloat() } ?: 0f
                            val right = pts.maxOfOrNull { it.x.toFloat() } ?: 0f
                            val bottom = pts.maxOfOrNull { it.y.toFloat() } ?: 0f
                            DrugBoxTextBlock(
                                text = line.text.trim(),
                                confidence = line.confidence,
                                left = left,
                                top = top,
                                right = right,
                                bottom = bottom
                            )
                        }
                        .sortedWith(compareBy<DrugBoxTextBlock> { it.top }.thenBy { it.left })
                        .toList()
                } catch (e: Throwable) {
                    Log.e(TAG, "ncnn PP-OCRv5 detectBitmap failed: ${e.message}", e)
                    emptyList()
                } finally {
                    if (!decoded.isRecycled) {
                        decoded.recycle()
                    }
                }
            }
        }

    private fun ensureInitializedLocked(): Boolean {
        if (initialized && ocrInstance != null) return true
        return try {
            val engine = OCR()
            val ok = when {
                hasExternalModelFiles() -> {
                    val dir = externalModelDir
                    engine.initModel(
                        detParamPath = File(dir, DET_PARAM).absolutePath,
                        detModelPath = File(dir, DET_BIN).absolutePath,
                        recParamPath = File(dir, REC_PARAM).absolutePath,
                        recModelPath = File(dir, REC_BIN).absolutePath,
                        reSize = ImageSize.Size640,
                        useDevice = Device.CPU,
                        useFp16 = true
                    )
                }

                hasAssetModelFiles() -> {
                    engine.initModelFromAssert(
                        assertManage = appContext.assets,
                        model = ModelType.Mobile,
                        reSize = ImageSize.Size640,
                        useDevice = Device.CPU
                    )
                }

                else -> false
            }
            if (ok) {
                ocrInstance = engine
                initialized = true
                Log.i(TAG, "ncnn PP-OCRv5 mobile engine initialized successfully")
            } else {
                Log.w(TAG, "ncnn PP-OCRv5 mobile engine failed to initialize")
            }
            ok
        } catch (e: Throwable) {
            Log.e(TAG, "ncnn native init threw exception: ${e.message}", e)
            false
        }
    }

    private fun hasExternalModelFiles(): Boolean {
        val dir = externalModelDir
        if (!dir.isDirectory) return false
        return REQUIRED_MODEL_FILES.all { name ->
            val f = File(dir, name)
            f.isFile && f.length() > 0L
        }
    }

    private fun hasAssetModelFiles(): Boolean {
        val topAssets = runCatching { appContext.assets.list("")?.toSet().orEmpty() }.getOrDefault(emptySet())
        return REQUIRED_MODEL_FILES.all { it in topAssets }
    }

    private fun decodeAndNormalizeBitmap(bytes: ByteArray, rotationDegrees: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (maxSide / sampleSize > MAX_DECODE_SIDE_PX) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
        if (normalizedRotation == 0) {
            return rawBitmap
        }
        val matrix = Matrix().apply { postRotate(normalizedRotation.toFloat()) }
        return try {
            val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
            if (rotated !== rawBitmap && !rawBitmap.isRecycled) {
                rawBitmap.recycle()
            }
            rotated
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to rotate bitmap for OCR: ${e.message}")
            rawBitmap
        }
    }

    companion object {
        private const val TAG = "NcnnOfflineOcrEngine"
        private const val MAX_DECODE_SIDE_PX = 1600
        private const val DET_PARAM = "PP_OCRv5_mobile_det.ncnn.param"
        private const val DET_BIN = "PP_OCRv5_mobile_det.ncnn.bin"
        private const val REC_PARAM = "PP_OCRv5_mobile_rec.ncnn.param"
        private const val REC_BIN = "PP_OCRv5_mobile_rec.ncnn.bin"
        private val REQUIRED_MODEL_FILES = listOf(DET_PARAM, DET_BIN, REC_PARAM, REC_BIN)
    }
}
