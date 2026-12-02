package app.pdfstudio.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "recent_files")
data class RecentFile(
    @PrimaryKey val uri: String,
    val name: String,
    val lastPage: Int,
    val pageCount: Int,
    val lastOpened: Long,
    val sizeBytes: Long,
)

@Entity(tableName = "saved_files")
data class SavedFile(
    @PrimaryKey val uri: String,
    val name: String,
    val createdAt: Long,
    val sizeBytes: Long,
)

@Dao
interface FileDao {
    @Query("SELECT * FROM recent_files ORDER BY lastOpened DESC LIMIT 50")
    fun recent(): Flow<List<RecentFile>>

    @Query("SELECT * FROM recent_files WHERE uri = :uri")
    suspend fun getRecent(uri: String): RecentFile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRecent(r: RecentFile)

    @Query("DELETE FROM recent_files WHERE uri = :uri")
    suspend fun deleteRecent(uri: String)

    @Query("DELETE FROM recent_files")
    suspend fun clearRecent()

    @Query("SELECT * FROM saved_files ORDER BY createdAt DESC")
    fun saved(): Flow<List<SavedFile>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSaved(f: SavedFile)

    @Query("DELETE FROM saved_files WHERE uri = :uri")
    suspend fun deleteSaved(uri: String)
}

@Database(entities = [RecentFile::class, SavedFile::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fileDao(): FileDao
}
