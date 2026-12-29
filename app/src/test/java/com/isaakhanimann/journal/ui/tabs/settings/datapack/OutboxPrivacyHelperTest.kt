package com.isaakhanimann.journal.ui.tabs.settings.datapack

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxPrivacyHelperTest {

    @Test
    fun blocksJsonValuesContainingEmailPhoneOrChineseIdCard() {
        val emailAudit = OutboxPrivacyHelper.auditPayloadPrivacy(
            """{"note":"请联系 alice.test@example.com 核对药盒"}"""
        )
        assertFalse(emailAudit.isClean)
        assertTrue("value:email" in emailAudit.matchedSensitiveKeys)

        val phoneAudit = OutboxPrivacyHelper.auditPayloadPrivacy(
            """{"items":[{"comment":"手机号 13812345678"}]}"""
        )
        assertFalse(phoneAudit.isClean)
        assertTrue("value:phone" in phoneAudit.matchedSensitiveKeys)

        val idCardAudit = OutboxPrivacyHelper.auditPayloadPrivacy(
            """{"remark":"身份证 11010519900101123X"}"""
        )
        assertFalse(idCardAudit.isClean)
        assertTrue("value:id_card" in idCardAudit.matchedSensitiveKeys)

        // 非法 JSON 原始文本回退分支同样阻断 PII
        val brokenJsonAudit = OutboxPrivacyHelper.auditPayloadPrivacy(
            """{broken "contact": 13987654321"""
        )
        assertFalse(brokenJsonAudit.isClean)
        assertTrue("value:phone" in brokenJsonAudit.matchedSensitiveKeys)
    }

    @Test
    fun allowsCleanAnonymousContributionPayload() {
        val clean = OutboxPrivacyHelper.auditItemPrivacy(
            targetKey = "formulation:sertraline_50mg",
            payloadJson = """{"genericName":"盐酸舍曲林片","strengthMg":50,"packSize":14}"""
        )
        assertTrue(clean.isClean)
        assertTrue(clean.matchedSensitiveKeys.isEmpty())
    }
}
