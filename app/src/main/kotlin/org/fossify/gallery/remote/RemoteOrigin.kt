package org.fossify.gallery.remote

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RelativeLayout
import org.fossify.gallery.R
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.REMOTE_DEDUP_NAME
import org.fossify.gallery.models.Medium

/** Small corner badge on thumbnails: only on this device, only on the server, or both. */
object RemoteOrigin {
    private class Index(val local: Map<String, Set<Long>>, val remote: Map<String, Set<Long>>, val nameOnly: Boolean, val loadedAt: Long)

    private const val TTL_MS = 30_000L
    private const val ENABLED_TTL_MS = 5_000L

    @Volatile private var index: Index? = null
    @Volatile private var loading = false
    @Volatile private var enabledAt = -ENABLED_TTL_MS - 1
    @Volatile private var enabledValue = false

    /** Forget cached state, for example after the setting was changed. */
    fun invalidate() {
        index = null
        enabledAt = -ENABLED_TTL_MS - 1
    }

    private fun enabled(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - enabledAt > ENABLED_TTL_MS) {
            enabledValue = context.config.remoteShowOrigin && RemoteAccountStore(context).hasAny()
            enabledAt = now
        }
        return enabledValue
    }

    fun bind(activity: Activity, holder: ViewGroup, medium: Medium, hidden: Boolean, onIndexReady: () -> Unit) {
        val badge = badgeOf(holder) ?: return
        if (hidden || !enabled(activity)) {
            badge.visibility = View.GONE
            return
        }
        val idx = currentIndex(activity, onIndexReady)
        if (idx == null) {
            badge.visibility = View.GONE
            return
        }
        val kind = OriginRules.kindOf(RemotePath.isRemote(medium.path), medium.name, medium.size, idx.local, idx.remote, idx.nameOnly)
        val (icon, label) = when (kind) {
            OriginKind.LOCAL -> R.drawable.ic_origin_local to R.string.remote_origin_local
            OriginKind.REMOTE -> R.drawable.ic_origin_remote to R.string.remote_origin_remote
            OriginKind.BOTH -> R.drawable.ic_origin_both to R.string.remote_origin_both
        }
        badge.setImageResource(icon)
        badge.contentDescription = activity.getString(label)
        badge.visibility = View.VISIBLE
    }

    private fun badgeOf(holder: ViewGroup): ImageView? {
        holder.findViewById<ImageView>(R.id.remote_origin_badge)?.let { return it }
        if (holder !is RelativeLayout) return null
        val density = holder.resources.displayMetrics.density
        val size = (20 * density).toInt()
        val pad = (3 * density).toInt()
        val margin = (4 * density).toInt()
        val badge = ImageView(holder.context).apply {
            id = R.id.remote_origin_badge
            setBackgroundResource(R.drawable.circle_black_background)
            setPadding(pad, pad, pad, pad)
            visibility = View.GONE
            layoutParams = RelativeLayout.LayoutParams(size, size).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                addRule(RelativeLayout.ALIGN_PARENT_END)
                setMargins(margin, margin, margin, margin)
            }
        }
        holder.addView(badge)
        return badge
    }

    private fun currentIndex(activity: Activity, onIndexReady: () -> Unit): Index? {
        val current = index
        val stale = current == null || SystemClock.elapsedRealtime() - current.loadedAt > TTL_MS
        if (stale && !loading) {
            loading = true
            val app = activity.applicationContext
            Thread {
                try {
                    val dao = GalleryDatabase.getInstance(app).RemoteMetaDao()
                    val fresh = Index(
                        local = OriginRules.index(dao.localNameSizes().map { it.name to it.size }),
                        remote = OriginRules.index(dao.remoteNameSizes().map { it.name to it.size }),
                        nameOnly = app.config.remoteDedupMode == REMOTE_DEDUP_NAME,
                        loadedAt = SystemClock.elapsedRealtime(),
                    )
                    val old = index
                    index = fresh
                    val changed = old == null || old.nameOnly != fresh.nameOnly || old.local != fresh.local || old.remote != fresh.remote
                    if (changed) activity.runOnUiThread(onIndexReady)
                } catch (e: Exception) {
                    RemoteLog.e("origin index", e)
                } finally {
                    loading = false
                }
            }.start()
        }
        return current
    }
}
