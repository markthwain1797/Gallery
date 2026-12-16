package org.fossify.gallery.remote

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/** Remote-only data kept beside the regular `media` row, which stays untouched so upstream merges stay easy. */
@Entity(tableName = "remote_media", indices = [Index(value = ["full_path"], unique = true)])
data class RemoteMeta(
    @PrimaryKey(autoGenerate = true) var id: Long?,
    @ColumnInfo(name = "full_path") var path: String,
    @ColumnInfo(name = "parent_path") var parentPath: String,
    @ColumnInfo(name = "etag") var etag: String,
    @ColumnInfo(name = "exif_checked") var exifChecked: Boolean,
    @ColumnInfo(name = "latitude") var latitude: Double?,
    @ColumnInfo(name = "longitude") var longitude: Double?,
    @ColumnInfo(name = "date_source", defaultValue = "0") var dateSource: Int = SOURCE_MODIFIED,
)

const val SOURCE_MODIFIED = 0 // nothing better found: the server's modification time
const val SOURCE_EXIF = 1
const val SOURCE_NAME = 2
const val SOURCE_CREATION = 3

data class SourceCount(val source: Int, val n: Int)

data class PathSize(val path: String, val size: Long)

data class NameSize(val name: String, val size: Long)

@Dao
interface RemoteMetaDao {
    @Query("SELECT * FROM remote_media WHERE parent_path = :parent")
    fun getByParent(parent: String): List<RemoteMeta>

    @Query("SELECT * FROM remote_media WHERE full_path = :path")
    fun get(path: String): RemoteMeta?

    @Query("SELECT * FROM remote_media WHERE exif_checked = 0 ORDER BY id LIMIT :limit OFFSET :offset")
    fun getUnchecked(limit: Int, offset: Int): List<RemoteMeta>

    @Query("SELECT date_source AS source, COUNT(*) AS n FROM remote_media WHERE exif_checked = 1 GROUP BY date_source")
    fun countBySource(): List<SourceCount>

    @Query("SELECT full_path FROM remote_media WHERE exif_checked = 1 AND date_source = 0 ORDER BY RANDOM() LIMIT :n")
    fun sampleUndated(n: Int): List<String>

    @Query("SELECT full_path AS path, size AS size FROM media WHERE filename = :name COLLATE NOCASE AND full_path LIKE '/webdav~/%'")
    fun remoteByName(name: String): List<PathSize>

    @Query("SELECT filename AS name, size AS size FROM media WHERE full_path LIKE '/webdav~/%' AND deleted_ts = 0")
    fun remoteNameSizes(): List<NameSize>

    @Query("SELECT filename AS name, size AS size FROM media WHERE full_path NOT LIKE '/webdav~/%' AND deleted_ts = 0")
    fun localNameSizes(): List<NameSize>

    @Query("SELECT full_path FROM remote_media WHERE full_path LIKE :pattern")
    fun pathsOfAccount(pattern: String): List<String>

    @Query("SELECT COUNT(*) FROM remote_media WHERE exif_checked = 0")
    fun countUnchecked(): Int

    @Query("SELECT COUNT(*) FROM remote_media")
    fun countAll(): Int


    @Query("SELECT * FROM remote_media WHERE latitude IS NOT NULL AND longitude IS NOT NULL")
    fun getGeotagged(): List<RemoteMeta>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(meta: RemoteMeta)

    @Query("DELETE FROM remote_media WHERE full_path = :path")
    fun delete(path: String)
}
