package com.isaakhanimann.journal.data.room.v2

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.Instant

@Entity(tableName = "UserProfile")
data class UserProfile(
    @PrimaryKey
    val profileId: String,
    val displayName: String,
    val isDefault: Boolean = false,
    val globalReminderMutedUntilEpochMillis: Long? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now()
) {
    companion object {
        const val DEFAULT_PROFILE_ID: String = "self"
    }
}
