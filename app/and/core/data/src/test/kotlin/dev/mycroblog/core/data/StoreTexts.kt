package dev.mycroblog.core.data

import androidx.room3.useReaderConnection
import dev.mycroblog.core.data.store.StoreDatabase

/**
 * Every value of every table of the store, as text, that contains [text], as `table.column: value`: what a test finds
 * left of something whatever the schema keeps it in.
 */
suspend fun StoreDatabase.textsContaining(text: String): List<String> = useReaderConnection { connection ->
    val tables = connection.usePrepared("SELECT name FROM sqlite_master WHERE type = 'table'") { statement ->
        buildList { while (statement.step()) add(statement.getText(0)) }
    }
    tables.flatMap { table ->
        connection.usePrepared("SELECT * FROM \"$table\"") { statement ->
            buildList {
                while (statement.step()) {
                    for (column in 0 until statement.getColumnCount()) {
                        if (statement.isNull(column)) continue
                        val value = statement.getBlob(column).toString(Charsets.UTF_8)
                        if (text in value) add("$table.${statement.getColumnName(column)}: $value")
                    }
                }
            }
        }
    }
}
