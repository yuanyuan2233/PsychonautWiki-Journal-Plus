package com.isaakhanimann.journal.data.ocr

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import kotlinx.serialization.Serializable

/**
 * 药盒/药瓶 OCR 识别到的单条文本块（纯 Kotlin 数据契约，零 Android 依赖）。
 */
@Serializable
data class DrugBoxTextBlock(
    val text: String,
    val confidence: Float = 1.0f,
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f
)

/**
 * 拍摄面角色：主信息面（通用名/规格/准字/厂家）或补拍效期面（批号/有效期）。
 */
@Serializable
enum class DrugBoxFaceRole {
    PRIMARY_INFO_FACE,
    EXPIRY_LOT_FACE
}

/**
 * 离线 OCR 单帧输入（由上层 CameraX / 图库把 Bitmap 转成字节流或直接传入已转码图像字节）。
 */
data class OfflineOcrFrameInput(
    val imageBytes: ByteArray,
    val mimeType: String = "image/jpeg",
    val rotationDegrees: Int = 0
)

/**
 * 纯离线开源 OCR 推理引擎契约（如 ncnn-ppocrv5 / onnxruntime-android RapidOCR，零闭源 SDK）。
 */
interface OfflineOcrEngine {
    suspend fun isModelReady(): Boolean
    suspend fun recognizeTextBlocks(frame: OfflineOcrFrameInput): List<DrugBoxTextBlock>
}

/**
 * 从药盒（中国/欧盟纸盒）或北美药瓶标签（Rx Bottle Label）提取的结构化入库草稿。
 */
@Serializable
data class DrugBoxParsedDraft(
    val genericOrDrugName: String? = null,
    val approvalOrNdcNumber: String? = null,
    val approvalOrNdcNormalized: String? = null,
    val manufacturer: String? = null,
    val releaseMechanism: ReleaseMechanism? = null,
    val strengthPerUnit: Double? = null,
    val strengthUnit: String? = null,
    val packQuantity: Double? = null,
    val quantityUnit: String? = null,
    val lotNumber: String? = null,
    val expiryEpochDay: Long? = null,
    val expiryRawText: String? = null,
    val rawLines: List<String> = emptyList()
)

/**
 * 多面累积拍摄会话（支持先拍主信息面 + 可选补拍效期面后合并）。
 */
@Serializable
data class DrugBoxCaptureSession(
    val primaryFaceDraft: DrugBoxParsedDraft? = null,
    val expiryFaceDraft: DrugBoxParsedDraft? = null
) {
    fun merged(): DrugBoxParsedDraft = DrugBoxTextParser.mergeDrafts(primaryFaceDraft, expiryFaceDraft)
}
