package com.isaakhanimann.journal.data.prescription

import com.isaakhanimann.journal.data.catalog.ReleaseMechanism
import com.isaakhanimann.journal.data.ocr.PrescriptionTimeSlotHint
import com.isaakhanimann.journal.data.room.v2.PolicyMetaCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PrescriptionSnapshotAndMetaTest {

    @Test
    fun policyMetaCodecMergesAndDecodesPrescribedDailyQtySafely() {
        val encoded = PolicyMetaCodec.mergePrescribedDailyQty(
            existingMetaJson = null,
            dailyQty = 2.0,
            unit = "片",
            sigText = "每日2次，每次1片",
            prescriptionUid = "rx-001"
        )
        assertNotNull(encoded)
        assertEquals(2.0, PolicyMetaCodec.decodePrescribedDailyQty(encoded)!!, 1e-6)

        val decoded = PolicyMetaCodec.decode(encoded)
        assertEquals("片", decoded?.prescribedDailyUnit)
        assertEquals("每日2次，每次1片", decoded?.prescribedSigText)
        assertEquals("rx-001", decoded?.sourcePrescriptionUid)

        assertNull(PolicyMetaCodec.decodePrescribedDailyQty("not-valid-json"))
        assertNull(PolicyMetaCodec.decodePrescribedDailyQty("""{"prescribedDailyQty": -1.0}"""))
    }

    @Test
    fun prescriptionSnapshotCodecRoundTripsItemsAndLists() {
        val items = listOf(
            SavedPrescriptionItemSnapshot(
                drugName = "盐酸哌甲酯缓释片",
                brandName = "专注达",
                groupKey = "moiety:methylphenidate",
                formulationId = "form_mph_er_18",
                releaseMechanism = ReleaseMechanism.ER,
                strengthPerUnit = 18.0,
                strengthUnit = "mg",
                totalQty = 30.0,
                qtyUnit = "片",
                packSizePerBox = 15.0,
                packCount = 2.0,
                sigText = "每日1次，每次1片",
                prescribedDailyQty = 1.0,
                suggestedTimeSlots = listOf(PrescriptionTimeSlotHint(8, 0))
            )
        )
        val encodedItems = PrescriptionSnapshotCodec.encodeItems(items)
        val decodedItems = PrescriptionSnapshotCodec.decodeItems(encodedItems)
        assertEquals(items, decodedItems)

        val uidsJson = PrescriptionSnapshotCodec.encodeStringList(listOf("b1", " b2 ", "b1", ""))
        assertEquals(listOf("b1", "b2"), PrescriptionSnapshotCodec.decodeStringList(uidsJson))
    }
}
