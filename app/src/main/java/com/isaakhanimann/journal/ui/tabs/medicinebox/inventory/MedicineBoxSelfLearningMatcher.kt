package com.isaakhanimann.journal.ui.tabs.medicinebox.inventory

import com.isaakhanimann.journal.data.catalog.ClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.inventory.DrugCodePreParser
import com.isaakhanimann.journal.data.ocr.DrugBoxCaptureSession
import com.isaakhanimann.journal.data.ocr.DrugBoxFaceRole
import com.isaakhanimann.journal.data.ocr.DrugBoxParsedDraft
import com.isaakhanimann.journal.data.ocr.DrugBoxTextParser
import com.isaakhanimann.journal.data.room.v2.BatchCodeType
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import java.util.Locale

enum class SelfLearningMatchSource {
    APPROVAL_OR_NDC,
    TRACE_CODE
}

/**
 * 第一级匹配命中结果：从本机历史药盒（含已归档旧盒）自学习秒认并自动回填。
 */
data class SelfLearningMatch(
    val sourceBatch: InventoryBatch,
    val matchedBy: SelfLearningMatchSource,
    val snapshot: BatchOcrSnapshot?
)

/**
 * 第二级 L2 核心药理匹配候选（横向 Top-3 FilterChip）。
 */
data class FormulationCandidate(
    val formulation: ClinicalFormulationDto,
    val score: Int,
    val matchesReleaseMechanism: Boolean
)

/**
 * 三级零 L3 黑洞匹配结果：
 * 1. 本机自学习历史药盒缓存（含已归档旧盒）；
 * 2. L2 临床制剂（结合释药工艺排序 Top-3）；
 * 3. 手填兜底不阻断。
 */
data class ThreeTierMatchResult(
    val selfLearningMatch: SelfLearningMatch? = null,
    val l2Candidates: List<FormulationCandidate> = emptyList()
)

object MedicineBoxSelfLearningMatcher {

    private val CN_DOSAGE_SUFFIXES = listOf(
        "缓释片", "缓释胶囊", "控释片", "肠溶片", "肠溶胶囊",
        "口崩片", "口腔崩解片", "分散片", "咀嚼片", "泡腾片",
        "口服溶液", "口服液", "注射液", "混悬液", "滴眼液",
        "气雾剂", "贴剂", "颗粒", "胶囊", "片", "丸", "散", "栓"
    )

    /**
     * 拍药盒多面累积：
     * - 主信息面更新 primaryFaceDraft；
     * - 效期面更新 expiryFaceDraft；
     * - 合并时由 [DrugBoxCaptureSession.merged] 保障效期面只覆盖批号/效期，绝不冲掉主面药名、规格、批文与厂家。
     */
    fun applyFaceCapture(
        currentSession: DrugBoxCaptureSession,
        faceRole: DrugBoxFaceRole,
        newDraft: DrugBoxParsedDraft
    ): DrugBoxCaptureSession {
        return when (faceRole) {
            DrugBoxFaceRole.PRIMARY_INFO_FACE -> currentSession.copy(primaryFaceDraft = newDraft)
            DrugBoxFaceRole.EXPIRY_LOT_FACE -> currentSession.copy(expiryFaceDraft = newDraft)
        }
    }

    /**
     * 第一级：在全量历史药盒（含 isArchived = true 旧盒）中按归一化批文/NDC 或追溯码匹配。
     * 按 updatedAt 倒序优先返回最近确认过的记录。
     */
    fun matchLocalHistory(
        allHistoricalBatches: List<InventoryBatch>,
        approvalOrNdcRaw: String? = null,
        approvalOrNdcNormalized: String? = null,
        traceCode: String? = null
    ): SelfLearningMatch? {
        if (allHistoricalBatches.isEmpty()) return null

        val targetApprovalNorm = approvalOrNdcNormalized
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: approvalOrNdcRaw
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { DrugBoxTextParser.normalizeApprovalOrNdc(it) }
                ?.takeIf { it.isNotEmpty() }

        val targetTraceRaw = traceCode?.trim()?.takeIf { it.isNotEmpty() }
        val targetParsedTrace = targetTraceRaw?.let { DrugCodePreParser.parse(it) }
        val targetTraceKey = targetParsedTrace?.lookupKey?.takeIf { it.isNotBlank() }

        if (targetApprovalNorm == null && targetTraceRaw == null) return null

        val ordered = allHistoricalBatches.sortedWith(
            compareByDescending<InventoryBatch> { it.updatedAt }
                .thenByDescending { it.id }
        )

        // 1) 优先精确命中批文号 / NDC
        if (targetApprovalNorm != null) {
            for (batch in ordered) {
                val snapshot = MedicineBoxSnapshotCodec.decode(batch.snapshotJson)
                val batchApprovalNorm = snapshot?.approvalOrNdcNormalized
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: snapshot?.approvalOrNdcRaw
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { DrugBoxTextParser.normalizeApprovalOrNdc(it) }
                if (batchApprovalNorm != null && batchApprovalNorm.equals(targetApprovalNorm, ignoreCase = true)) {
                    return SelfLearningMatch(
                        sourceBatch = batch,
                        matchedBy = SelfLearningMatchSource.APPROVAL_OR_NDC,
                        snapshot = snapshot
                    )
                }
            }
        }

        // 2) 其次按追溯码 / GTIN / EAN-13 / 中国 20 位流转码前 7 位药品标识码命中
        if (targetTraceRaw != null) {
            for (batch in ordered) {
                val histTrace = batch.traceCode?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val exactHit = histTrace.equals(targetTraceRaw, ignoreCase = true)
                val keyHit = if (!exactHit && targetTraceKey != null) {
                    val histParsed = DrugCodePreParser.parse(histTrace)
                    val histKey = histParsed.lookupKey
                    when {
                        histKey != null &&
                            targetParsedTrace.codeType == histParsed.codeType &&
                            targetParsedTrace.codeType != BatchCodeType.MANUAL &&
                            histKey.equals(targetTraceKey, ignoreCase = true) -> true
                        targetParsedTrace.gtin != null &&
                            histParsed.gtin != null &&
                            targetParsedTrace.gtin == histParsed.gtin -> true
                        else -> false
                    }
                } else {
                    false
                }
                if (exactHit || keyHit) {
                    return SelfLearningMatch(
                        sourceBatch = batch,
                        matchedBy = SelfLearningMatchSource.TRACE_CODE,
                        snapshot = MedicineBoxSnapshotCodec.decode(batch.snapshotJson)
                    )
                }
            }
        }

        return null
    }

    /**
     * 第二级：结合释药工艺（IR/ER/CR/EC/ODT/DEPOT）在 L2 临床制剂库检索并输出 Top-3 候选。
     */
    suspend fun searchL2Candidates(
        catalogReader: ClinicalDrugCatalogReader,
        query: String?,
        preferredReleaseMechanism: ReleaseMechanism? = null,
        maxCandidates: Int = 3
    ): List<FormulationCandidate> {
        val trimmed = query?.trim().orEmpty()
        if (trimmed.length < 2) return emptyList()

        val collected = LinkedHashMap<String, ClinicalFormulationDto>()
        val queries = buildSearchQueries(trimmed)
        for (q in queries) {
            val hits = runCatching { catalogReader.searchFormulations(q, limit = 15) }
                .getOrDefault(emptyList())
            for (item in hits) {
                collected.putIfAbsent(item.formulationId, item)
            }
            if (collected.size >= 15) break
        }
        if (collected.isEmpty()) return emptyList()

        val normalizedQuery = trimmed.lowercase(Locale.ROOT)
        val strippedQuery = stripDosageSuffix(trimmed).lowercase(Locale.ROOT)

        return collected.values
            .map { dto ->
                val matchesRelease = preferredReleaseMechanism != null &&
                    dto.releaseMechanism == preferredReleaseMechanism
                val score = computeCandidateScore(
                    dto = dto,
                    normalizedQuery = normalizedQuery,
                    strippedQuery = strippedQuery,
                    preferredReleaseMechanism = preferredReleaseMechanism
                )
                FormulationCandidate(
                    formulation = dto,
                    score = score,
                    matchesReleaseMechanism = matchesRelease
                )
            }
            .sortedWith(
                compareByDescending<FormulationCandidate> { it.score }
                    .thenBy { it.formulation.genericNameZh }
                    .thenBy { it.formulation.formulationId }
            )
            .take(maxCandidates)
    }

    /**
     * 综合执行三级匹配（1. 本机历史自学习 -> 2. L2 释药工艺候选）。
     */
    suspend fun matchThreeTiers(
        allHistoricalBatches: List<InventoryBatch>,
        catalogReader: ClinicalDrugCatalogReader,
        drugNameQuery: String?,
        approvalOrNdcRaw: String? = null,
        approvalOrNdcNormalized: String? = null,
        traceCode: String? = null,
        preferredReleaseMechanism: ReleaseMechanism? = null,
        maxCandidates: Int = 3
    ): ThreeTierMatchResult {
        val localHit = matchLocalHistory(
            allHistoricalBatches = allHistoricalBatches,
            approvalOrNdcRaw = approvalOrNdcRaw,
            approvalOrNdcNormalized = approvalOrNdcNormalized,
            traceCode = traceCode
        )
        val effectiveQuery = drugNameQuery?.takeIf { it.isNotBlank() }
            ?: localHit?.snapshot?.genericName
            ?: localHit?.sourceBatch?.legacyName

        val l2Candidates = searchL2Candidates(
            catalogReader = catalogReader,
            query = effectiveQuery,
            preferredReleaseMechanism = preferredReleaseMechanism,
            maxCandidates = maxCandidates
        )
        return ThreeTierMatchResult(
            selfLearningMatch = localHit,
            l2Candidates = l2Candidates
        )
    }

    private fun buildSearchQueries(rawQuery: String): List<String> {
        val stripped = stripDosageSuffix(rawQuery)
        return buildList {
            add(rawQuery)
            if (stripped.length >= 2 && !stripped.equals(rawQuery, ignoreCase = true)) {
                add(stripped)
            }
        }
    }

    internal fun stripDosageSuffix(name: String): String {
        var result = name.trim()
        for (suffix in CN_DOSAGE_SUFFIXES) {
            if (result.endsWith(suffix) && result.length > suffix.length + 1) {
                result = result.removeSuffix(suffix).trim()
                break
            }
        }
        return result
            .replace(Regex("""\b(ER|XR|SR|CR|DR|EC|IR|ODT|DEPOT|TABLETS?|CAPSULES?)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun computeCandidateScore(
        dto: ClinicalFormulationDto,
        normalizedQuery: String,
        strippedQuery: String,
        preferredReleaseMechanism: ReleaseMechanism?
    ): Int {
        var score = 0
        if (dto.deprecatedAt == null) score += 20

        if (preferredReleaseMechanism != null) {
            if (dto.releaseMechanism == preferredReleaseMechanism) {
                score += 100
            } else if (preferredReleaseMechanism == ReleaseMechanism.ER && dto.releaseMechanism == ReleaseMechanism.CR) {
                score += 40
            } else if (preferredReleaseMechanism == ReleaseMechanism.CR && dto.releaseMechanism == ReleaseMechanism.ER) {
                score += 40
            }
        }

        val nameZh = dto.genericNameZh.trim().lowercase(Locale.ROOT)
        val nameEn = dto.genericNameEn?.trim()?.lowercase(Locale.ROOT).orEmpty()

        when {
            nameZh == normalizedQuery || nameEn == normalizedQuery -> score += 80
            nameZh.startsWith(normalizedQuery) || (nameEn.isNotEmpty() && nameEn.startsWith(normalizedQuery)) -> score += 55
            strippedQuery.length >= 2 && (nameZh.contains(strippedQuery) || (nameEn.isNotEmpty() && nameEn.contains(strippedQuery))) -> score += 35
            nameZh.contains(normalizedQuery) || (nameEn.isNotEmpty() && nameEn.contains(normalizedQuery)) -> score += 25
        }
        return score
    }
}
