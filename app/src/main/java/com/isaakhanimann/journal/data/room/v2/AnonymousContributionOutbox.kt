package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * 隐私物理隔离的匿名上报草稿/待传队列表。
 * 红线：严禁包含 profileId 或任何个人用药外键，默认排除出个人备份 JournalExport。
 */
@Entity(
    tableName = "AnonymousContributionOutbox",
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["status", "updatedAt"])
    ]
)
data class AnonymousContributionOutbox(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String = UUID.randomUUID().toString(),
    val reportType: OutboxReportType,
    val targetKey: String? = null,
    val payloadJson: String,
    @ColumnInfo(defaultValue = "'DRAFT'")
    val status: OutboxStatus = OutboxStatus.DRAFT,
    @ColumnInfo(defaultValue = "0")
    val retryCount: Int = 0,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
