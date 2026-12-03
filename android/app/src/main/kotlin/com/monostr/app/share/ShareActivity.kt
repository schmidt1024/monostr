package com.monostr.app.share

import android.app.ActivityManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.monostr.app.MainActivity
import com.monostr.app.ui.compose.ReceivedImages
import com.monostr.nostr.model.NoteMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The target of another app's share (spec 2026-12-03 «Receiving»): no UI of its own, only Monostr's start colour. It reads the
 * share off the main thread while its read grant lasts (at most [ShareReader.limitMs]), hands it to [SharedIntake] and brings
 * Monostr forward, whose nav host opens the composer. The intent comes from any app: whatever is wrong with it, Monostr still
 * opens, with what passed the checks.
 */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dir = ReceivedImages.dir(this)
        lifecycleScope.launch {
            val share = try {
                // unparcelling the extras is work on the untrusted intent: off the main thread, inside the catch
                val raw = withContext(Dispatchers.IO) { raw() }
                ShareReader.readWithin(raw, contentResolver, packageName, dir)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // a hostile intent or provider: Monostr opens all the same, the share is lost
                Log.w(TAG, "share not read (${e.javaClass.simpleName})")
                null
            }
            if (share != null) SharedIntake.offer(share) { ReceivedImages.release(it, dir) }
            openMonostr(share, dir)
            finish()
            if (Build.VERSION.SDK_INT >= 34) {
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
    }

    /** The extras as plain values, checked by [ShareReader.raw]; a value of another class gives nothing there. */
    private fun raw(): RawShare {
        val intent = intent ?: return RawShare(null, emptyList())
        val extras = intent.extras ?: return RawShare(null, emptyList())
        @Suppress("DEPRECATION")
        val stream = extras.get(Intent.EXTRA_STREAM)
        // text: EXTRA_TEXT as plain text only (a CharSequence's styling is dropped by SharedIntake.text), no subject, no HTML
        @Suppress("DEPRECATION")
        val text = extras.get(Intent.EXTRA_TEXT) as? CharSequence
        return ShareReader.raw(intent.action, text, stream, stream as? List<*>, NoteMedia.MAX_ATTACH)
    }

    /**
     * Monostr's task to the front, the share already pending. The intent is the launcher's: with [Intent.FLAG_ACTIVITY_NEW_TASK]
     * and a single-top MainActivity any other intent starts a second MainActivity when another activity is on top of the task
     * (photo picker, signer), and replaces the task's root intent otherwise. A shared video is read from its source at «Upload»,
     * so this intent hands its read grant on to MainActivity: the grant of this activity ends with it. When Monostr cannot be
     * opened at all, the share is not left pending for a later start.
     */
    private fun openMonostr(share: PendingShare?, dir: File) {
        // a picker or signer on top of MainActivity: the task only comes forward, so no intent can start a second MainActivity,
        // whatever the task's root intent (an account switch or a notification roots it with another one). The share waits
        // pending until the cover is gone and the composer shows
        coveredTask()?.let { task ->
            try {
                task.moveToFront()
                return
            } catch (e: Exception) {
                Log.w(TAG, "Monostr not brought forward (${e.javaClass.simpleName})")
            }
        }
        val plain = Intent.makeMainActivity(ComponentName(this, MainActivity::class.java))
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val next = Intent(plain)
        val videos = share?.items.orEmpty().filter { it.video }.map { it.source.toUri() }
        if (videos.isNotEmpty()) {
            val clip = ClipData.newRawUri(null, videos.first())
            videos.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            next.clipData = clip
            next.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        for (intent in listOf(next, plain)) { // once more without the clip and its grant
            try {
                startActivity(intent)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Monostr not opened (${e.javaClass.simpleName})")
            }
        }
        SharedIntake.take()?.let { taken -> SharedIntake.releaseAll(taken) { ReceivedImages.release(it, dir) } }
    }

    /** Monostr's task with another activity on top of its MainActivity; ShareActivity's own task is not one. */
    private fun coveredTask(): ActivityManager.AppTask? {
        val tasks = try {
            getSystemService(ActivityManager::class.java)?.appTasks.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val main = MainActivity::class.java.name
        return tasks.firstOrNull { task ->
            val info = try {
                task.taskInfo
            } catch (e: Exception) { // the task went away meanwhile
                null
            } ?: return@firstOrNull false
            @Suppress("DEPRECATION")
            val id = if (Build.VERSION.SDK_INT >= 29) info.taskId else info.persistentId
            val top = info.topActivity
            id != taskId && info.baseActivity?.className == main && top != null && top.className != main
        }
    }

    private companion object {
        const val TAG = "ShareActivity"
    }
}
