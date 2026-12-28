package com.isaakhanimann.journal.data.catalog

import kotlinx.serialization.Serializable

/**
 * 临床释药工艺（对齐 core-pharma-schema-v2.sql 的 clinical_formulation.release_mechanism）。
 */
@Serializable
enum class ReleaseMechanism {
    IR,
    ER,
    CR,
    EC,
    ODT,
    DEPOT,
    OTHER
}

/**
 * 食物影响枚举（对齐 clinical_formulation.food_effect）。
 */
@Serializable
enum class FoodEffect {
    NONE,
    TAKE_WITH_FOOD,
    EMPTY_STOMACH,
    HIGH_FAT_INCREASES,
    UNKNOWN
}

/**
 * 临床药代动力学角色（对齐 clinical_formulation.pk_role）。
 */
@Serializable
enum class ClinicalPkRole {
    STANDARD,
    PRODRUG,
    EXTENDED_RELEASE,
    DEPOT_FLIP_FLOP,
    IRREVERSIBLE_INHIBITOR,
    ZERO_ORDER
}

/**
 * 活性代谢物药理角色（对齐 active_metabolite.pharmacological_role）。
 */
@Serializable
enum class MetaboliteRole {
    ACTIVE_METABOLITE,
    PRODRUG_ACTIVE,
    TOXIC_METABOLITE
}

/**
 * 上市药品来源类型（对齐 manufactured_product_variant.origin_type）。
 */
@Serializable
enum class ProductOriginType {
    DOMESTIC,
    IMPORTED,
    UNKNOWN
}

/**
 * 辅助条码映射类型（对齐 package_code_mapping.code_type）。
 */
@Serializable
enum class PackageCodeType {
    CN_7_PREFIX,
    EAN_13,
    GS1_GTIN,
    NDC,
    JAN
}

/**
 * 相互作用主体/客体匹配维度（对齐 drug_interaction_rule）。
 */
@Serializable
enum class InteractionTargetType {
    MOIETY,
    PHARMA_CLASS,
    CYP_SUBSTRATE
}

/**
 * 相互作用机制类型（对齐 drug_interaction_rule.mechanism_type）。
 */
@Serializable
enum class InteractionMechanismType {
    PK_CYP_INHIBITION,
    PK_CYP_INDUCTION,
    PK_NON_CYP_INHIBITION,
    PK_NON_CYP_INDUCTION,
    PK_PRODRUG_BLOCK,
    PD_SEROTONERGIC,
    PD_CNS_DEPRESSION,
    PD_QT_PROLONGATION,
    PD_BLEEDING,
    OTHER
}

/**
 * 相互作用非指令性风险等级（对齐 drug_interaction_rule.severity_level）。
 */
@Serializable
enum class InteractionSeverityLevel {
    INFO,
    CAUTION,
    UNSAFE,
    DANGEROUS
}

/**
 * L1 活性成分层领域模型。
 */
@Serializable
data class ActiveMoietyDto(
    val moietyId: String,
    val canonicalNameZh: String,
    val canonicalNameEn: String? = null,
    val innName: String? = null,
    val atcCode: String? = null,
    val pharmaClassCodesJson: String = "[]",
    val receptorProfileJson: String = "[]",
    val cyp450ProfileJson: String = "{}",
    val referenceHalfLifeHours: Double? = null,
    val defaultWashoutHours: Double? = null,
    val pregnancyLactationWarningZh: String? = null,
    val hepaticRenalWarningZh: String? = null,
    val contraindicationSummaryZh: String? = null,
    val pregnancyLactationWarningEn: String? = null,
    val hepaticRenalWarningEn: String? = null,
    val contraindicationSummaryEn: String? = null,
    val deprecatedAt: Long? = null,
    val replacedById: String? = null
) {
    fun localizedName(isZh: Boolean): String =
        if (isZh) canonicalNameZh else canonicalNameEn?.takeIf { it.isNotBlank() } ?: canonicalNameZh

    fun localizedPregnancyLactationWarning(isZh: Boolean): String? =
        if (isZh) pregnancyLactationWarningZh else pregnancyLactationWarningEn?.takeIf { it.isNotBlank() } ?: pregnancyLactationWarningZh

    fun localizedHepaticRenalWarning(isZh: Boolean): String? =
        if (isZh) hepaticRenalWarningZh else hepaticRenalWarningEn?.takeIf { it.isNotBlank() } ?: hepaticRenalWarningZh

    fun localizedContraindicationSummary(isZh: Boolean): String? =
        if (isZh) contraindicationSummaryZh else contraindicationSummaryEn?.takeIf { it.isNotBlank() } ?: contraindicationSummaryZh
}

/**
 * L1 子表：活性代谢物级联模型。
 */
@Serializable
data class ActiveMetaboliteDto(
    val metaboliteId: String,
    val parentMoietyId: String,
    val nameZh: String,
    val nameEn: String? = null,
    val pathwayEnzyme: String? = null,
    val formationFraction: Double = 1.0,
    val halfLifeHours: Double,
    val tmaxHours: Double? = null,
    val exposureRatio: Double = 1.0,
    /**
     * 临床房室口径（新增药物）专用的独立药理效价权重（与 formationFraction 严格解耦）。
     * 为 null 时在临床口径回退为 exposureRatio，保证既有调用方零破坏兼容。
     */
    val potencyWeight: Double? = null,
    val pharmacologicalRole: MetaboliteRole = MetaboliteRole.ACTIVE_METABOLITE
)

/**
 * L2 临床制剂与剂型级药理模型（承载剂型级 PK 参数、1/2/3 室微常数与临床安全边界）。
 */
@Serializable
data class ClinicalFormulationDto(
    val formulationId: String,
    val genericNameZh: String,
    val genericNameEn: String? = null,
    val dosageForm: String,
    val releaseMechanism: ReleaseMechanism = ReleaseMechanism.IR,
    val route: String,
    val isCompound: Boolean = false,
    val compartmentCount: Int = 1,
    val halfLifeHours: Double? = null,
    val tmaxHours: Double? = null,
    val kaHoursInv: Double? = null,
    val keHoursInv: Double? = null,
    val kcpHoursInv: Double? = null,
    val kpcHoursInv: Double? = null,
    val k13HoursInv: Double? = null,
    val k31HoursInv: Double? = null,
    val clearanceLPerH: Double? = null,
    val vdCentralL: Double? = null,
    val lagTimeHours: Double = 0.0,
    val releaseDurationHours: Double = 0.0,
    val bioavailabilityFraction: Double? = null,
    val foodEffect: FoodEffect = FoodEffect.UNKNOWN,
    val pkRole: ClinicalPkRole = ClinicalPkRole.STANDARD,
    val maxSingleDoseMg: Double? = null,
    val maxDailyDoseMg: Double? = null,
    val minIntervalHours: Double? = null,
    val riskBannerZh: String? = null,
    val riskBannerEn: String? = null,
    val deprecatedAt: Long? = null,
    val replacedById: String? = null
) {
    fun localizedGenericName(isZh: Boolean): String =
        if (isZh) genericNameZh else genericNameEn?.takeIf { it.isNotBlank() } ?: genericNameZh

    fun localizedRiskBanner(isZh: Boolean): String? =
        if (isZh) riskBannerZh else riskBannerEn?.takeIf { it.isNotBlank() } ?: riskBannerZh
}

/**
 * L1 <-> L2 复方组分映射模型。
 */
@Serializable
data class FormulationComponentDto(
    val formulationId: String,
    val moietyId: String,
    val strengthValue: Double? = null,
    val strengthUnit: String? = null,
    val strengthMgEquivalent: Double? = null,
    val sortOrder: Int = 0
)

/**
 * L3 上市品种与国产/进口变种模型（以国药准字/注册证号为 OCR 首要匹配键）。
 */
@Serializable
data class ManufacturedProductVariantDto(
    val variantId: String,
    val formulationId: String,
    val brandNameZh: String? = null,
    val manufacturerZh: String? = null,
    val originType: ProductOriginType = ProductOriginType.UNKNOWN,
    val approvalNumber: String? = null,
    val approvalNumberNormalized: String? = null,
    val insuranceCodePrefix: String? = null,
    val specLabelZh: String,
    val quantityUnitZh: String,
    val unitsPerPack: Double? = null,
    val strengthPerUnit: Double? = null,
    val strengthUnit: String? = null,
    val brandNameEn: String? = null,
    val manufacturerEn: String? = null,
    val specLabelEn: String? = null,
    val quantityUnitEn: String? = null,
    val deprecatedAt: Long? = null,
    val replacedById: String? = null
) {
    fun localizedBrandName(isZh: Boolean): String? =
        if (isZh) brandNameZh else brandNameEn?.takeIf { it.isNotBlank() } ?: brandNameZh

    fun localizedManufacturer(isZh: Boolean): String? =
        if (isZh) manufacturerZh else manufacturerEn?.takeIf { it.isNotBlank() } ?: manufacturerZh

    fun localizedSpecLabel(isZh: Boolean): String =
        if (isZh) specLabelZh else specLabelEn?.takeIf { it.isNotBlank() } ?: specLabelZh

    fun localizedQuantityUnit(isZh: Boolean): String =
        if (isZh) quantityUnitZh else quantityUnitEn?.takeIf { it.isNotBlank() } ?: quantityUnitZh
}

/**
 * 辅助条码映射模型。
 */
@Serializable
data class PackageCodeMappingDto(
    val codeType: PackageCodeType,
    val codePrefixOrGtin: String,
    val variantId: String,
    val packQuantity: Double? = null
)

/**
 * L4 临床相互作用规则模型（支持成分级与药理类/CYP 底物级规则 + 动力学乘子）。
 */
@Serializable
data class DrugInteractionRuleDto(
    val ruleId: String,
    val subjectType: InteractionTargetType,
    val subjectId: String,
    val objectType: InteractionTargetType,
    val objectId: String,
    val mechanismType: InteractionMechanismType,
    val enzymeCode: String? = null,
    val halfLifeMultiplier: Double? = null,
    val activeMetaboliteMultiplier: Double? = null,
    val isProdrugBlocked: Boolean = false,
    val severityLevel: InteractionSeverityLevel,
    val summaryZh: String,
    val detailZh: String? = null,
    val summaryEn: String? = null,
    val detailEn: String? = null,
    val sourceRef: String? = null,
    val subjectRoute: String? = null
) {
    fun localizedSummary(isZh: Boolean): String =
        if (isZh) summaryZh else summaryEn?.takeIf { it.isNotBlank() } ?: summaryZh

    fun localizedDetail(isZh: Boolean): String? =
        if (isZh) detailZh else detailEn?.takeIf { it.isNotBlank() } ?: detailZh
}

/**
 * 临床制剂聚合详情（跨 L1-L3，含多活性代谢物列表）。
 */
@Serializable
data class ClinicalFormulationDetailDto(
    val formulation: ClinicalFormulationDto,
    val components: List<FormulationComponentDto> = emptyList(),
    val moieties: List<ActiveMoietyDto> = emptyList(),
    val activeMetabolites: List<ActiveMetaboliteDto> = emptyList(),
    val variants: List<ManufacturedProductVariantDto> = emptyList()
)

/**
 * 临床库多语言规范别名记录（来自 legacy_name_alias）。
 */
@Serializable
data class ClinicalCatalogAliasDto(
    val targetType: String,
    val targetId: String,
    val displayAlias: String,
    val locale: String
)

/**
 * 临床只读分片库全量只读投影快照（按分层优先级叠读合并后供主药典与记服药使用）。
 */
@Serializable
data class ClinicalCatalogSnapshot(
    val moieties: List<ActiveMoietyDto> = emptyList(),
    val metabolites: List<ActiveMetaboliteDto> = emptyList(),
    val formulations: List<ClinicalFormulationDto> = emptyList(),
    val components: List<FormulationComponentDto> = emptyList(),
    val interactionRules: List<DrugInteractionRuleDto> = emptyList(),
    val aliases: List<ClinicalCatalogAliasDto> = emptyList(),
    val brandNamesByFormulationId: Map<String, List<String>> = emptyMap()
) {
    companion object {
        val EMPTY = ClinicalCatalogSnapshot()
    }
}

/**
 * 四层临床药理只读分片库检索契约接口。
 */
interface ClinicalDrugCatalogReader {
    suspend fun isReady(): Boolean
    suspend fun loadCatalogSnapshot(): ClinicalCatalogSnapshot = ClinicalCatalogSnapshot.EMPTY
    suspend fun searchFormulations(query: String, limit: Int = 30): List<ClinicalFormulationDto>
    suspend fun getFormulationById(formulationId: String): ClinicalFormulationDto? =
        getFormulationDetail(formulationId)?.formulation
    suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto?
    suspend fun findFormulationsByMoietyId(moietyId: String): List<ClinicalFormulationDto> = emptyList()
    suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto?
    suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto>

    /**
     * 药盒 OCR 首要匹配入口：按归一化国药准字/进口注册证号查询上市品种。
     */
    suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto>

    /**
     * 药盒 OCR 回退匹配入口：按通用名 + 可选规格/厂家模糊定位候选上市品种。
     */
    suspend fun findVariantsByBoxText(
        genericNameQuery: String,
        specQuery: String? = null,
        manufacturerQuery: String? = null,
        limit: Int = 10
    ): List<ManufacturedProductVariantDto>

    /**
     * 辅助条码匹配入口（保留全部条码通道）。
     */
    suspend fun resolvePackageCode(codeType: PackageCodeType, codePrefixOrGtin: String): PackageCodeMappingDto?

    /**
     * 旧版 Substances.json 名称/别名懒映射桥接入口。
     */
    suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto?

    /**
     * L4 相互作用查询（同时支持活性成分 ID、药理分类编码与 CYP 底物编码）。
     */
    suspend fun findInteractionRules(
        moietyIds: Set<String>,
        pharmaClassCodes: Set<String> = emptySet(),
        cypSubstrateEnzymes: Set<String> = emptySet()
    ): List<DrugInteractionRuleDto>
}
