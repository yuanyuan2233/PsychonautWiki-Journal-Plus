package com.isaakhanimann.journal.data.room.v2

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 多成员家庭药箱档案表（迁移与建库双路径默认播种 id = "self"）。
 */
@Entity(tableName = "UserProfile")
data class UserProfile(
    @PrimaryKey
    val id: String,
    val displayName: String,
    val avatarColor: String? = null,
    @ColumnInfo(defaultValue = "0")
    val isDefault: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val isArchived: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val metaJson: String? = null
) {
    companion object {
        const val DEFAULT_ID = "self"
    }
}
