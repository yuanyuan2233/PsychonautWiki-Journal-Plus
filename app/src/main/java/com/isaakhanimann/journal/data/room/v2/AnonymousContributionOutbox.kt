package com.isaakhanimann.journal.data.room.v2

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

/**
 * 脱敏匿名上报草稿箱。
 * 隐私边界红线：零 profileId、零任何个人业务表外键、仅保留按天粗化的 createdAtEpochDay。
 */
@Entity(
    tableName = "AnonymousContributionOutbox",
    indices = [
        Index(value = ["clientDraftUuid"], unique = true),
        Index(value = ["status"])
    ]
)
data class AnonymousContributionOutbox(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val clientDraftUuid: String,
    val contributionType: String,
    val regionCode: String,
    val pharmacyId: String? = null,
    val conceptId: String? = null,
    val variantId: String? = null,
    val payloadJson: String,
    val status: String = "DRAFT",
    val createdAtEpochDay: Long,
    val updatedAt: Instant = Instant.now()
)
