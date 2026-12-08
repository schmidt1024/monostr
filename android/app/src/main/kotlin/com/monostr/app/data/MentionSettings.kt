package com.monostr.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/** Whose replies, mentions and quotes the background check turns into a system notification. */
enum class MentionNotifyMode { OFF, FOLLOWS, EVERYONE }

/** Backlog 138: the account's choices for reply, mention and quote notifications, and what the check remembers between runs. */
interface MentionSettingsStore {
    /** Default [MentionNotifyMode.FOLLOWS]; an unknown stored value reads as FOLLOWS. */
    val mode: Flow<MentionNotifyMode>
    val showSender: Flow<Boolean>
    val showText: Flow<Boolean>
    suspend fun setMode(mode: MentionNotifyMode)
    suspend fun setShowSender(on: Boolean)
    suspend fun setShowText(on: Boolean)
    /** 0: no floor yet on this device. */
    suspend fun floor(): Long
    suspend fun setFloor(at: Long)
    /** Oldest first. */
    suspend fun notifiedIds(): List<String>
    /** What a run remembers, in one write: the floor and the notified ids (oldest first). */
    suspend fun setMarks(floor: Long, notifiedIds: List<String>)
}

/**
 * The mode setting of the Settings page. Widening to [MentionNotifyMode.EVERYONE] starts fresh: the floor moves to [now] first, so the
 * strangers' replies of the last day, filtered until now and so never marked, are not notified at the next run.
 */
suspend fun MentionSettingsStore.changeMode(mode: MentionNotifyMode, now: Long) {
    // the floor before the mode: a run between the two writes must not see «Everyone» with the old floor
    if (mode == MentionNotifyMode.EVERYONE && this.mode.first() != MentionNotifyMode.EVERYONE) setFloor(now)
    setMode(mode)
}

class PrefsMentionSettingsStore(private val store: DataStore<Preferences>) : MentionSettingsStore {
    /** A failed read yields the defaults instead of crashing the collectors (as [PrefsTipSettingsStore]). */
    private val data: Flow<Preferences> = store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    override val mode: Flow<MentionNotifyMode> = data.map { p -> MentionNotifyMode.entries.firstOrNull { it.name == p[MODE] } ?: MentionNotifyMode.FOLLOWS }
    override val showSender: Flow<Boolean> = data.map { it[SHOW_SENDER] ?: false }
    override val showText: Flow<Boolean> = data.map { it[SHOW_TEXT] ?: false }

    override suspend fun setMode(mode: MentionNotifyMode) { store.edit { it[MODE] = mode.name } }
    override suspend fun setShowSender(on: Boolean) { store.edit { it[SHOW_SENDER] = on } }
    override suspend fun setShowText(on: Boolean) { store.edit { it[SHOW_TEXT] = on } }
    override suspend fun floor(): Long = data.first()[FLOOR] ?: 0L
    override suspend fun setFloor(at: Long) { store.edit { it[FLOOR] = at } }
    override suspend fun notifiedIds(): List<String> = data.first()[NOTIFIED]?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()
    // one edit: a switch of the account between two writes cannot split them across two files. The floor never moves back: a run
    // that read it before the user widened the mode to «Everyone» must not undo that fresh start with its older value.
    override suspend fun setMarks(floor: Long, notifiedIds: List<String>) {
        store.edit {
            it[FLOOR] = maxOf(it[FLOOR] ?: 0L, floor)
            it[NOTIFIED] = notifiedIds.joinToString(",")
        }
    }

    private companion object {
        val MODE = stringPreferencesKey("mentions.mode")
        val SHOW_SENDER = booleanPreferencesKey("mentions.show_sender")
        val SHOW_TEXT = booleanPreferencesKey("mentions.show_text")
        val FLOOR = longPreferencesKey("mentions.floor")
        // a string, not a set: the order (oldest first) has to survive
        val NOTIFIED = stringPreferencesKey("mentions.notified")
    }
}
