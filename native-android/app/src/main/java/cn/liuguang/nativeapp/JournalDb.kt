package cn.liuguang.nativeapp

import android.content.Context
import androidx.room.*

@Entity
internal class Thumbnail(@PrimaryKey val id: Long, val bytes: ByteArray)

@Dao
internal abstract class JournalDao {
    @Query("SELECT * FROM Story") abstract fun stories(): List<Story>
    @Query("SELECT * FROM Photo ORDER BY position") abstract fun photos(): List<Photo>
    @Query("SELECT bytes FROM Thumbnail WHERE id = :id") abstract fun thumbnail(id: Long): ByteArray?
    @Query("SELECT COALESCE(SUM(length(bytes)), 0) FROM Thumbnail") abstract fun thumbnailBytes(): Long
    @Query("SELECT COUNT(*) FROM Thumbnail") abstract fun thumbnailCount(): Int
    @Query("DELETE FROM Thumbnail") abstract fun clearThumbnails()
    @Query("SELECT id FROM Thumbnail") abstract fun cachedIds(): List<Long>
    @Query("DELETE FROM Story WHERE id IN (:ids)") abstract fun removeStories(ids: List<Long>)
    @Query("DELETE FROM Photo WHERE storyId IN (:ids)") abstract fun removePhotoGroups(ids: List<Long>)
    @Query("DELETE FROM Thumbnail WHERE id NOT IN (SELECT id FROM Photo)") abstract fun prune()
    @Query("DELETE FROM Photo WHERE storyId = :id") abstract fun removePhotos(id: Long)
    @Query("DELETE FROM Story WHERE id = :id") abstract fun removeStory(id: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract fun insertStories(items: List<Story>)
    @Insert abstract fun insertPhotos(items: List<Photo>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract fun put(image: Thumbnail)

    @Transaction
    open fun entries(): List<Entry> {
        val photos = photos().groupBy { it.storyId }
        return stories().map { Entry(it, photos[it.id].orEmpty()) }.chronological()
    }

    // Only replace the snapshot after all pages have been verified.
    @Transaction
    open fun replace(items: List<Entry>): Int {
        val old = stories().associateBy { it.id }
        val oldPhotos = photos().groupBy { it.storyId }
        val incoming = items.associateBy { it.story.id }
        require(incoming.size == items.size)
        val removed = old.keys - incoming.keys
        val stories = items.mapNotNull { it.story.takeUnless { story -> old[story.id] == story } }
        val changes = items.filter { oldPhotos[it.story.id].orEmpty() != it.photos }
        val drop = removed.filter { it in oldPhotos } + changes.mapNotNull {
            it.story.id.takeIf(oldPhotos::containsKey)
        }
        for (ids in removed.chunked(500)) removeStories(ids)
        for (ids in drop.chunked(500)) removePhotoGroups(ids)
        if (stories.isNotEmpty()) insertStories(stories)
        if (changes.isNotEmpty()) insertPhotos(changes.flatMap { it.photos })
        if (drop.isNotEmpty()) prune()
        // Count story mutations and changed photo groups, not individual SQL rows.
        return removed.size + stories.size + changes.size
    }

    @Transaction
    open fun update(id: Long, entry: Entry?) {
        removePhotos(id)
        removeStory(id)
        if (entry != null) {
            require(entry.story.id == id)
            insertStories(listOf(entry.story))
            insertPhotos(entry.photos)
        }
        prune()
    }

    @Transaction
    open fun saveIfVisible(image: Thumbnail) {
        if (contains(image.id)) put(image)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM Photo WHERE id = :id)")
    abstract fun contains(id: Long): Boolean
}

@Database(entities = [Story::class, Photo::class, Thumbnail::class], version = 1)
internal abstract class JournalDb : RoomDatabase() {
    abstract fun journal(): JournalDao

    companion object {
        fun open(context: Context, userId: Long): JournalDb =
            Room.databaseBuilder(context, JournalDb::class.java,
                context.noBackupFilesDir.resolve("$HOST-$userId.db").absolutePath).build()
    }
}
