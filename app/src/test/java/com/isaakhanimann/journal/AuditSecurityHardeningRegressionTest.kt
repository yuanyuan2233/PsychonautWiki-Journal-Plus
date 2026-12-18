package com.isaakhanimann.journal

import com.isaakhanimann.journal.data.catalog.ActiveMoietyDto
import com.isaakhanimann.journal.data.catalog.ClinicalFormulationDto
import com.isaakhanimann.journal.data.catalog.ClinicalPkRole
import com.isaakhanimann.journal.data.catalog.DrugInteractionRuleDto
import com.isaakhanimann.journal.data.catalog.InteractionMechanismType
import com.isaakhanimann.journal.data.catalog.InteractionSeverityLevel
import com.isaakhanimann.journal.data.catalog.InteractionTargetType
import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.catalog.sqlite.SqliteClinicalDrugCatalogReader
import com.isaakhanimann.journal.data.memory.FakeInventoryDao
import com.isaakhanimann.journal.data.memory.FakeRoutineDao
import com.isaakhanimann.journal.data.memory.ReplenishmentAlertLevel
import com.isaakhanimann.journal.data.memory.ReplenishmentEvaluationInput
import com.isaakhanimann.journal.data.memory.impl.DefaultReplenishmentMemoryEngine
import com.isaakhanimann.journal.data.pharma.engine.ClinicalDoseEvent
import com.isaakhanimann.journal.data.pharma.engine.ClinicalInteractionAndSafetyEngine
import com.isaakhanimann.journal.data.pharma.engine.ClinicalPkSimulator
import com.isaakhanimann.journal.data.pharma.engine.PkKineticModifier
import com.isaakhanimann.journal.data.prescription.PrescriptionPhotoVault
import com.isaakhanimann.journal.data.room.v2.InventoryBatch
import com.isaakhanimann.journal.data.room.v2.InventoryTransaction
import com.isaakhanimann.journal.data.room.v2.InventoryTxType
import com.isaakhanimann.journal.data.room.v2.UserProfile
import com.isaakhanimann.journal.data.substances.EnzymaticDdiModifier
import com.isaakhanimann.journal.data.substances.classes.Pharmacokinetics
import com.isaakhanimann.journal.data.substances.classes.Substance
import com.isaakhanimann.journal.ui.tabs.settings.JournalBackupCrypto
import com.isaakhanimann.journal.ui.tabs.settings.datapack.OutboxPrivacyHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class AuditSecurityHardeningRegressionTest {

    @Test
    fun backupCrypto_zeroesPassphraseEvenWhenEnvelopeValidationFailsEarly() {
        val pass = "SuperSecretPassphrase!".toCharArray()
        var threw = false
        try {
            JournalBackupCrypto.decrypt("{not-valid-json", pass)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue("Passphrase must be wiped even on early parse failure", pass.all { it == '\u0000' })
    }

    @Test
    fun pkSimulator_depotUsesSlowAbsorptionHalfLifeAndNonDepotScalesDefaultWashoutByCypModifier() {
        // Depot 翻转动力学：ka << ke（ka = ln(2)/720h, ke = ln(2)/24h）
        val depotMoiety = ActiveMoietyDto(
            moietyId = "moi:paliperidone",
            canonicalNameZh = "帕利哌酮",
            canonicalNameEn = "Paliperidone",
            referenceHalfLifeHours = 24.0,
            defaultWashoutHours = 120.0
        )
        val depotForm = ClinicalFormulationDto(
            formulationId = "frm:paliperidone:depot:im:100mg",
            genericNameZh = "帕利哌酮棕榈酸酯长效针剂",
            genericNameEn = "Paliperidone Palmitate Depot",
            dosageForm = "长效注射混悬液",
            releaseMechanism = ReleaseMechanism.DEPOT,
            route = "INTRAMUSCULAR",
            isCompound = false,
            halfLifeHours = 24.0,
            kaHoursInv = kotlin.math.ln(2.0) / 720.0,
            keHoursInv = kotlin.math.ln(2.0) / 24.0,
            pkRole = ClinicalPkRole.DEPOT_FLIP_FLOP
        )
        val depotRes = ClinicalPkSimulator.simulate(
            formulation = depotForm,
            doses = listOf(ClinicalDoseEvent(0.0, 100.0)),
            sampleTimesHours = listOf(0.0, 24.0, 720.0),
            primaryMoiety = depotMoiety
        )
        assertTrue("Depot effective half-life must reflect slow ka flip-flop (~720h)", depotRes.effectiveHalfLifeHours >= 700.0)
        assertTrue("Depot washout must be >= 5 * 720h = 3600h", depotRes.washoutHours >= 3600.0)

        // 非 Depot 药物存在 defaultWashoutHours 时必须按 CYP 半衰期倍率 safeHlMult 缩放
        val oralMoiety = ActiveMoietyDto(
            moietyId = "moi:midazolam",
            canonicalNameZh = "咪达唑仑",
            canonicalNameEn = "Midazolam",
            referenceHalfLifeHours = 3.0,
            defaultWashoutHours = 15.0
        )
        val oralForm = ClinicalFormulationDto(
            formulationId = "frm:midazolam:tablet:ir:7_5mg",
            genericNameZh = "咪达唑仑片",
            genericNameEn = "Midazolam Tablet",
            dosageForm = "片剂",
            releaseMechanism = ReleaseMechanism.IR,
            route = "ORAL",
            isCompound = false,
            halfLifeHours = 3.0,
            pkRole = ClinicalPkRole.STANDARD
        )
        val inhibitedRes = ClinicalPkSimulator.simulate(
            formulation = oralForm,
            doses = listOf(ClinicalDoseEvent(0.0, 7.5)),
            sampleTimesHours = listOf(0.0, 3.0),
            primaryMoiety = oralMoiety,
            kineticModifier = PkKineticModifier(halfLifeMultiplier = 2.5)
        )
        assertEquals(37.5, inhibitedRes.washoutHours, 1e-6)
    }

    @Test
    fun interactionEngine_bucketAggregationIsOrderIndependentAndSummaryZhIncludesDirection() {
        val victim = ActiveMoietyDto(
            moietyId = "moi:victim",
            canonicalNameZh = "受害药",
            canonicalNameEn = "VictimDrug",
            cyp450ProfileJson = """{"substrates":["CYP3A4","CYP2D6"]}"""
        )
        val strongInhibitor = ActiveMoietyDto(
            moietyId = "moi:inh",
            canonicalNameZh = "强抑制药",
            canonicalNameEn = "StrongInh",
            cyp450ProfileJson = """{"strongInhibitors":["CYP3A4"]}"""
        )
        val strongInducer = ActiveMoietyDto(
            moietyId = "moi:ind",
            canonicalNameZh = "强诱导药",
            canonicalNameEn = "StrongInd",
            cyp450ProfileJson = """{"strongInducers":["CYP2D6"]}"""
        )

        val ruleHighInh = DrugInteractionRuleDto(
            ruleId = "r_inh",
            subjectType = InteractionTargetType.MOIETY,
            subjectId = "moi:inh",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:victim",
            mechanismType = InteractionMechanismType.PK_CYP_INHIBITION,
            enzymeCode = "CYP3A4",
            halfLifeMultiplier = 15.0,
            activeMetaboliteMultiplier = 1.0,
            severityLevel = InteractionSeverityLevel.UNSAFE,
            summaryZh = "强抑制"
        )
        val ruleStrongInd = DrugInteractionRuleDto(
            ruleId = "r_ind",
            subjectType = InteractionTargetType.MOIETY,
            subjectId = "moi:ind",
            objectType = InteractionTargetType.MOIETY,
            objectId = "moi:victim",
            mechanismType = InteractionMechanismType.PK_CYP_INDUCTION,
            enzymeCode = "CYP2D6",
            halfLifeMultiplier = 0.2,
            activeMetaboliteMultiplier = 1.0,
            severityLevel = InteractionSeverityLevel.UNSAFE,
            summaryZh = "强诱导"
        )

        val reportAB = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(victim, strongInhibitor, strongInducer),
            rules = listOf(ruleHighInh, ruleStrongInd)
        )
        val reportBA = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(victim, strongInducer, strongInhibitor),
            rules = listOf(ruleStrongInd, ruleHighInh)
        )

        val modAB = reportAB.kineticModifiersByMoiety["moi:victim"]!!
        val modBA = reportBA.kineticModifiersByMoiety["moi:victim"]!!
        // 15.0 * 0.2 = 3.0，不应因先截断为 10.0 再乘 0.2 而变成 2.0，且顺序完全无关
        assertEquals(3.0, modAB.halfLifeMultiplier, 1e-6)
        assertEquals(modAB.halfLifeMultiplier, modBA.halfLifeMultiplier, 1e-6)

        // 自动 CYP 推导的 summaryZh 必须明确包含抑制/诱导方向
        val autoReport = ClinicalInteractionAndSafetyEngine.evaluateInteractions(
            activeMoieties = listOf(victim, strongInhibitor, strongInducer),
            rules = emptyList()
        )
        val inhFinding = autoReport.findings.first { it.mechanismType == InteractionMechanismType.PK_CYP_INHIBITION }
        val indFinding = autoReport.findings.first { it.mechanismType == InteractionMechanismType.PK_CYP_INDUCTION }
        assertTrue(inhFinding.summaryZh.contains("抑制"))
        assertTrue(indFinding.summaryZh.contains("诱导"))
    }

    @Test
    fun enzymaticDdiModifier_parsesDualInhibitionAndInductionInSingleClauseWithoutComma() {
        val dualDrugEn = Substance(
            name = "DualModEn",
            commonNames = emptyList(),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                cypEnzymes = listOf("Strong CYP2D6 inhibitor and moderate CYP3A4 inducer")
            )
        )
        val profileEn = EnzymaticDdiModifier.extractStructuredCypProfile(dualDrugEn)
        assertTrue(profileEn.strongInhibitors.contains("CYP2D6"))
        assertTrue(profileEn.moderateInducers.contains("CYP3A4"))
        assertFalse(profileEn.strongInhibitors.contains("CYP3A4"))

        val dualDrugSameCypZh = Substance(
            name = "DualSameCypZh",
            commonNames = emptyList(),
            url = "",
            isApproved = true,
            tolerance = null,
            crossTolerances = emptyList(),
            addictionPotential = null,
            toxicities = emptyList(),
            categories = emptyList(),
            roas = emptyList(),
            pharmacokinetics = Pharmacokinetics(
                cypEnzymes = listOf("CYP3A4 抑制剂且诱导剂")
            )
        )
        val profileSame = EnzymaticDdiModifier.extractStructuredCypProfile(dualDrugSameCypZh)
        assertTrue(profileSame.moderateInhibitors.contains("CYP3A4"))
        assertTrue(profileSame.moderateInducers.contains("CYP3A4"))
    }

    @Test
    fun replenishmentEngine_preservesTrueAlertLevelWhenNotifyDisabledAndEscalatesExpiredToUrgent() = runBlocking {
        val now = Instant.parse("2026-06-01T10:00:00Z")
        val inventoryDao = FakeInventoryDao()
        val routineDao = FakeRoutineDao()
        val engine = DefaultReplenishmentMemoryEngine(
            inventoryDao = inventoryDao,
            routineDao = routineDao,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            forTest = true
        )

        // !notifyEnabled 不应掩盖 EMPTY，仅标记 isSnoozed = true
        val emptySilent = engine.evaluateSingleWithPolicy(
            input = ReplenishmentEvaluationInput(
                profileId = UserProfile.DEFAULT_ID,
                targetKey = "med_empty",
                displayName = "Empty Med",
                unit = "tablet",
                activeBatchesInitialQty = 30.0,
                currentRemainingQty = 0.0
            ),
            notifyEnabled = false,
            now = now
        )
        assertEquals(ReplenishmentAlertLevel.EMPTY, emptySilent.alertLevel)
        assertTrue(emptySilent.isSnoozed)

        // 当日过期或已过期库存（<= 0 天）必须升级至 LOW_URGENT
        val expiringToday = engine.evaluateSingleWithPolicy(
            input = ReplenishmentEvaluationInput(
                profileId = UserProfile.DEFAULT_ID,
                targetKey = "med_expiring",
                displayName = "Expiring Med",
                unit = "tablet",
                activeBatchesInitialQty = 30.0,
                currentRemainingQty = 25.0
            ),
            earliestExpiryDaysRemaining = 0L,
            expiryWarnDays = 30,
            now = now
        )
        assertEquals(ReplenishmentAlertLevel.LOW_URGENT, expiringToday.alertLevel)

        // 事务变更应通过响应式 Flow 触发告警重算
        inventoryDao.seedBatches(
            InventoryBatch(
                id = 1L,
                groupKey = "prn_reactive",
                legacyName = "PRN Reactive",
                initialQty = 100.0,
                currentQty = 40.0,
                qtyUnit = "tablet"
            )
        )
        assertTrue(engine.observeActiveAlerts(UserProfile.DEFAULT_ID).first().isEmpty())

        inventoryDao.insertTransaction(
            InventoryTransaction(
                id = 1L,
                batchId = 1L,
                txType = InventoryTxType.CONSUME,
                deltaQty = -240.0,
                balanceAfter = 40.0,
                createdAt = now.minus(1, ChronoUnit.DAYS).toEpochMilli()
            )
        )
        val reactiveAlerts = engine.observeActiveAlerts(UserProfile.DEFAULT_ID).first()
        assertEquals(1, reactiveAlerts.size)
        assertEquals(ReplenishmentAlertLevel.LOW_URGENT, reactiveAlerts.first().alertLevel)
    }

    @Test
    fun outboxPrivacyAudit_blocksSensitiveTargetKeyWhileAllowingDrugAndBarcodeKeys() {
        val cleanKey = OutboxPrivacyHelper.auditItemPrivacy(
            targetKey = "6901234567890",
            payloadJson = """{"dosageForm":"tablet","strengthMg":500}"""
        )
        assertTrue(cleanKey.isClean)

        val cleanTrace = OutboxPrivacyHelper.auditItemPrivacy(
            targetKey = "81234567890123456789",
            payloadJson = """{"dosageForm":"tablet"}"""
        )
        assertTrue(cleanTrace.isClean)

        val leakedEmail = OutboxPrivacyHelper.auditItemPrivacy(
            targetKey = "user@example.com",
            payloadJson = """{"dosageForm":"tablet"}"""
        )
        assertFalse(leakedEmail.isClean)

        val leakedProfile = OutboxPrivacyHelper.auditItemPrivacy(
            targetKey = "profile_id:self",
            payloadJson = """{"dosageForm":"tablet"}"""
        )
        assertFalse(leakedProfile.isClean)
    }

    @Test
    fun prescriptionPhotoVault_encryptsWithoutCustomIvForKeyStoreLikeKeysAndMigratesLegacyFallbackKey() {
        val rawKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val plaintext = "prescription-jpeg-bytes-sample".toByteArray(Charsets.UTF_8)

        // 1. 模拟 AndroidKeyStore（非 SecretKeySpec）：必须走无自定义 IV 路径并由 Cipher 产出 12 字节 IV
        val nonSpecKey = object : SecretKey {
            override fun getAlgorithm(): String = "AES"
            override fun getFormat(): String = "RAW"
            override fun getEncoded(): ByteArray = rawKey.copyOf()
        }
        val (ksIv, ksCiphertext) = PrescriptionPhotoVault.encryptAesGcm(nonSpecKey, plaintext)
        assertEquals(12, ksIv.size)
        assertArrayEquals(plaintext, PrescriptionPhotoVault.decryptAesGcm(nonSpecKey, ksIv, ksCiphertext))

        // 2. 回退密钥（SecretKeySpec）同样可加密解密且不复用 IV
        val fallbackKey = SecretKeySpec(rawKey, "AES")
        val (fbIv1, fbCt1) = PrescriptionPhotoVault.encryptAesGcm(fallbackKey, plaintext)
        val (fbIv2, fbCt2) = PrescriptionPhotoVault.encryptAesGcm(fallbackKey, plaintext)
        assertEquals(12, fbIv1.size)
        assertFalse("两次加密必须生成独立随机 IV", fbIv1.contentEquals(fbIv2))
        assertArrayEquals(plaintext, PrescriptionPhotoVault.decryptAesGcm(fallbackKey, fbIv1, fbCt1))
        assertArrayEquals(plaintext, PrescriptionPhotoVault.decryptAesGcm(fallbackKey, fbIv2, fbCt2))

        // 3. 历史同目录 .vault_key 必须自动迁至独立目录并清理旧文件
        val tmpRoot = Files.createTempDirectory("rx_vault_mig_test").toFile()
        try {
            val legacyFile = File(File(tmpRoot, "prescriptions").apply { mkdirs() }, ".vault_key")
            legacyFile.writeBytes(rawKey)
            val targetFile = File(File(tmpRoot, "no_backup/prescription_vault_keys"), ".vault_key")

            val resolved = PrescriptionPhotoVault.migrateLegacyFallbackKey(legacyFile, targetFile)
            assertEquals(targetFile, resolved)
            assertTrue("新目录密钥文件必须存在", targetFile.isFile)
            assertArrayEquals(rawKey, targetFile.readBytes())
            assertFalse("旧密文目录下的明文 .vault_key 必须被删除", legacyFile.exists())
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun catalogReader_normalizesApprovalNumberUniformlyAndBuildsLegacyQueryCandidates() {
        assertEquals("H20150630", SqliteClinicalDrugCatalogReader.normalizeApprovalNumber("国药准字H20150630"))
        assertEquals("H20150630", SqliteClinicalDrugCatalogReader.normalizeApprovalNumber(" 国药准字 H-20150630 "))
        assertEquals("H20150630", SqliteClinicalDrugCatalogReader.normalizeApprovalNumber("H20150630"))
        assertEquals("H20150630", SqliteClinicalDrugCatalogReader.normalizeApprovalNumber("进口药品注册证号 H20150630"))
        assertEquals("HJ20150630", SqliteClinicalDrugCatalogReader.normalizeApprovalNumber("国药准字HJ20150630"))

        val candidates = SqliteClinicalDrugCatalogReader.approvalNumberQueryCandidates("国药准字H20150630")
        assertEquals(listOf("H20150630", "国药准字H20150630"), candidates)
        assertEquals(candidates, SqliteClinicalDrugCatalogReader.approvalNumberQueryCandidates("H20150630"))
    }

    @Test
    fun auditHardeningStructuralGates_ocrDrain_nonCancellableCleanup_bootTimeout_andDeferredFilesRemoved() {
        val mainDir = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }
            ?: error("Cannot locate app/src/main")

        val ocrSrc = File(mainDir, "java/com/isaakhanimann/journal/data/ocr/NcnnOfflineOcrEngine.kt").readText(Charsets.UTF_8)
        assertTrue(
            "NcnnOfflineOcrEngine 必须在解锁后执行 drainPendingReleaseIfIdle() 消除 TOCTOU 竞态",
            ocrSrc.contains("drainPendingReleaseIfIdle()") && ocrSrc.contains("while (pendingRelease)")
        )

        val rxVmSrc = File(
            mainDir,
            "java/com/isaakhanimann/journal/ui/tabs/medicinebox/prescription/PrescriptionInboundViewModel.kt"
        ).readText(Charsets.UTF_8)
        assertTrue(
            "PrescriptionInboundViewModel 协程取消时必须在 NonCancellable 中清理孤儿照片",
            rxVmSrc.contains("withContext(NonCancellable)")
        )

        val bootSrc = File(mainDir, "java/com/isaakhanimann/journal/data/routine/RoutineBootReceiver.kt").readText(Charsets.UTF_8)
        assertTrue(
            "RoutineBootReceiver 必须为 goAsync() 设置 withTimeout 防止广播 ANR",
            bootSrc.contains("withTimeout(RECONCILE_TIMEOUT_MS)") && bootSrc.contains("TimeoutCancellationException")
        )

        val appModuleSrc = File(mainDir, "java/com/isaakhanimann/journal/di/AppModule.kt").readText(Charsets.UTF_8)
        assertFalse(
            "AppModule 不应继续暴露无调用方的 AnonymousContributionOutboxDao",
            appModuleSrc.contains("provideAnonymousContributionOutboxDao")
        )

        assertFalse(
            "已清理的 SqliteRegionPharmacyReader.kt 不应残留",
            File(mainDir, "java/com/isaakhanimann/journal/data/catalog/sqlite/SqliteRegionPharmacyReader.kt").exists()
        )
        assertFalse(
            "已清理的 AnonymousOutboxEntry.kt 不应残留",
            File(mainDir, "java/com/isaakhanimann/journal/ui/tabs/settings/datapack/AnonymousOutboxEntry.kt").exists()
        )
        assertFalse(
            "已清理的 AnonymousOutboxViewModel.kt 不应残留",
            File(mainDir, "java/com/isaakhanimann/journal/ui/tabs/settings/datapack/AnonymousOutboxViewModel.kt").exists()
        )
    }
}
