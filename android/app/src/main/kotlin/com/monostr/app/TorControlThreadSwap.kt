package com.monostr.app

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import android.util.Log
import net.freehaven.tor.control.TorControlConnection
import java.io.IOException
import java.lang.reflect.Field
import java.util.concurrent.CountDownLatch

private const val TAG = "TorControlSwap"
private const val RETRY_MS = 30L

/**
 * Backlog 126. TorService's own control thread connects to tor's control socket through a native function
 * (`prepareFileDescriptor`) whose error path prints a string it has already released. The path is taken when the thread
 * connects between tor's `bind()` and `listen()`; under memory tagging (GrapheneOS, Pixel 8 and later) that kills `:tor`.
 * Reported as guardianproject/tor-android#204; to be removed with the library version that fixes it.
 *
 * Until then the library's thread is swapped, before tor starts, for one that connects with a [LocalSocket] and retries,
 * so the native function is never called. It leaves TorService what its `onDestroy` needs to ask tor to shut down. The
 * app itself watches tor over its own control connection (`AndroidTorEngine`), so the library's status events are not kept.
 *
 * Private fields of the library, by name: a swap that cannot be made leaves the library's thread in place, and
 * `TorBootstrapTest.theLibrarysControlThreadNeverRuns` (device) fails then, as after an update that renames one. No JVM
 * test: the library's classes are compiled for a newer Java than the unit tests run on.
 */
internal object TorControlThreadSwap {
    class Fields(val controlThread: Field, val controlThreadStarted: Field, val torThread: Field, val control: Field, val destroyed: Field?)

    /** Null when [service] is not the TorService this was written for. */
    fun fieldsOf(service: Class<*>): Fields? = runCatching {
        fun field(name: String, type: Class<*>) =
            service.getDeclaredField(name).also { check(it.type == type) { name }; it.isAccessible = true }
        Fields(
            controlThread = field("controlPortThread", Thread::class.java),
            controlThreadStarted = field("controlPortThreadStarted", CountDownLatch::class.java),
            torThread = field("torThread", Thread::class.java),
            control = field("torControlConnection", TorControlConnection::class.java),
            // not in 0.4.9.14, on the library's master since
            destroyed = runCatching { field("destroyed", Boolean::class.javaPrimitiveType!!) }.getOrNull(),
        )
    }.getOrNull()

    /** Before `TorService.onCreate`, which starts tor. False: the library's thread stays. */
    fun install(service: TorProcessService, socketPath: String): Boolean {
        val fields = fieldsOf(service.javaClass.superclass ?: return false) ?: return false
        return runCatching { fields.controlThread.set(service, thread(service, fields, socketPath)) }.isSuccess
    }

    private fun thread(service: TorProcessService, fields: Fields, socketPath: String) = Thread({
        // tor's thread waits for this before it runs tor; the library's thread had to watch the folder first, this one need not
        (fields.controlThreadStarted.get(service) as CountDownLatch).countDown()
        val torThread = fields.torThread.get(service) as Thread
        while (torThread.isAlive) {
            val socket = LocalSocket()
            try {
                // refused until tor listens
                socket.connect(LocalSocketAddress(socketPath, LocalSocketAddress.Namespace.FILESYSTEM))
                val control = TorControlConnection(socket.inputStream, socket.outputStream)
                control.launchThread(true)
                control.authenticate(ByteArray(0))
                fields.control.set(service, control)
                // as the library where it has the field: onDestroy ran before there was a connection to ask tor through
                if (fields.destroyed?.getBoolean(service) == true) control.shutdownTor("SHUTDOWN")
                return@Thread
            } catch (e: IOException) {
                runCatching { socket.close() }
            } catch (e: RuntimeException) {
                Log.w(TAG, "control thread ended (${e.javaClass.simpleName})")
                runCatching { socket.close() }
                return@Thread
            }
            SystemClock.sleep(RETRY_MS)
        }
    }, "TorControlSwap").apply { isDaemon = true }
}
