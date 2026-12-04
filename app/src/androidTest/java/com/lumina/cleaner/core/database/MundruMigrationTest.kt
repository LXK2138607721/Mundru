package com.lumina.cleaner.core.database

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class MundruMigrationTest {
    @Test
    fun upgradesV4AndV5AndKeepsReviewTotalWhenConfirmedPhotoIsDeleted() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val schema = instrumentation.context.assets
            .open("com.lumina.cleaner.core.database.MundruDatabase/5.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val uri = "content://media/external/images/media/42"

        for (oldVersion in 4..5) {
            val name = "mundru-migration-$oldVersion-${UUID.randomUUID()}.db"
            val file = context.getDatabasePath(name)
            file.parentFile?.mkdirs()
            try {
                SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                    val entities = schema.getJSONArray("entities")
                    for (index in 0 until entities.length()) {
                        val entity = entities.getJSONObject(index)
                        val table = entity.getString("tableName")
                        val create = entity.getString("createSql").replace("\${TABLE_NAME}", table)
                        old.execSQL(if (oldVersion == 4) create.replace(", `dHash` INTEGER", "") else create)
                        val indices = entity.optJSONArray("indices")
                        for (i in 0 until (indices?.length() ?: 0)) {
                            old.execSQL(indices!!.getJSONObject(i).getString("createSql").replace("\${TABLE_NAME}", table))
                        }
                    }

                    old.execSQL("""
                        INSERT INTO photos (id, uriString, displayName, dateModified, dateTaken, size, width, height,
                            isLivePhoto, motionVideoOffset, motionVideoLength, isHdr, viewCount, lastViewedAt)
                        VALUES (42, ?, 'IMG.jpg', 100, 100, 512, 20, 20, 0, 0, 0, 0, 7, 300)
                    """.trimIndent(), arrayOf(uri))
                    if (oldVersion == 5) old.execSQL("UPDATE photos SET dHash = 17 WHERE id = 42")
                    old.execSQL("INSERT INTO local_trash VALUES (42, ?, 512, 400)", arrayOf(uri))
                    old.version = oldVersion
                }

                val database = Room.databaseBuilder(context, MundruDatabase::class.java, name)
                    .addMigrations(MundruDatabase.MIGRATION_4_5, MundruDatabase.MIGRATION_5_6)
                    .build()
                try {
                    val dao = database.photoDao()
                    assertEquals(42L, dao.getTrashItems().first().single().photoId)
                    assertEquals(300L, dao.getPhotoById(42L)?.lastViewedAt)
                    assertNull(dao.getPhotoById(42L)?.dHash)
                    assertEquals(7L, dao.getTotalReviewedCount())

                    repeat(2) { dao.removeConfirmedDeletedPhotos(listOf(uri)) }
                    assertNull(dao.getPhotoById(42L))
                    assertEquals(emptyList<LocalTrashEntity>(), dao.getTrashItems().first())
                    assertEquals(7L, dao.getTotalReviewedCount())
                } finally {
                    database.close()
                }
            } finally {
                context.deleteDatabase(name)
            }
        }
    }
}
