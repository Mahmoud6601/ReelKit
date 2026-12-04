package com.reelkit.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class G5RoomSchemaTest {
    @Test
    fun exportedV2SchemaContainsForeignKeysAndNoCaseTags() {
        val candidates = listOf(
            File("schemas/com.reelkit.app.data.db.ReelKitDatabase/2.json"),
            File("app/schemas/com.reelkit.app.data.db.ReelKitDatabase/2.json"),
        )
        val schemaFile = candidates.firstOrNull { it.isFile }
            ?: error("Exported Room schema 2.json not found in ${candidates.map { it.absolutePath }}")
        val text = schemaFile.readText()
        assertTrue(text.contains("\"version\": 2"))
        assertTrue(text.contains("\"onDelete\": \"SET NULL\""))
        assertTrue(text.contains("\"onDelete\": \"CASCADE\""))
        assertTrue(text.contains("COLLATE NOCASE"))
    }
}
