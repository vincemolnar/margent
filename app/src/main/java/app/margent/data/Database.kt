package app.margent.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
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
    /** "en" or "hu"; null = guess from the text. */
    val languageOverride: String? = null,
    @ColumnInfo(defaultValue = "1") val allowOnlineStt: Boolean = true,
    val localPath: String? = null,
    @ColumnInfo(defaultValue = "0") val canWrite: Boolean = false,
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

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(doc: DocumentEntity): Long

    @Update
    suspend fun update(doc: DocumentEntity)

    @Query("DELETE FROM document WHERE id = :id")
    suspend fun delete(id: Long)
}

@Database(entities = [DocumentEntity::class], version = 1, exportSchema = true)
abstract class MargentDatabase : RoomDatabase() {
    abstract fun documents(): DocumentDao

    companion object {
        fun create(context: Context): MargentDatabase =
            Room.databaseBuilder(context, MargentDatabase::class.java, "margent.db").build()
    }
}
