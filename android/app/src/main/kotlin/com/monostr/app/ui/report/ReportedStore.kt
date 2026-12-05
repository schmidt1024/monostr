package com.monostr.app.ui.report

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.monostr.app.data.ownedBy
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.security.MessageDigest

/** The targets one account of the user reported already ([com.monostr.nostr.model.Report.key]); at most [MAX], the oldest dropped. */
interface ReportedStore {
    /** Whether [key] was reported from this account. */
    suspend fun contains(key: String): Boolean
    /** Remembers [key] as the newest entry; the oldest goes beyond [MAX]. */
    suspend fun add(key: String)

    companion object {
        const val MAX = 500
    }
}

/**
 * [ReportedStore] in [account]'s own settings file ([ownedBy]), under a key naming the account. Read only when asked: nothing
 * here runs at app start. Each entry is a short digest of the target, not the target: the settings file is read whole at every
 * start, and 500 full keys would add some 65 KB to it; 16 hex characters keep it near 8 KB, and a collision among 500 is negligible.
 */
class PrefsReportedStore(private val store: DataStore<Preferences>, private val account: String) : ReportedStore {
    private val pref = stringPreferencesKey("$PREFIX$account")

    override suspend fun contains(key: String): Boolean {
        val prefs = store.ownedBy(account)?.data?.catch { if (it is IOException) emit(emptyPreferences()) else throw it }?.first() ?: return false
        return digest(key) in decode(prefs[pref])
    }

    override suspend fun add(key: String) {
        val d = digest(key)
        // oldest first: a target added again moves to the end
        store.ownedBy(account)?.edit { p -> p[pref] = (decode(p[pref]).filter { it != d } + d).takeLast(ReportedStore.MAX).joinToString(SEP) }
    }

    private fun decode(raw: String?): List<String> = raw?.split(SEP)?.filter { it.isNotEmpty() } ?: emptyList()

    private fun digest(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(DIGEST_CHARS)

    private companion object {
        const val PREFIX = "report.reported."
        const val SEP = ","
        const val DIGEST_CHARS = 16
    }
}
