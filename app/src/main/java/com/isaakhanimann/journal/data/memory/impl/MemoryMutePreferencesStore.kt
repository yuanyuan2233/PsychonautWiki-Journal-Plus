package com.isaakhanimann.journal.data.memory.impl

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 计划级限时静音与成员全局限时静音的持久化存储。
 *
 * Room 12.json 架构已冻结且不包含限时静音列，故该存储复用应用既有
 * [DataStore]<[Preferences]> 持久化键值（键前缀严格隔离，不改动 UserPreferences.kt）；
 * 同时提供 [inMemory] 工厂方法供纯 JVM 单元测试零 Android 依赖执行。
 */
@Singleton
class MemoryMutePreferencesStore private constructor(
    private val backend: MuteStoreBackend
) {

    @Inject
    constructor(dataStore: DataStore<Preferences>) : this(DataStoreMuteBackend(dataStore))

    suspend fun setScheduleMutedUntil(scheduleId: Int, mutedUntilEpochMillis: Long?) {
        backend.set(scheduleKeyName(scheduleId), mutedUntilEpochMillis)
    }

    suspend fun setProfileMutedUntil(profileId: String, mutedUntilEpochMillis: Long?) {
        backend.set(profileKeyName(profileId), mutedUntilEpochMillis)
    }

    suspend fun getScheduleMutedUntil(scheduleId: Int): Long? {
        return backend.get(scheduleKeyName(scheduleId))
    }

    suspend fun getProfileMutedUntil(profileId: String): Long? {
        return backend.get(profileKeyName(profileId))
    }

    fun observeScheduleMutedUntil(scheduleId: Int): Flow<Long?> {
        val keyName = scheduleKeyName(scheduleId)
        return backend.observeAll().map { entries -> entries[keyName] }
    }

    fun observeProfileMutedUntil(profileId: String): Flow<Long?> {
        val keyName = profileKeyName(profileId)
        return backend.observeAll().map { entries -> entries[keyName] }
    }

    fun observeAllMutedSchedules(): Flow<Map<Int, Long>> {
        return backend.observeAll().map { entries ->
            buildMap {
                for ((name, value) in entries) {
                    if (name.startsWith(SCHEDULE_MUTE_PREFIX)) {
                        val id = name.removePrefix(SCHEDULE_MUTE_PREFIX).toIntOrNull()
                        if (id != null && value > 0L) {
                            put(id, value)
                        }
                    }
                }
            }
        }
    }

    fun observeAllMutedProfiles(): Flow<Map<String, Long>> {
        return backend.observeAll().map { entries ->
            buildMap {
                for ((name, value) in entries) {
                    if (name.startsWith(PROFILE_MUTE_PREFIX)) {
                        val profileId = name.removePrefix(PROFILE_MUTE_PREFIX)
                        if (profileId.isNotEmpty() && value > 0L) {
                            put(profileId, value)
                        }
                    }
                }
            }
        }
    }

    private interface MuteStoreBackend {
        suspend fun set(keyName: String, value: Long?)
        suspend fun get(keyName: String): Long?
        fun observeAll(): Flow<Map<String, Long>>
    }

    private class DataStoreMuteBackend(
        private val dataStore: DataStore<Preferences>
    ) : MuteStoreBackend {

        override suspend fun set(keyName: String, value: Long?) {
            val prefKey = longPreferencesKey(keyName)
            dataStore.edit { prefs ->
                if (value == null || value <= 0L) {
                    prefs.remove(prefKey)
                } else {
                    prefs[prefKey] = value
                }
            }
        }

        override suspend fun get(keyName: String): Long? {
            val prefKey = longPreferencesKey(keyName)
            return dataStore.data.first()[prefKey]?.takeIf { it > 0L }
        }

        override fun observeAll(): Flow<Map<String, Long>> {
            return dataStore.data.map { prefs ->
                buildMap {
                    for ((key, rawValue) in prefs.asMap()) {
                        val name = key.name
                        if (
                            (name.startsWith(SCHEDULE_MUTE_PREFIX) || name.startsWith(PROFILE_MUTE_PREFIX)) &&
                            rawValue is Long &&
                            rawValue > 0L
                        ) {
                            put(name, rawValue)
                        }
                    }
                }
            }
        }
    }

    private class InMemoryMuteBackend : MuteStoreBackend {
        private val state = MutableStateFlow<Map<String, Long>>(emptyMap())

        override suspend fun set(keyName: String, value: Long?) {
            state.update { current ->
                if (value == null || value <= 0L) {
                    current - keyName
                } else {
                    current + (keyName to value)
                }
            }
        }

        override suspend fun get(keyName: String): Long? {
            return state.value[keyName]?.takeIf { it > 0L }
        }

        override fun observeAll(): Flow<Map<String, Long>> = state
    }

    companion object {
        private const val SCHEDULE_MUTE_PREFIX = "memory_schedule_muted_until_"
        private const val PROFILE_MUTE_PREFIX = "memory_profile_muted_until_"

        private fun scheduleKeyName(scheduleId: Int): String = "$SCHEDULE_MUTE_PREFIX$scheduleId"

        private fun profileKeyName(profileId: String): String = "$PROFILE_MUTE_PREFIX$profileId"

        fun inMemory(): MemoryMutePreferencesStore = MemoryMutePreferencesStore(InMemoryMuteBackend())
    }
}
