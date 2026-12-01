package com.isaakhanimann.journal.data.catalog

import kotlinx.serialization.Serializable

/**
 * 临床释药机制（对应 core-pharma-schema-v1.sql 中 clinical_drug_concept.release_mechanism）。
 */
@Serializable
enum class ReleaseMechanism {
    IR,
    ER,
    EC,
    ODT,
    OTHER
}

/**
 * 上市药品来源类型（对应 manufactured_product_variant.origin_type）。
 */
@Serializable
enum class ProductOriginType {
    DOMESTIC,
    IMPORTED,
    UNKNOWN
}

/**
 * 包装码映射类型（对应 package_code_mapping.code_type）。
 */
@Serializable
enum class PackageCodeType {
    CN_7_PREFIX,
    EAN_13,
    GS1_GTIN
}

/**
 * L1 活性成分层领域模型。
 */
@Serializable
data class ActiveMoietyDto(
    val moietyId: String,
    val canonicalNameZh: String,
    val canonicalNameEn: String? = null,
    val atcCode: String? = null,
    val halfLifeHours: Double? = null,
    val tmaxHours: Double? = null,
    val washoutHours: Double? = null,
    val cyp450ProfileJson: String? = null,
    val contraindicationSummaryZh: String? = null
)

/**
 * L2 临床通用名与释放剂型层领域模型。
 */
@Serializable
data class ClinicalDrugConceptDto(
    val conceptId: String,
    val genericNameZh: String,
    val genericNameEn: String? = null,
    val dosageForm: String,
    val releaseMechanism: ReleaseMechanism = ReleaseMechanism.OTHER,
    val route: String,
    val isCompound: Boolean = false,
    val riskBannerZh: String? = null
)

/**
 * L1 <-> L2 复方组分映射领域模型。
 */
@Serializable
data class ConceptMoietyComponentDto(
    val conceptId: String,
    val moietyId: String,
    val strengthValue: Double? = null,
    val strengthUnit: String? = null,
    val sortOrder: Int = 0
)

/**
 * L3 上市品种与国产/进口变种层领域模型。
 */
@Serializable
data class ManufacturedProductVariantDto(
    val variantId: String,
    val conceptId: String,
    val brandNameZh: String? = null,
    val manufacturerZh: String? = null,
    val originType: ProductOriginType = ProductOriginType.UNKNOWN,
    val approvalNumber: String? = null,
    val specLabelZh: String,
    val doseUnitZh: String,
    val unitsPerPack: Double? = null
)

/**
 * L4 包装赋码映射层领域模型。
 */
@Serializable
data class PackageCodeMappingDto(
    val codeType: PackageCodeType,
    val codePrefixOrGtin: String,
    val variantId: String,
    val packQuantity: Double? = null
)

/**
 * CYP450 与药效非指令性相互作用规则领域模型。
 */
@Serializable
data class DrugInteractionRuleDto(
    val ruleId: String,
    val moietyIdA: String,
    val moietyIdB: String,
    val mechanismType: String,
    val severityLevel: String,
    val summaryZh: String,
    val detailZh: String? = null,
    val sourceRef: String? = null
)

/**
 * 精神活性动力学桥接模型。
 */
@Serializable
data class PsychoactiveProfileDto(
    val moietyId: String,
    val psychonautSubstanceName: String? = null,
    val onsetHours: Double? = null,
    val peakHours: Double? = null,
    val totalDurationHours: Double? = null,
    val bioavailabilityFraction: Double? = null,
    val pkRole: String? = null,
    val activeMetaboliteName: String? = null,
    val activeMetaboliteHalfLifeHours: Double? = null,
    val notesZh: String? = null
)

/**
 * 临床药品聚合详情（跨 L1-L3）。
 */
@Serializable
data class ClinicalDrugDetailDto(
    val concept: ClinicalDrugConceptDto,
    val components: List<ConceptMoietyComponentDto> = emptyList(),
    val moieties: List<ActiveMoietyDto> = emptyList(),
    val variants: List<ManufacturedProductVariantDto> = emptyList()
)

/**
 * 四层药理只读分片库检索契约接口。
 */
interface ClinicalDrugCatalogReader {
    suspend fun isReady(): Boolean
    suspend fun searchConcepts(query: String, limit: Int = 30): List<ClinicalDrugConceptDto>
    suspend fun getConceptDetail(conceptId: String): ClinicalDrugDetailDto?
    suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto?
    suspend fun findVariantsByConceptId(conceptId: String): List<ManufacturedProductVariantDto>
    suspend fun resolvePackageCode(codeType: PackageCodeType, codePrefixOrGtin: String): PackageCodeMappingDto?
    suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalDrugConceptDto?
    suspend fun findInteractionsBetweenMoieties(moietyIds: Set<String>): List<DrugInteractionRuleDto>
    suspend fun getPsychoactiveProfile(moietyId: String): PsychoactiveProfileDto?
}
