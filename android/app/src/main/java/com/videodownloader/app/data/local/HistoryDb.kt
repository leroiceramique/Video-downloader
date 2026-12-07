package com.videodownloader.app.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

// ═══════════════════════════════════════════════════════════════
// سجل التحميلات المحلي — يبقى على الجهاز حتى بعد إغلاق التطبيق
// ═══════════════════════════════════════════════════════════════

@Entity(tableName = "history")
data class HistoryItem(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val sourceUrl: String,
    val title: String,
    val thumbnail: String?,
    val formatLabel: String,          // "720p" أو "MP3 320"
    val fileName: String?,
    val fileUri: String?,             // مسار الملف بعد حفظه في مجلد التنزيلات
    val sizeBytes: Long?,
    val status: String,               // saving | completed | failed
    val createdAt: Long
)

@Dao
interface HistoryDao {

    @Insert
    suspend fun insert(item: HistoryItem): Long

    @Query("SELECT * FROM history ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<HistoryItem>>

    @Query("UPDATE history SET status = :status, fileUri = :fileUri, sizeBytes = :sizeBytes WHERE rowId = :rowId")
    suspend fun updateResult(rowId: Long, status: String, fileUri: String?, sizeBytes: Long?)

    @Query("UPDATE history SET status = :status WHERE rowId = :rowId")
    suspend fun updateStatus(rowId: Long, status: String)

    @Delete
    suspend fun delete(item: HistoryItem)

    @Query("DELETE FROM history")
    suspend fun clearAll()
}

@Database(entities = [HistoryItem::class], version = 1, exportSchema = false)
abstract class HistoryDb : RoomDatabase() {

    abstract fun dao(): HistoryDao

    companion object {
        @Volatile
        private var instance: HistoryDb? = null

        fun get(context: Context): HistoryDb =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HistoryDb::class.java,
                    "history.db"
                ).build().also { instance = it }
            }
    }
}
