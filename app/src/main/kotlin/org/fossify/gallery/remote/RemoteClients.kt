package org.fossify.gallery.remote

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

object RemoteClients {
    private val clients = ConcurrentHashMap<String, WebDavClient>()

    fun forPath(context: Context, path: String): WebDavClient? = forAccount(context, RemotePath.accountId(path))

    fun forAccount(context: Context, accountId: String): WebDavClient? {
        clients[accountId]?.let { return it }
        val account = RemoteAccountStore(context).get(accountId) ?: return null
        return clients.getOrPut(accountId) { WebDavClient(account) }
    }

    /** Call after an account was edited or removed. */
    fun invalidate(accountId: String) {
        clients.remove(accountId)
    }
}
