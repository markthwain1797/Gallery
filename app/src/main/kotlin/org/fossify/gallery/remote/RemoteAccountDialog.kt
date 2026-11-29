package org.fossify.gallery.remote

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Minimal setup screen for one WebDAV account (add / edit / remove). Deliberately plain: programmatic views,
 * no layout resources, so it is easy to replace by a proper settings screen later.
 */
class RemoteAccountDialog(private val activity: Activity, private val onChanged: () -> Unit) {
    private val store = RemoteAccountStore(activity)

    fun show() {
        val existing = store.all().firstOrNull()
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        fun field(hint: String, value: String?, type: Int = InputType.TYPE_CLASS_TEXT): EditText =
            EditText(activity).also {
                it.hint = hint
                it.setText(value.orEmpty())
                it.inputType = type
                it.setSingleLine()
                layout.addView(it)
            }

        val id = field("Name (e.g. home)", existing?.id ?: "home")
        val url = field("WebDAV URL, e.g. https://host/dav/storage/share", existing?.baseUrl, InputType.TYPE_TEXT_VARIATION_URI)
        val user = field("Username", existing?.username)
        val pass = field("Password", existing?.password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val roots = field("Folders to show, comma separated (e.g. /Fotos)", existing?.roots?.joinToString(", ") ?: "/")

        val builder = AlertDialog.Builder(activity)
            .setTitle("Remote account (WebDAV)")
            .setView(layout)
            .setPositiveButton("Save & sync", null)
            .setNegativeButton(android.R.string.cancel, null)
        if (existing != null) builder.setNeutralButton("Remove") { _, _ -> remove(existing) }

        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val accountId = id.text.toString().trim()
                val base = url.text.toString().trim()
                val folders = roots.text.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                when {
                    accountId.isEmpty() || '/' in accountId -> toast("Name must not be empty or contain '/'")
                    !base.startsWith("http://") && !base.startsWith("https://") -> toast("URL must start with http(s)://")
                    folders.isEmpty() -> toast("Enter at least one folder")
                    else -> {
                        if (existing != null && existing.id != accountId) clear(existing)
                        store.save(RemoteAccount(accountId, base, user.text.toString().trim(), pass.text.toString(), folders))
                        RemoteClients.invalidate(accountId)
                        dialog.dismiss()
                        startSync()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun startSync() {
        toast("Syncing...")
        RemoteSync.syncAllAsync(
            activity, force = true,
            onError = { msg -> activity.runOnUiThread { Toast.makeText(activity, "Sync failed: $msg", Toast.LENGTH_LONG).show() } },
            onChanged = { activity.runOnUiThread(onChanged) },
        )
    }

    private fun remove(account: RemoteAccount) {
        clear(account)
        onChanged()
    }

    /** Removes the account and everything indexed for it. */
    private fun clear(account: RemoteAccount) {
        store.remove(account.id)
        RemoteClients.invalidate(account.id)
        Thread { RemoteIndexer.purge(activity, account.id) }.start()
    }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
}
