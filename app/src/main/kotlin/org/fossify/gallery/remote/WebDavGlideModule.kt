package org.fossify.gallery.remote

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.Registry
import com.bumptech.glide.annotation.GlideModule
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.module.LibraryGlideModule
import com.bumptech.glide.signature.ObjectKey
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.helpers.TYPE_VIDEOS
import java.io.FileInputStream
import java.io.InputStream

/**
 * Teaches Glide to load remote (`/webdav~/...`) paths. Every existing `Glide.with(ctx).load(medium.path)` call in the
 * app (grid thumbnails, viewer, video poster) therefore works for remote media without being touched.
 * Coexists with the app's existing AppGlideModule (SvgModule): library modules can be added freely.
 */
@GlideModule
class WebDavGlideModule : LibraryGlideModule() {
    override fun registerComponents(context: Context, glide: Glide, registry: Registry) {
        registry.prepend(String::class.java, InputStream::class.java, Factory(context.applicationContext))
    }

    private class Factory(private val context: Context) : ModelLoaderFactory<String, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory) = Loader(context)
        override fun teardown() = Unit
    }

    private class Loader(private val context: Context) : ModelLoader<String, InputStream> {
        override fun handles(model: String) = RemotePath.isRemote(model)

        override fun buildLoadData(model: String, width: Int, height: Int, options: Options) =
            ModelLoader.LoadData(ObjectKey(model), Fetcher(context, model, width, height))
    }

    private class Fetcher(
        private val context: Context,
        private val model: String,
        private val width: Int,
        private val height: Int,
    ) : DataFetcher<InputStream> {
        private var stream: InputStream? = null

        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            try {
                val client = RemoteClients.forPath(context, model)
                    ?: return callback.onLoadFailed(IllegalStateException("No account for $model"))
                val etag = GalleryDatabase.getInstance(context).RemoteMetaDao().get(model)?.etag
                val cache = RemoteCache(context)
                val isVideo = RemoteIndexer.typeOf(model) == TYPE_VIDEOS
                // Grid cells ask for small targets -> cached 512px thumbnail. The viewer asks for screen size or
                // SIZE_ORIGINAL -> the real file from the originals cache. Videos are never downloaded here.
                val wantsThumb = width in 1..THUMB_MAX && height in 1..THUMB_MAX
                val file = when {
                    isVideo -> cache.videoThumbnail(client, model, etag)
                    wantsThumb -> cache.thumbnail(client, model, etag)
                    else -> cache.original(client, model, etag)
                }
                if (file == null) {
                    RemoteLog.e("glide $model (${width}x$height): no file produced")
                    return callback.onLoadFailed(IllegalStateException("Cannot load $model"))
                }
                stream = FileInputStream(file)
                callback.onDataReady(stream)
            } catch (e: Exception) {
                RemoteLog.e("glide $model", e)
                callback.onLoadFailed(e)
            }
        }

        override fun cleanup() {
            runCatching { stream?.close() }
        }

        override fun cancel() = Unit
        override fun getDataClass() = InputStream::class.java

        // LOCAL lets Glide also keep its decoded/transformed result in its resource cache, on top of ours.
        override fun getDataSource() = DataSource.LOCAL
    }

    private companion object {
        const val THUMB_MAX = 700
    }
}
