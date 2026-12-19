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
    @ColumnInfo(name = "stamp") var stamp: String,
)

data class TextRow(val path: String, val name: String, val size: Long, val text: String)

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
        "SELECT t.full_path AS path, m.filename AS name, m.size AS size, t.description AS text FROM media_text t " +
            "JOIN media m ON m.full_path = t.full_path WHERE t.description != '' AND m.deleted_ts = 0"
    )
    fun allTexts(): List<TextRow>
}
