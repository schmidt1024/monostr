package com.monostr.app.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.monostr.app.MainActivity
import com.monostr.app.R
import com.monostr.app.data.MentionNotifyMode
import com.monostr.app.data.MentionSettingsStore
import com.monostr.app.data.UiSettingsStore
import com.monostr.app.data.pk16
import com.monostr.app.session.NostrSession
import com.monostr.app.session.Ready
import com.monostr.app.session.SessionState
import com.monostr.app.ui.common.MentionNames
import com.monostr.app.ui.common.resolve
import com.monostr.app.ui.notifications.NotificationExcerpt
import com.monostr.nostr.PerfTrace
import com.monostr.nostr.model.NoteMedia
import com.monostr.nostr.repo.FollowRepository
import com.monostr.nostr.repo.MuteRepository
import com.monostr.nostr.repo.NotificationItem
import com.monostr.nostr.repo.NotificationKind
import com.monostr.nostr.repo.NotificationsRepository
import com.monostr.nostr.repo.ProfileRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Local notifications for replies, mentions and quotes (backlog 138), tagged per account ([AccountNotifications.mentionTag]). */
class MentionNotifier(private val context: Context) {
    /** Whether a notification can be shown at all: the permission (Android 13 and later) and the app's notifications switched on. */
    fun canPost(): Boolean =
        !(Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun show(account: String, n: MentionNotification) {
        // the same checks as [canPost], written out here: lint sees the permission check only in this form
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val compat = NotificationManagerCompat.from(context)
        if (!compat.areNotificationsEnabled()) return
        ensureChannel()
        val intent = Intent(context, MainActivity::class.java)
        if (n.noteId != null) intent.putExtra(MainActivity.EXTRA_OPEN_NOTE, n.noteId) else intent.putExtra(MainActivity.EXTRA_OPEN_NOTIFICATIONS, true)
        // only our own notifications may open a note: another app could start the exported activity with any id
        intent.putExtra(MainActivity.EXTRA_OPEN_TOKEN, OpenToken.get(context))
        // a tap while another account is active switches to this one first
        intent.putExtra(MainActivity.EXTRA_ACCOUNT, account)
        // one PendingIntent per note and account: the data keeps them apart
        val target = n.noteId ?: "more"
        intent.data = ("monostr-mention:" + pk16(account) + "/" + target).toUri()
        val open = PendingIntent.getActivity(context, AccountNotifications.requestCode(account, "note:$target"), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(n.title.resolve(context))
            .setContentText(n.text.resolve(context))
            .setContentIntent(open)
            .setGroup(GROUP)
            // the summary is posted again with a new count; only its first post alerts
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        compat.notify(AccountNotifications.mentionTag(account), n.id, notification)
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Idempotent; re-creating updates the channel name to the current app language.
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.notif_mention_channel), NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val CHANNEL = "mentions"
        private const val GROUP = "mentions"
    }
}

/** What the mention part needs beyond the session; a Hilt entry point instead of hilt-work. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface MentionCheckDeps {
    fun mentionSettings(): MentionSettingsStore
    fun uiSettings(): UiSettingsStore
}

/** One mention run: [ok] false asks for a retry; [selected] and [posted] are for the trace. */
internal data class MentionCheckRun(val ok: Boolean, val selected: Int = 0, val posted: Int = 0)

/**
 * The reply and mention part of [BackgroundCheckWorker] (backlog 138). [refreshed]: the tip part fetched the notifications from the
 * relays this run, so this part asks them for nothing. Gathers the session's collaborators for [runMentionCheck]. False: try again later.
 */
internal suspend fun checkMentions(
    context: Context,
    session: NostrSession,
    ready: Ready,
    settings: MentionSettingsStore,
    readAt: suspend () -> Long,
    powBits: suspend () -> Int,
    refreshed: Boolean,
    canPost: () -> Boolean = MentionNotifier(context)::canPost,
    post: (String, MentionNotification) -> Unit = MentionNotifier(context)::show,
): Boolean {
    val start = android.os.SystemClock.elapsedRealtime()
    var run: MentionCheckRun? = null
    try {
        run = runMentionCheck(
            me = ready.pubkey,
            notifications = ready.notifications,
            mute = ready.mute,
            follows = ready.follows,
            profiles = ready.profiles,
            settings = settings,
            readAt = readAt,
            powBits = powBits,
            refreshed = refreshed,
            // logged out or switched while this ran: nothing of that account may be posted or stored any more
            gone = { (session.state.value as? SessionState.Active)?.ready !== ready },
            noteLabel = context.getString(R.string.note_ref_label),
            canPost = canPost,
            post = { post(ready.pubkey, it) },
        )
        return run.ok
    } finally {
        PerfTrace.mark("worker mentions: ${android.os.SystemClock.elapsedRealtime() - start} ms, selected ${run?.selected ?: 0}, posted ${run?.posted ?: 0}")
    }
}

/** Longest preview line in a notification. */
private const val PREVIEW_MAX = 140

/**
 * The steps of [checkMentions] with plain collaborators. Nothing is posted and nothing is stored while the follow list or the mute list
 * is not known for sure ([MentionCheckPlan.Outcome.NotReady]) or once [gone] says the session is no longer the one this run started with.
 * Asks the relays only for the notifications (when [refreshed] is false) and, with «Show sender» on, for the senders' profiles, but
 * not for those when [canPost] says no notification can be shown (the selected ids still count as notified). [parse] is the preview step.
 */
internal suspend fun runMentionCheck(
    me: String,
    notifications: NotificationsRepository,
    mute: MuteRepository,
    follows: FollowRepository,
    profiles: ProfileRepository,
    settings: MentionSettingsStore,
    readAt: suspend () -> Long,
    powBits: suspend () -> Int,
    refreshed: Boolean,
    gone: () -> Boolean,
    noteLabel: String,
    now: () -> Long = { System.currentTimeMillis() / 1000 },
    canPost: () -> Boolean = { true },
    parse: (NotificationItem) -> String = ::previewSource,
    post: (MentionNotification) -> Unit,
): MentionCheckRun {
    val at = now()
    // step times for the perf build only: which step a slow run waited in
    var lapAt = System.nanoTime()
    val laps = StringBuilder()
    fun lap(name: String) {
        if (!PerfTrace.enabled) return
        val t = System.nanoTime()
        laps.append(' ').append(name).append(' ').append((t - lapAt) / 1_000_000)
        lapAt = t
    }
    val mode = settings.mode.first()
    // 1. off: no database read, the floor moves so that turning it on later does not notify the past
    if (mode == MentionNotifyMode.OFF) {
        if (gone()) return MentionCheckRun(ok = true)
        return MentionCheckRun(ok = stored { settings.setFloor(at) })
    }
    val floor = settings.floor()
    // 2. the tip part fetched the notifications already, or this is the first run (nothing to notify yet)
    if (!refreshed && floor != 0L) {
        try {
            notifications.refresh(since = maxOf(floor, at - MentionCheckPlan.MAX_AGE_S) - 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return MentionCheckRun(ok = false)
        }
    }
    lap("refresh")
    // 3. the silent load: right after a restore the mute list is empty; a load that failed or reached no relay leaves it unloaded
    val muteLoaded = try {
        mute.ensureLoaded(interactive = false)
        mute.state.value.loaded
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }
    lap("mute")
    // 4. the database only
    val followed = follows.followedStored()
    lap("follows")
    // only what the selection can take: nothing before the floor, the read mark or a day ago (the selection drops what lies exactly on them), and no parent of a note
    // that is the user's own or was notified already (Pixel 2026-12-08: the unbounded reads cost 300 to 560 ms per run)
    val read = readAt()
    val notified = settings.notifiedIds()
    val items = notifications.noteItems(since = maxOf(floor, read, at - MentionCheckPlan.MAX_AGE_S))
    lap("items")
    val told = notified.toHashSet()
    val about = notifications.localNotes(items.filter { it.from != me && it.id !in told }.mapNotNull { it.aboutId }.toSet())
    lap("about")
    val known = MentionCheckPlan.Known(followed, muteLoaded, mute.muted.value, mute.mutedThreads.value, mute.mutedWords.value, powBits())
    // 5. not known for sure: nothing posted, nothing stored, the next run decides
    val outcome = MentionCheckPlan.select(mode, items, about, known, me, floor, read, notified, at)
    lap("select")
    if (PerfTrace.enabled) PerfTrace.mark("worker mentions steps (ms):$laps, items ${items.size}, refreshed $refreshed")
    if (outcome !is MentionCheckPlan.Outcome.Selected) return MentionCheckRun(ok = true)
    // one write for both marks, none when nothing changed (a steady run)
    suspend fun remember() = (outcome.floor == floor && outcome.notified == notified) || stored { settings.setMarks(outcome.floor, outcome.notified) }
    // 6.
    if (gone()) return MentionCheckRun(ok = true)
    // notifications cannot be posted (no permission, switched off): no name asked, no preview built; the ids still count as notified
    if (!canPost()) return MentionCheckRun(remember(), outcome.fresh.size)
    // 7. names only with «Show sender» (the one relay request beside the refresh), texts only with «Show text»
    val shown = outcome.fresh.take(MentionNotificationPlanner.MAX_SINGLE)
    val showSender = settings.showSender.first()
    val showText = settings.showText.first()
    val names = if (showSender) senderNames(shown, profiles) else emptyMap()
    val previews = if (showText) mentionPreviews(shown.filter { !it.sensitive }, profiles, noteLabel, parse) else emptyMap()
    // 8.
    val plan = MentionNotificationPlanner.plan(outcome.fresh, names, previews, showSender, showText)
    if (gone()) return MentionCheckRun(ok = true, selected = outcome.fresh.size)
    plan.forEach(post)
    if (gone()) return MentionCheckRun(ok = true, selected = outcome.fresh.size, posted = plan.size)
    return MentionCheckRun(remember(), outcome.fresh.size, plan.size)
}

private suspend fun stored(write: suspend () -> Unit): Boolean = try {
    write()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    false
}

/** A sender whose profile cannot be fetched gets no entry: the planner shows the short key. */
private suspend fun senderNames(items: List<NotificationItem>, profiles: ProfileRepository): Map<String, String> =
    items.mapNotNull { it.from }.distinct().mapNotNull { from ->
        try {
            from to profiles.fetched(from).shownName
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }.toMap()

/**
 * One line per note as the bell row writes it: `nostr:` profile codes become «@name» where the profile is in the database (never a relay)
 * and the short key otherwise, note codes [noteLabel]; at most [PREVIEW_MAX] characters. A preview blank after that is left out.
 */
internal suspend fun mentionPreviews(
    items: List<NotificationItem>, profiles: ProfileRepository, noteLabel: String, parse: (NotificationItem) -> String = ::previewSource,
): Map<String, String> {
    // relay-supplied text: a note that breaks a parser gets no preview («Tap to open»), the run and the other notes go on
    val texts = items.mapNotNull { item ->
        val noteId = item.noteId ?: return@mapNotNull null
        orNull { parse(item) }?.let { noteId to it }
    }
    val mentioned = texts.flatMap { (_, text) -> orNull { MentionNames.collectTexts(listOf(text)) } ?: emptySet() }.toSet()
    val names = if (mentioned.isEmpty()) emptyMap() else try {
        profiles.local(mentioned).mapNotNull { p -> MentionNames.named(p)?.let { p.pubkey to it } }.toMap()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyMap()
    }
    return texts.mapNotNull { (noteId, text) ->
        orNull { previewLine(MentionNames.plain(text, names, noteLabel)) }?.takeIf { it.isNotEmpty() }?.let { noteId to it }
    }.toMap()
}

private inline fun <T> orNull(block: () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/** The note's text as the bell row shows it, before names are filled in: a quote without its quoted card, media links taken out. */
internal fun previewSource(item: NotificationItem): String =
    (if (item.kind == NotificationKind.QUOTE) NotificationExcerpt.quote(item.text) else NoteMedia.parse(item.text, emptyList(), withQuote = false)).displayContent

/** Trimmed, line breaks as spaces, cut to [PREVIEW_MAX] without splitting a surrogate pair. */
internal fun previewLine(text: String): String {
    val line = NotificationExcerpt.oneLine(text)
    if (line.length <= PREVIEW_MAX) return line
    val end = if (Character.isHighSurrogate(line[PREVIEW_MAX - 1])) PREVIEW_MAX - 1 else PREVIEW_MAX
    return line.substring(0, end).trimEnd()
}
