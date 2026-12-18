package com.isaakhanimann.journal.data.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import com.equationl.ncnnandroidppocr.OCR
import com.equationl.ncnnandroidppocr.bean.Device
import com.equationl.ncnnandroidppocr.bean.DrawModel
import com.equationl.ncnnandroidppocr.bean.ImageSize
import com.equationl.ncnnandroidppocr.bean.ModelType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.lang.ref.WeakReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 基于腾讯 ncnn + PP-OCRv5 Mobile 的纯离线开源 OCR 推理实现（零闭源 SDK、零联网）。
 *
 * 针对药盒小字与国产侧面喷码/钢印效期做的专项优化：
 * 1. 升级输入预处理尺寸至 [ImageSize.Size1080]，显著提升中文通用名（如盐酸哌甲酯缓释片）与小号数字清晰度；
 * 2. 双通识别：首通整图识别后，若识别行偏少或疑似侧面效期小字，自动对中心 72% 区域做对比度增强后二次识别并去重合并；
 * 3. 加载优先级：应用私有目录 `filesDir/ocr_models/ppocrv5_mobile/` → `assets/` 预置模型。
 */
@Singleton
class NcnnOfflineOcrEngine @Inject constructor(
    @ApplicationContext private val appContext: Context
) : OfflineOcrEngine, Closeable {

    private val engineMutex = Mutex()
    private var ocrInstance: OCR? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var pendingRelease: Boolean = false

    private val externalModelDir: File
        get() = File(File(appContext.filesDir, "ocr_models"), "ppocrv5_mobile")

    override suspend fun isModelReady(): Boolean = withContext(Dispatchers.IO) {
        if (initialized && ocrInstance != null) return@withContext true
        hasExternalModelFiles() || hasAssetModelFiles()
    }

    override suspend fun recognizeTextBlocks(frame: OfflineOcrFrameInput): List<DrugBoxTextBlock> =
        withContext(Dispatchers.Default) {
            if (frame.imageBytes.isEmpty()) return@withContext emptyList()
            try {
                engineMutex.withLock {
                    try {
                        if (pendingRelease) {
                            releaseLocked()
                        }
                        if (!ensureInitializedLocked()) {
                            Log.w(TAG, "ncnn PP-OCRv5 model is not ready; returning empty text blocks")
                            return@withLock emptyList()
                        }
                        val decoded = decodeAndNormalizeBitmap(frame.imageBytes, frame.rotationDegrees)
                            ?: return@withLock emptyList()
                        try {
                            val primaryBlocks = runSinglePassLocked(decoded)
                            val totalChars = primaryBlocks.sumOf { it.text.length }

                            // 若首通文本较少（常见于侧面喷码/钢印效期或拍摄距离偏远），对中心区域做对比度增强后二次识别补充
                            val merged = if (primaryBlocks.size < 4 || totalChars < 18) {
                                val enhancedCrop = buildEnhancedCenterCrop(decoded)
                                val secondBlocks = if (enhancedCrop != null) {
                                    try {
                                        runSinglePassLocked(enhancedCrop)
                                    } finally {
                                        if (!enhancedCrop.isRecycled) enhancedCrop.recycle()
                                    }
                                } else {
                                    emptyList()
                                }
                                mergeDistinctBlocks(primaryBlocks, secondBlocks)
                            } else {
                                primaryBlocks
                            }

                            merged.sortedWith(compareBy<DrugBoxTextBlock> { it.top }.thenBy { it.left })
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "ncnn PP-OCRv5 detectBitmap failed: ${e.message}", e)
                            emptyList()
                        } finally {
                            if (!decoded.isRecycled) {
                                decoded.recycle()
                            }
                        }
                    } finally {
                        if (pendingRelease) {
                            releaseLocked()
                        }
                    }
                }
            } finally {
                // 解锁后二次检查 pendingRelease，彻底消除与并发 release() 之间的 TOCTOU 竞态窗口
                drainPendingReleaseIfIdle()
            }
        }

    fun release() {
        pendingRelease = true
        drainPendingReleaseIfIdle()
    }

    private fun drainPendingReleaseIfIdle() {
        while (pendingRelease) {
            if (!engineMutex.tryLock()) {
                return
            }
            try {
                if (pendingRelease) {
                    releaseLocked()
                }
            } finally {
                engineMutex.unlock()
            }
        }
    }

    override fun close() {
        release()
    }

    private fun releaseLocked() {
        pendingRelease = false
        val current = ocrInstance
        ocrInstance = null
        initialized = false
        if (current != null) {
            try {
                current.release()
            } catch (e: Exception) {
                Log.w(TAG, "ncnn PP-OCRv5 release failed: ${e.message}", e)
            }
        }
        synchronized(activeEngineLock) {
            if (activeEngineRef?.get() === this) {
                activeEngineRef = null
            }
        }
    }

    private fun runSinglePassLocked(bitmap: Bitmap): List<DrugBoxTextBlock> {
        val result = ocrInstance?.detectBitmap(bitmap, DrawModel.None) ?: return emptyList()
        return result.textLines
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
            .toList()
    }

    private fun mergeDistinctBlocks(
        first: List<DrugBoxTextBlock>,
        second: List<DrugBoxTextBlock>
    ): List<DrugBoxTextBlock> {
        if (second.isEmpty()) return first
        if (first.isEmpty()) return second
        val seen = LinkedHashMap<String, DrugBoxTextBlock>()
        for (block in first + second) {
            val key = block.text.trim().lowercase().replace(WHITESPACE_REGEX, " ")
            val existing = seen[key]
            if (existing == null || block.confidence > existing.confidence) {
                seen[key] = block
            }
        }
        return seen.values.toList()
    }

    /**
     * 截取画面中心 72% 区域并施加轻度对比度增强，提升国产药盒侧面点阵喷码与浅色钢印可读性。
     */
    private fun buildEnhancedCenterCrop(source: Bitmap): Bitmap? {
        if (source.width < 120 || source.height < 120) return null
        var cropped: Bitmap? = null
        var out: Bitmap? = null
        return try {
            val cropW = (source.width * 0.72f).roundToInt().coerceAtLeast(64)
            val cropH = (source.height * 0.72f).roundToInt().coerceAtLeast(64)
            val left = ((source.width - cropW) / 2).coerceAtLeast(0)
            val top = ((source.height - cropH) / 2).coerceAtLeast(0)
            cropped = Bitmap.createBitmap(source, left, top, cropW, cropH)
            out = Bitmap.createBitmap(cropW, cropH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val contrast = 1.38f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            val cm = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(cm)
            }
            canvas.drawBitmap(cropped, 0f, 0f, paint)
            val result = out
            out = null
            result
        } catch (e: Exception) {
            Log.w(TAG, "buildEnhancedCenterCrop failed: ${e.message}")
            null
        } finally {
            if (cropped != null && cropped !== source && !cropped.isRecycled) {
                cropped.recycle()
            }
            if (out != null && !out.isRecycled) {
                out.recycle()
            }
        }
    }

    private fun ensureInitializedLocked(): Boolean {
        if (initialized && ocrInstance != null) return true
        var engine: OCR? = null
        return try {
            engine = OCR()
            val ok = when {
                hasExternalModelFiles() -> {
                    val dir = externalModelDir
                    engine.initModel(
                        detParamPath = File(dir, DET_PARAM).absolutePath,
                        detModelPath = File(dir, DET_BIN).absolutePath,
                        recParamPath = File(dir, REC_PARAM).absolutePath,
                        recModelPath = File(dir, REC_BIN).absolutePath,
                        reSize = ImageSize.Size1080,
                        useDevice = Device.CPU,
                        useFp16 = true
                    )
                }

                hasAssetModelFiles() -> {
                    engine.initModelFromAssert(
                        assertManage = appContext.assets,
                        model = ModelType.Mobile,
                        reSize = ImageSize.Size1080,
                        useDevice = Device.CPU
                    )
                }

                else -> false
            }
            if (ok) {
                ocrInstance = engine
                initialized = true
                synchronized(activeEngineLock) {
                    activeEngineRef = WeakReference(this)
                }
                Log.i(TAG, "ncnn PP-OCRv5 mobile engine initialized (Size1080)")
            } else {
                runCatching { engine.release() }
                Log.w(TAG, "ncnn PP-OCRv5 mobile engine failed to initialize")
            }
            ok
        } catch (e: CancellationException) {
            runCatching { engine?.release() }
            throw e
        } catch (e: Exception) {
            runCatching { engine?.release() }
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
        } catch (e: Exception) {
            Log.w(TAG, "Failed to rotate bitmap for OCR: ${e.message}")
            rawBitmap
        }
    }

    companion object {
        private const val TAG = "NcnnOfflineOcrEngine"
        private const val MAX_DECODE_SIDE_PX = 2048
        private const val DET_PARAM = "PP_OCRv5_mobile_det.ncnn.param"
        private const val DET_BIN = "PP_OCRv5_mobile_det.ncnn.bin"
        private const val REC_PARAM = "PP_OCRv5_mobile_rec.ncnn.param"
        private const val REC_BIN = "PP_OCRv5_mobile_rec.ncnn.bin"
        private val REQUIRED_MODEL_FILES = listOf(DET_PARAM, DET_BIN, REC_PARAM, REC_BIN)
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val activeEngineLock = Any()
        private var activeEngineRef: WeakReference<NcnnOfflineOcrEngine>? = null

        internal fun releaseActiveIfInitialized() {
            val engine = synchronized(activeEngineLock) { activeEngineRef?.get() }
            engine?.release()
        }
    }
}
