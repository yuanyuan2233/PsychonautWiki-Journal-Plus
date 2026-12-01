package com.isaakhanimann.journal.ui.tabs.medicinebox.drugmap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicalInsuranceQueryIntentHelperTest {

    @Test
    fun buildCopyTextFormatsGenericNameAndApprovalNumber() {
        assertEquals(
            "马来酸咪达唑仑片 (国药准字H20041869)",
            MedicalInsuranceQueryIntentHelper.buildCopyText(
                genericNameZh = " 马来酸咪达唑仑片 ",
                approvalNumber = " 国药准字H20041869 "
            )
        )
        assertEquals(
            "马来酸咪达唑仑片",
            MedicalInsuranceQueryIntentHelper.buildCopyText(
                genericNameZh = "马来酸咪达唑仑片",
                approvalNumber = "   "
            )
        )
    }

    @Test
    fun buildSafeNhsaLookupUrlEncodesChineseQueryAndRejectsUntrustedSchemes() {
        val encodedUrl = MedicalInsuranceQueryIntentHelper.buildSafeNhsaLookupUrlString("马来酸咪达唑仑片")
        assertTrue(encodedUrl.startsWith(MedicalInsuranceQueryIntentHelper.NHSA_OFFICIAL_BASE_URL))
        assertTrue(encodedUrl.contains("drugName="))
        assertTrue(MedicalInsuranceQueryIntentHelper.isAllowedHttpsUrl(encodedUrl))

        assertEquals(
            MedicalInsuranceQueryIntentHelper.NHSA_FALLBACK_HOME_URL,
            MedicalInsuranceQueryIntentHelper.buildSafeNhsaLookupUrlString("   ")
        )
        assertFalse(MedicalInsuranceQueryIntentHelper.isAllowedHttpsUrl("javascript:alert(1)"))
        assertFalse(MedicalInsuranceQueryIntentHelper.isAllowedHttpsUrl("http://fuwu.nhsa.gov.cn/"))
        assertFalse(MedicalInsuranceQueryIntentHelper.isAllowedHttpsUrl("https://evil.example.com/phish"))
    }
}
