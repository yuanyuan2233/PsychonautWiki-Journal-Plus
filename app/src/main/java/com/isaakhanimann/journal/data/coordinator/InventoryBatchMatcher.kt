package com.isaakhanimann.journal.data.coordinator

import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxGroupKeyResolver
import com.isaakhanimann.journal.ui.tabs.medicinebox.inventory.MedicineBoxSnapshotCodec
import java.util.Locale

data class BatchMatchQuery(
    val profileId: String,
    val formulationId: String? = null,
    val groupKeys: Set<String> = emptySet(),
    val normalizedNames: Set<String> = emptySet(),
    val isCompoundQuery: Boolean = false
)

/**
 * Pure Kotlin multi-tier FEFO candidate matcher for medication inventory batches.
 *
 * Priority tiers:
 * 1. Exact formulationId match (preserves IR vs ER specificity when both are bound).
 * 2. Exact groupKey match (moiety/compound/form/legacy, strictly isolating single vs compound).
 * 3. Exact normalized name match against legacyName, legacy groupKey suffix, or OCR snapshot names.
 * 4. Safe core-name containment match for non-compound batches (e.g., logging "Sertraline" -> zh
 *    generic matches a batch titled with salt + dosage form suffix, without crossing compounds).
 *
 * Within every tier, batches are ordered strictly by FEFO (earliest expiryEpochDay first, null
 * expiry last, then lowest id) and expired/archived/empty/other-profile batches are excluded.
 */
object InventoryBatchMatcher {

    private const val EPSILON = 1e-6
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val PAREN_REGEX = Regex("""[（(][^）)]*[）)]""")
    private val ASCII_WORD_REGEX = Regex("""[a-z0-9]+""")

    fun selectFefoCandidates(
        allBatches: List<InventoryBatch>,
        query: BatchMatchQuery,
        todayEpochDay: Long
    ): List<InventoryBatch> {
        val cleanFormId = query.formulationId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanGroupKeys = query.groupKeys
            .map { normalizeLower(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        val cleanNames = buildExpandedNormalizedNames(query.normalizedNames)

        if (cleanFormId == null && cleanGroupKeys.isEmpty() && cleanNames.isEmpty()) {
            return emptyList()
        }

        val eligible = allBatches.filter { batch ->
            batch.profileId == query.profileId &&
                !batch.isArchived &&
                batch.currentQty.isFinite() &&
                batch.currentQty > EPSILON &&
                (batch.expiryEpochDay == null || batch.expiryEpochDay >= todayEpochDay)
        }

        val tiered = ArrayList<Pair<Int, InventoryBatch>>(eligible.size)
        for (batch in eligible) {
            val tier = resolveMatchTier(
                batch = batch,
                cleanFormId = cleanFormId,
                cleanGroupKeys = cleanGroupKeys,
                cleanNames = cleanNames,
                isCompoundQuery = query.isCompoundQuery
            )
            if (tier != null) {
                tiered += tier to batch
            }
        }

        return tiered
            .sortedWith(
                compareBy<Pair<Int, InventoryBatch>> { it.first }
                    .thenBy { it.second.expiryEpochDay == null }
                    .thenBy { it.second.expiryEpochDay ?: Long.MAX_VALUE }
                    .thenBy { it.second.id }
            )
            .map { it.second }
    }

    private fun resolveMatchTier(
        batch: InventoryBatch,
        cleanFormId: String?,
        cleanGroupKeys: Set<String>,
        cleanNames: Set<String>,
        isCompoundQuery: Boolean
    ): Int? {
        val batchIsCompound = batch.groupKey.startsWith(MedicineBoxGroupKeyResolver.PREFIX_COMPOUND, ignoreCase = true)

        // Tier 1: Exact formulationId match
        if (cleanFormId != null && !batch.formulationId.isNullOrBlank()) {
            if (batch.formulationId.trim().equals(cleanFormId, ignoreCase = true)) {
                return 1
            }
        }

        // Strict bidirectional isolation: never cross-deduct between single-ingredient and compound batches.
        if (batchIsCompound != isCompoundQuery) {
            return null
        }

        // Tier 2: Exact groupKey match
        val normBatchGroupKey = normalizeLower(batch.groupKey)
        if (normBatchGroupKey.isNotEmpty() && normBatchGroupKey in cleanGroupKeys) {
            return 2
        }

        // Collect batch-side normalized names (legacyName, legacy groupKey body, snapshot generic/brand)
        val batchNames = collectBatchNames(batch)
        if (batchNames.isEmpty() || cleanNames.isEmpty()) {
            return null
        }

        // Tier 3: Exact normalized name match
        if (batchNames.any { it in cleanNames }) {
            return 3
        }

        // Tier 4: Safe core-name containment match (only for non-compound batches and queries)
        if (!batchIsCompound && !isCompoundQuery) {
            for (queryName in cleanNames) {
                if (!isEligibleForContainment(queryName)) continue
                for (batchName in batchNames) {
                    if (matchesSafelyByContainment(container = batchName, token = queryName) ||
                        matchesSafelyByContainment(container = queryName, token = batchName)
                    ) {
                        return 4
                    }
                }
            }
        }

        return null
    }

    private fun collectBatchNames(batch: InventoryBatch): Set<String> {
        val rawNames = LinkedHashSet<String>()
        batch.legacyName?.let { rawNames += it }
        if (batch.groupKey.startsWith(MedicineBoxGroupKeyResolver.PREFIX_LEGACY, ignoreCase = true)) {
            rawNames += batch.groupKey.substring(MedicineBoxGroupKeyResolver.PREFIX_LEGACY.length)
        } else if (batch.groupKey.startsWith(MedicineBoxGroupKeyResolver.PREFIX_MOIETY, ignoreCase = true)) {
            rawNames += batch.groupKey.substring(MedicineBoxGroupKeyResolver.PREFIX_MOIETY.length)
                .replace('_', ' ')
                .replace('-', ' ')
        }
        val snapshot = MedicineBoxSnapshotCodec.decode(batch.snapshotJson)
        snapshot?.genericName?.let { rawNames += it }
        snapshot?.brandName?.let { rawNames += it }
        return buildExpandedNormalizedNames(rawNames)
    }

    private fun buildExpandedNormalizedNames(inputs: Iterable<String>): Set<String> {
        val out = LinkedHashSet<String>()
        for (raw in inputs) {
            val norm = normalizeLower(raw)
            if (norm.isNotEmpty()) {
                out += norm
                val stripped = normalizeLower(norm.replace(PAREN_REGEX, " "))
                if (stripped.isNotEmpty()) {
                    out += stripped
                }
            }
        }
        return out
    }

    private fun isEligibleForContainment(name: String): Boolean {
        if (name.isEmpty()) return false
        val hasNonAscii = name.any { it.code > 127 }
        return if (hasNonAscii) {
            name.length >= 2
        } else {
            name.length >= 4
        }
    }

    private fun matchesSafelyByContainment(container: String, token: String): Boolean {
        if (!isEligibleForContainment(token)) return false
        if (container.length <= token.length) return false
        val hasNonAscii = token.any { it.code > 127 }
        return if (hasNonAscii) {
            container.contains(token)
        } else {
            val words = ASCII_WORD_REGEX.findAll(container).map { it.value }.toSet()
            token in words
        }
    }

    internal fun normalizeLower(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
}
