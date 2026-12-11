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

    fun isRunning() = running.get()
    private var lastRun = 0L

    /** Callbacks run on the worker thread (post to the UI yourself). [onError] gets one line per failed account. */
    fun syncAllAsync(
        context: Context,
        force: Boolean = false,
        onError: (String) -> Unit = {},
        onChanged: () -> Unit = {},
        onFinished: () -> Unit = {},
    ) {
        val app = context.applicationContext
        if (!RemoteAccountStore(app).hasAny()) {
            onFinished()
            return // no remote account: do nothing at all (no threads, no database access)
        }
        // cheap, unthrottled: re-applies folder naming if the "group direct subfolders" setting changed
        Thread({ if (RemoteIndexer.renameAll(app) > 0) onChanged() }, "remote-rename").start()
        if (!force && System.currentTimeMillis() - lastRun < MIN_INTERVAL_MS) {
            onFinished()
            return
        }
        if (!running.compareAndSet(false, true)) {
            onFinished()
            return
        }
        val accounts = RemoteAccountStore(app).all().filter { it.password.isNotEmpty() }
        if (accounts.isEmpty()) {
            running.set(false)
            onFinished()
            return
        }
        RemoteSyncService.start(app)
        Thread({
            try {
                var changed = false
                for (account in accounts) {
                    val client = RemoteClients.forAccount(app, account.id) ?: continue
                    val indexer = RemoteIndexer(app, account, client)
                    runCatching { if (indexer.sync().isNotEmpty()) changed = true }
                        .onFailure { onError("${account.id}: ${it.javaClass.simpleName}: ${it.message}") }
                    // first sync is fast (listing only); dates/GPS follow in small batches
                    var batches = 0
                    runCatching {
                        while (indexer.enrichExif() > 0) {
                            changed = true
                            if (++batches % 10 == 0) onChanged() // let dates show up while a big library is still being read
                        }
                    }.onFailure { RemoteLog.e("enrich", it) }
                }
                // upload new local photos; the first account is the upload target
                accounts.firstOrNull()?.let { account ->
                    val client = RemoteClients.forAccount(app, account.id)
                    if (client != null) {
                        runCatching {
                            val uploader = RemoteUploader(app, account, client)
                            val n = uploader.run { RemoteSyncService.progress(app, it) }
                            if (n > 0) {
                                RemoteIndexer(app, account, client).syncSingle(uploader.targetFolder())
                                changed = true
                            }
                        }.onFailure { RemoteLog.e("upload", it); onError("upload: ${it.message}") }
                    }
                }
                lastRun = System.currentTimeMillis()
                if (changed) onChanged()
            } finally {
                running.set(false)
                RemoteSyncService.stop(app)
                onFinished()
            }
        }, "remote-sync").start()
    }
}
