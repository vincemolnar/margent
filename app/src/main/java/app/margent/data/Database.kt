package app.margent.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * SPEC.md → Annotation storage → Room schema, `document` table. Two columns beyond the spec:
 * [localPath], the app-storage copy of content that arrived with a temporary grant
 * (SPEC.md → Receiving files), and [canWrite], whether a persistable permission was taken.
 */
@Entity(tableName = "document", indices = [Index(value = ["uri"], unique = true)])
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uri: String,
    val displayName: String,
    val contentSha256: String,
    val lastOpenedAt: Long,
    /** A BCP 47 tag ("de-DE"; older rows: "en", "hu"); null = guess from the text. */
    val languageOverride: String? = null,
    @ColumnInfo(defaultValue = "1") val allowOnlineStt: Boolean = true,
    val localPath: String? = null,
    @ColumnInfo(defaultValue = "0") val canWrite: Boolean = false,
    /** SPEC.md → Reading position: source offset of the unit last selected; -1 = none yet. */
    @ColumnInfo(defaultValue = "-1") val readingOffset: Int = -1,
)

/** SPEC.md → Room schema, `annotation` table. Offsets are source UTF-16 indices. */
@Entity(
    tableName = "annotation",
    foreignKeys = [ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["documentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("documentId")],
)
data class AnnotationEntity(
    @PrimaryKey val id: String,
    val documentId: Long,
    /** SENTENCE or WORD. */
    val unitKind: String,
    val start: Int,
    val end: Int,
    val exact: String,
    val prefix: String,
    val suffix: String,
    val text: String,
    val language: String,
    /** ANCHORED or ORPHANED. */
    val status: String,
    val createdAt: Long,
    val modifiedAt: Long,
)

/** SPEC.md → Room schema, `clip` table (used from M3 on). */
@Entity(
    tableName = "clip",
    foreignKeys = [ForeignKey(entity = AnnotationEntity::class, parentColumns = ["id"], childColumns = ["annotationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("annotationId")],
)
data class ClipEntity(
    @PrimaryKey val id: String,
    val annotationId: String,
    val fileName: String,
    val durationMs: Long,
    val transcript: String,
    val language: String,
    /** L1, L2 or L3 (SPEC.md → Degradation ladder). */
    val recognizerLevel: String,
    /** DONE, PENDING or FAILED. */
    val transcriptStatus: String,
    val createdAt: Long,
    /** Order within the note. */
    val position: Int,
)

@Dao
interface DocumentDao {
    @Query("SELECT * FROM document ORDER BY lastOpenedAt DESC LIMIT :limit")
    fun recent(limit: Int = 50): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM document WHERE id = :id")
    suspend fun byId(id: Long): DocumentEntity?

    @Query("SELECT * FROM document WHERE uri = :uri")
    suspend fun byUri(uri: String): DocumentEntity?

    @Query("SELECT * FROM document WHERE contentSha256 = :sha ORDER BY lastOpenedAt DESC LIMIT 1")
    suspend fun bySha(sha: String): DocumentEntity?

    @Query("SELECT * FROM document")
    suspend fun all(): List<DocumentEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(doc: DocumentEntity): Long

    @Update
    suspend fun update(doc: DocumentEntity)

    @Query("DELETE FROM document WHERE id = :id")
    suspend fun delete(id: Long)

    /** Only this column, so that it never races with whole-row updates. */
    @Query("UPDATE document SET readingOffset = :offset WHERE id = :id")
    suspend fun setReadingOffset(id: Long, offset: Int)
}

@Dao
interface AnnotationDao {
    @Query("SELECT * FROM annotation WHERE documentId = :documentId ORDER BY start, `end`")
    fun forDocument(documentId: Long): Flow<List<AnnotationEntity>>

    @Query("SELECT * FROM annotation WHERE documentId = :documentId")
    suspend fun forDocumentOnce(documentId: Long): List<AnnotationEntity>

    @Query("SELECT * FROM annotation WHERE id = :id")
    suspend fun byId(id: String): AnnotationEntity?

    @Upsert
    suspend fun upsert(a: AnnotationEntity)

    @Upsert
    suspend fun upsertAll(a: List<AnnotationEntity>)

    @Query("DELETE FROM annotation WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM clip WHERE annotationId = :annotationId ORDER BY position")
    suspend fun clips(annotationId: String): List<ClipEntity>

    @Query("SELECT clip.* FROM clip JOIN annotation ON clip.annotationId = annotation.id WHERE annotation.documentId = :documentId ORDER BY clip.position")
    fun clipsForDocument(documentId: Long): Flow<List<ClipEntity>>

    @Query("SELECT * FROM clip WHERE transcriptStatus = 'PENDING'")
    suspend fun pendingClips(): List<ClipEntity>

    @Query("SELECT * FROM clip")
    suspend fun allClips(): List<ClipEntity>

    @Upsert
    suspend fun upsertClip(c: ClipEntity)

    @Query("DELETE FROM clip WHERE id = :id")
    suspend fun deleteClip(id: String)

    /** Replaces an annotation and its clip rows in one transaction. */
    @Transaction
    suspend fun replace(a: AnnotationEntity, clips: List<ClipEntity>) {
        upsert(a)
        val keep = clips.map { it.id }.toSet()
        for (old in clips(a.id)) if (old.id !in keep) deleteClip(old.id)
        for (c in clips) upsertClip(c)
    }
}

@Database(
    entities = [DocumentEntity::class, AnnotationEntity::class, ClipEntity::class],
    version = 3,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
)
abstract class MargentDatabase : RoomDatabase() {
    abstract fun documents(): DocumentDao
    abstract fun annotations(): AnnotationDao

    companion object {
        fun create(context: Context): MargentDatabase =
            Room.databaseBuilder(context, MargentDatabase::class.java, "margent.db").build()
    }
}
