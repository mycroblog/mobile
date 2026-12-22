package dev.mycroblog.core.data

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.mycroblog.core.data.store.OutboxDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The outbox holds what a person wrote (ADR-0008 §1): an update of the app keeps it. */
class OutboxMigrationTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun draftsAndUnsentPostsOfTheLastVersionAreKept() = runBlocking<Unit> {
        val file = folder.root.resolve("outbox.db")
        val schema = File("schemas/dev.mycroblog.core.data.store.OutboxDatabase/2.json").readText()
        create(file, Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject)

        val database = Room.databaseBuilder<OutboxDatabase>(file.path).setDriver(BundledSQLiteDriver()).build()
        try {
            assertEquals("{\"text\":\"draft\"}", database.posts().draft("me", "")?.draft)
            val post = checkNotNull(database.posts().post("id"))
            assertEquals("{\"text\":\"unsent\"}", post.draft)
            assertEquals("EXPIRED", post.failure)
            assertEquals("PUBLISH", post.kind)
            assertFalse(post.saved)
        } finally {
            database.close()
        }
    }

    private fun create(file: File, schema: JsonObject) {
        val connection = BundledSQLiteDriver().open(file.path)
        for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
            val table = entity.getValue("tableName").jsonPrimitive.content
            val sql = entity.getValue("createSql").jsonPrimitive.content
            connection.execSQL(sql.replace("\${TABLE_NAME}", table))
        }
        schema.getValue("setupQueries").jsonArray.forEach { connection.execSQL(it.jsonPrimitive.content) }
        connection.execSQL("INSERT INTO drafts VALUES('me', '', '{\"text\":\"draft\"}')")
        connection.execSQL(
            "INSERT INTO outbox(id, context, draft, createdAt, uploads, retryAt, failure) " +
                "VALUES('id', 'me', '{\"text\":\"unsent\"}', 1, '{}', 0, 'EXPIRED')",
        )
        connection.execSQL("PRAGMA user_version = 2")
        connection.close()
    }
}
