package com.isaakhanimann.journal.data.catalog

import com.isaakhanimann.journal.data.substances.AdministrationRoute
import com.isaakhanimann.journal.data.substances.classes.Category
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.data.substances.classes.SubstanceWithCategories
import com.isaakhanimann.journal.data.substances.classes.roa.Roa
import com.isaakhanimann.journal.data.substances.repositories.SubstanceRepositoryInterface
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormulationBindingResolverTest {

    @Test
    fun loadReleaseOptions_filtersByRouteToPreventCrossRouteMismatch() = runBlocking {
        // 模拟雌二醇：仅存在 ORAL:IR 片剂与 TRANSDERMAL:ER 透皮贴剂（跨途径）
        val estradiolOralIr = ClinicalFormulationDto(
            formulationId = "frm:estradiol:tablet:ir:2mg",
            genericNameZh = "戊酸雌二醇片 (2mg)",
            genericNameEn = "Estradiol Valerate Tablet 2mg",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            halfLifeHours = 14.0,
            tmaxHours = 2.0,
        )
        val estradiolPatchEr = ClinicalFormulationDto(
            formulationId = "frm:estradiol:patch:er:50mcg",
            genericNameZh = "雌二醇透皮贴剂",
            genericNameEn = "Estradiol Transdermal Patch",
            dosageForm = "透皮贴剂",
            releaseMechanism = ReleaseMechanism.ER,
            route = "TRANSDERMAL",
            halfLifeHours = 14.0,
            tmaxHours = 12.0,
            releaseDurationHours = 72.0,
            pkRole = ClinicalPkRole.EXTENDED_RELEASE,
        )

        val estradiolSub = makeSubstance(
            name = "Estradiol",
            moietyId = "moi:estradiol",
            formulationId = estradiolOralIr.formulationId,
            releaseMechanism = "IR",
            routes = listOf(AdministrationRoute.ORAL),
        )
        val reader = FakeCatalogReader(
            moietyIdToFormulations = mapOf(
                "moi:estradiol" to listOf(estradiolOralIr, estradiolPatchEr)
            )
        )
        val repo = FakeSubstanceRepo(listOf(estradiolSub))

        // 编辑 ORAL 口服记录时，不得弹出 TRANSDERMAL:ER 透皮贴剂选项
        val oralOptions = FormulationBindingResolver.loadReleaseOptionsForIngestion(
            substanceName = "Estradiol",
            currentFormulationId = estradiolOralIr.formulationId,
            substanceRepo = repo,
            catalogReader = reader,
            route = AdministrationRoute.ORAL,
            isZh = true,
        )
        assertTrue("Cross-route TRANSDERMAL:ER must not be offered on an ORAL ingestion", oralOptions.isEmpty())
    }

    @Test
    fun loadReleaseOptions_sameRouteMultiReleaseSelectsMatchingRouteRepresentatives() = runBlocking {
        // 模拟美托洛尔：同时含 INTRAVENOUS:IR 注射液、ORAL:IR 平片、ORAL:ER 缓释片
        val ivIr = ClinicalFormulationDto(
            formulationId = "frm:metoprolol:injection:ir:5mg",
            genericNameZh = "酒石酸美托洛尔注射液",
            genericNameEn = "Metoprolol Tartrate Injection",
            dosageForm = "注射液",
            releaseMechanism = ReleaseMechanism.IR,
            route = "INTRAVENOUS",
            halfLifeHours = 3.5,
            tmaxHours = 0.05,
        )
        val oralIr25 = ClinicalFormulationDto(
            formulationId = "frm:metoprolol:tablet:ir:25mg",
            genericNameZh = "酒石酸美托洛尔片 (25mg)",
            genericNameEn = "Metoprolol Tartrate Tablet 25mg",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            halfLifeHours = 3.5,
            tmaxHours = 1.5,
        )
        val oralIr50 = oralIr25.copy(
            formulationId = "frm:metoprolol:tablet:ir:50mg",
            genericNameZh = "酒石酸美托洛尔片 (50mg)",
            genericNameEn = "Metoprolol Tartrate Tablet 50mg",
        )
        val oralEr475 = ClinicalFormulationDto(
            formulationId = "frm:metoprolol:tablet:er:47_5mg",
            genericNameZh = "琥珀酸美托洛尔缓释片 (47.5mg)",
            genericNameEn = "Metoprolol Succinate ER Tablet 47.5mg",
            dosageForm = "缓释片",
            releaseMechanism = ReleaseMechanism.ER,
            route = "ORAL",
            halfLifeHours = 4.0,
            tmaxHours = 7.0,
            releaseDurationHours = 20.0,
            pkRole = ClinicalPkRole.EXTENDED_RELEASE,
        )

        val metoIrSub = makeSubstance(
            name = "Metoprolol",
            moietyId = "moi:metoprolol",
            formulationId = oralIr25.formulationId,
            releaseMechanism = "IR",
            routes = listOf(AdministrationRoute.ORAL),
        )
        val metoErSub = makeSubstance(
            name = "Metoprolol Succinate Extended-Release Tablet",
            moietyId = "moi:metoprolol",
            formulationId = oralEr475.formulationId,
            releaseMechanism = "ER",
            pkRole = "EXTENDED_RELEASE",
            routes = listOf(AdministrationRoute.ORAL),
        )

        val details = mapOf(
            ivIr.formulationId to makeDetail(ivIr, "moi:metoprolol", 5.0),
            oralIr25.formulationId to makeDetail(oralIr25, "moi:metoprolol", 25.0),
            oralIr50.formulationId to makeDetail(oralIr50, "moi:metoprolol", 50.0),
            oralEr475.formulationId to makeDetail(oralEr475, "moi:metoprolol", 47.5),
        )
        val reader = FakeCatalogReader(
            moietyIdToFormulations = mapOf(
                "moi:metoprolol" to listOf(ivIr, oralIr25, oralIr50, oralEr475)
            ),
            detailsById = details,
        )
        val repo = FakeSubstanceRepo(listOf(metoIrSub, metoErSub))

        val oralOptions = FormulationBindingResolver.loadReleaseOptionsForIngestion(
            substanceName = "Metoprolol",
            currentFormulationId = null,
            substanceRepo = repo,
            catalogReader = reader,
            route = AdministrationRoute.ORAL,
            isZh = false,
        )
        assertEquals(2, oralOptions.size)
        val irOpt = oralOptions.first { it.releaseBucketKey == "IR" }
        val erOpt = oralOptions.first { it.releaseBucketKey == "ER_CR" }

        // IR 桶代表制剂必须是 ORAL 平片，绝不能选中排在前面的 INTRAVENOUS 注射液
        assertEquals(oralIr25.formulationId, irOpt.formulationId)
        assertEquals("Metoprolol", irOpt.linkedSubstanceName)
        assertEquals(oralEr475.formulationId, erOpt.formulationId)
        assertEquals("Metoprolol Succinate Extended-Release Tablet", erOpt.linkedSubstanceName)

        // 按剂量 50mg 解析同桶最佳规格应命中 50mg 平片
        val resolved50 = FormulationBindingResolver.resolveBestFormulationId(
            substance = metoIrSub,
            dose = 50.0,
            units = "mg",
            route = AdministrationRoute.ORAL,
            catalogReader = reader,
        )
        assertEquals(oralIr50.formulationId, resolved50)
    }

    private fun makeSubstance(
        name: String,
        moietyId: String,
        formulationId: String,
        releaseMechanism: String,
        pkRole: String? = null,
        routes: List<AdministrationRoute> = listOf(AdministrationRoute.ORAL),
    ) = Substance(
        name = name,
        commonNames = emptyList(),
        url = "",
        isApproved = true,
        tolerance = null,
        crossTolerances = emptyList(),
        addictionPotential = null,
        toxicities = emptyList(),
        categories = emptyList(),
        roas = routes.map { Roa(route = it, roaDose = null, roaDuration = null, bioavailability = null) },
        pharmacokinetics = Pharmacokinetics(halfLifeHours = 4.0, pkRole = pkRole, releaseMechanism = releaseMechanism),
        clinicalMoietyId = moietyId,
        clinicalFormulationId = formulationId,
        clinicalReleaseMechanism = releaseMechanism,
    )

    private fun makeDetail(
        form: ClinicalFormulationDto,
        moietyId: String,
        mg: Double,
    ) = ClinicalFormulationDetailDto(
        formulation = form,
        components = listOf(FormulationComponentDto(form.formulationId, moietyId, mg, "mg", mg, 0)),
        moieties = listOf(ActiveMoietyDto(moietyId = moietyId, canonicalNameZh = moietyId, canonicalNameEn = moietyId)),
    )

    private class FakeSubstanceRepo(
        private val items: List<Substance>,
    ) : SubstanceRepositoryInterface {
        override fun getAllSubstances(): List<Substance> = items
        override fun getAllSubstancesWithCategories(): List<SubstanceWithCategories> = emptyList()
        override fun getAllCategories(): List<Category> = emptyList()
        override fun getSubstance(substanceName: String): Substance? =
            items.firstOrNull { it.name.equals(substanceName, ignoreCase = true) }
        override fun getCategory(categoryName: String): Category? = null
        override fun getSubstanceWithCategories(substanceName: String): SubstanceWithCategories? = null
    }

    private class FakeCatalogReader(
        private val moietyIdToFormulations: Map<String, List<ClinicalFormulationDto>> = emptyMap(),
        private val detailsById: Map<String, ClinicalFormulationDetailDto> = emptyMap(),
    ) : ClinicalDrugCatalogReader {
        override suspend fun isReady(): Boolean = true
        override suspend fun searchFormulations(query: String, limit: Int): List<ClinicalFormulationDto> = emptyList()
        override suspend fun getFormulationDetail(formulationId: String): ClinicalFormulationDetailDto? = detailsById[formulationId]
        override suspend fun findFormulationsByMoietyId(moietyId: String): List<ClinicalFormulationDto> =
            moietyIdToFormulations[moietyId].orEmpty()
        override suspend fun getVariantById(variantId: String): ManufacturedProductVariantDto? = null
        override suspend fun findVariantsByFormulationId(formulationId: String): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun findVariantsByApprovalNumber(approvalNumber: String): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun findVariantsByBoxText(
            genericNameQuery: String,
            specQuery: String?,
            manufacturerQuery: String?,
            limit: Int
        ): List<ManufacturedProductVariantDto> = emptyList()
        override suspend fun resolvePackageCode(codeType: PackageCodeType, codePrefixOrGtin: String): PackageCodeMappingDto? = null
        override suspend fun resolveLegacySubstanceName(substanceName: String): ClinicalFormulationDto? = null
        override suspend fun findInteractionRules(
            moietyIds: Set<String>,
            pharmaClassCodes: Set<String>,
            cypSubstrateEnzymes: Set<String>
        ): List<DrugInteractionRuleDto> = emptyList()
    }
}
