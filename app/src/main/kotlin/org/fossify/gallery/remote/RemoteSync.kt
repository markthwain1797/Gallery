package org.fossify.gallery.remote

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Entry point the UI calls to refresh remote albums. Throttled and single-flight, so calling it from
 * onResume() is cheap. Replace with WorkManager (Wi-Fi + charging constraints) once background sync is wanted.
 */
object RemoteSync {
    private const val MIN_INTERVAL_MS = 5 * 60 * 1000L
    private val running = AtomicBoolean(false)
    private var lastRun = 0L

    /** @param onChanged invoked on the worker thread when album contents changed (post to the UI yourself) */
    fun syncAllAsync(context: Context, force: Boolean = false, onChanged: () -> Unit = {}) {
        val app = context.applicationContext
        if (!force && System.currentTimeMillis() - lastRun < MIN_INTERVAL_MS) return
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                var changed = false
                for (account in RemoteAccountStore(app).all()) {
                    val client = RemoteClients.forAccount(app, account.id) ?: continue
                    val indexer = RemoteIndexer(app, account, client)
                    runCatching { if (indexer.sync().isNotEmpty()) changed = true }
                    // first sync is fast (listing only); dates/GPS follow in small batches
                    runCatching { while (indexer.enrichExif() > 0) changed = true }
                }
                lastRun = System.currentTimeMillis()
                if (changed) onChanged()
            } finally {
                running.set(false)
            }
        }, "remote-sync").start()
    }
}
