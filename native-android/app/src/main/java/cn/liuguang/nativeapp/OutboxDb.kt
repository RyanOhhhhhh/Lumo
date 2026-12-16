package cn.liuguang.nativeapp

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

internal enum class Phase { WAITING, SENDING, RETRY, FAILED, SIGN_IN }

@Entity(primaryKeys = ["owner", "id"])
internal data class Pending(
    val owner: Long,
    val id: String,
    val created: Long,
    val payload: String,
    val phase: Phase = Phase.WAITING,
    val reason: String? = null
) {
    fun draft() = Draft.decode(payload).also { require(it.key == id) }
}

@Dao
internal interface PendingDao {
    @Query("SELECT * FROM Pending WHERE owner = :owner ORDER BY created, id")
    fun observe(owner: Long): Flow<List<Pending>>

    @Query("SELECT * FROM Pending WHERE owner = :owner ORDER BY created, id")
    fun all(owner: Long): List<Pending>

    @Query("SELECT * FROM Pending WHERE owner = :owner AND id = :id")
    fun find(owner: Long, id: String): Pending?

    @Insert fun insert(row: Pending)
    @Update fun update(row: Pending): Int
    @Delete fun delete(row: Pending): Int

    @Query("DELETE FROM Pending WHERE owner=:owner AND id=:id AND phase != 'SENDING'")
    fun deleteIdle(owner: Long, id: String): Int

    @Query("UPDATE Pending SET phase='WAITING', reason=NULL WHERE owner=:owner AND id=:id AND phase=:expected AND phase != 'SENDING'")
    fun requeue(owner: Long, id: String, expected: Phase): Int

    @Query("UPDATE Pending SET phase='SENDING', reason=NULL WHERE owner=:owner AND id=:id AND phase != 'FAILED'")
    fun claim(owner: Long, id: String): Int
}

// Pending data is independent of the replaceable server snapshot.
@Database(entities = [Pending::class], version = 1)
internal abstract class OutboxDb : RoomDatabase() {
    abstract fun pending(): PendingDao

    companion object {
        @Volatile private var instance: OutboxDb? = null

        fun get(context: Context): OutboxDb = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, OutboxDb::class.java,
                context.noBackupFilesDir.resolve("$HOST-outbox.db").absolutePath
            ).build().also { instance = it }
        }
    }
}
