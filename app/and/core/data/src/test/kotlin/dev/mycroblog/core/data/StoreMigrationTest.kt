package dev.mycroblog.core.data

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.mycroblog.core.data.store.RelationshipEntity
import dev.mycroblog.core.data.store.StoreDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoreMigrationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun theTimelinesOfTheLastVersionAreKept() = runBlocking<Unit> {
        val file = folder.root.resolve("store.db")
        val schema = File("schemas/dev.mycroblog.core.data.store.StoreDatabase/8.json").readText()
        val old = Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject
        val connection = BundledSQLiteDriver().open(file.path)
        for (entity in old.getValue("entities").jsonArray.map { it.jsonObject }) {
            val table = entity.getValue("tableName").jsonPrimitive.content
            val indices = entity["indices"]?.jsonArray.orEmpty().map { it.jsonObject }
            for (sql in (listOf(entity) + indices).map { it.getValue("createSql").jsonPrimitive.content }) {
                connection.execSQL(sql.replace("\${TABLE_NAME}", table))
            }
        }
        old.getValue("setupQueries").jsonArray.forEach { connection.execSQL(it.jsonPrimitive.content) }
        connection.execSQL("INSERT INTO timeline_entries VALUES('me', 'home', 0, 'post')")
        connection.execSQL("PRAGMA user_version = 8")
        connection.close()

        val database = Room.databaseBuilder<StoreDatabase>(file.path).setDriver(BundledSQLiteDriver()).build()
        try {
            val dao = database.timelines()
            assertEquals(listOf("post"), dao.ids("me", "home"))
            assertTrue(dao.relationships("me").first().isEmpty())
            val blocked = RelationshipEntity("me", "bob", true, false, null, null, 1)
            dao.saveRelationships(listOf(blocked))
            assertEquals(listOf(blocked), dao.relationships("me").first())
        } finally {
            database.close()
        }
    }
}
