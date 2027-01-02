package org.fossify.gallery.search

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/** Free text of a photo (description, comment, keywords), kept beside the regular `media` row. */
@Entity(tableName = "media_text", indices = [Index(value = ["full_path"], unique = true)])
data class MediaText(
    @PrimaryKey(autoGenerate = true) var id: Long?,
    @ColumnInfo(name = "full_path") var path: String,
    @ColumnInfo(name = "description") var description: String,
    @ColumnInfo(name = "search_text") var searchText: String,
    @ColumnInfo(name = "stamp") var stamp: String,
) {
    companion object {
        fun of(path: String, description: String, stamp: String) = MediaText(null, path, description, SearchText.build(description), stamp)
    }
}

data class TextHit(val path: String, val name: String)

data class ToIndex(val path: String, val size: Long, val modified: Long)

@Dao
interface MediaTextDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(text: MediaText)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertAll(texts: List<MediaText>)

    @Query(
        "SELECT m.full_path AS path, m.size AS size, m.last_modified AS modified FROM media m " +
            "LEFT JOIN media_text t ON t.full_path = m.full_path " +
            "WHERE m.full_path NOT LIKE '/webdav~/%' AND m.deleted_ts = 0 AND m.type = 1 " +
            "AND (t.full_path IS NULL OR t.stamp != (m.size || ':' || m.last_modified)) LIMIT :limit"
    )
    fun localToIndex(limit: Int): List<ToIndex>

    @Query(
        "SELECT t.full_path AS path, m.filename AS name FROM media_text t " +
            "JOIN media m ON m.full_path = t.full_path " +
            "WHERE m.deleted_ts = 0 AND (instr(t.search_text, :plain) > 0 OR instr(t.search_text, :german) > 0)"
    )
    fun hits(plain: String, german: String): List<TextHit>

    @Query("SELECT description FROM media_text WHERE full_path = :path")
    fun description(path: String): String?

    /** The text of the server copy of a photo on the device (copies are matched by name). */
    @Query(
        "SELECT t.description FROM media_text t JOIN media m ON m.full_path = t.full_path " +
            "WHERE m.filename = :name COLLATE NOCASE AND m.full_path LIKE '/webdav~/%' " +
            "AND m.deleted_ts = 0 AND t.description != '' LIMIT 1"
    )
    fun serverDescription(name: String): String?
}
