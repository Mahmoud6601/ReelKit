package com.reelkit.app

import com.reelkit.app.vault.VaultIntakeItem
import com.reelkit.app.vault.VaultIntakeManifest
import com.reelkit.app.vault.VaultIntakeResult
import com.reelkit.app.vault.VaultSourceMissingException
import com.reelkit.app.vault.consumeVaultIntake
import com.reelkit.app.vault.parseVaultIntakeManifestItems
import com.reelkit.app.vault.writeManifestFileAtomically
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Pass5VaultIntakeTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun missingSourcesAreSkippedAndLaterSourcesStillImport() = runTest {
        val directory = temporaryFolder.newFolder()
        val batch = File(directory, "batch.rki")
        val items = (1..4).map { VaultIntakeItem("file:///source$it") }
        writeManifestFileAtomically(batch, items)
        val visited = mutableListOf<VaultIntakeItem>()

        val result = consumeVaultIntake(items, batch) { entry ->
            visited.add(entry)
            if (entry == items[0] || entry == items[2]) {
                throw VaultSourceMissingException("missing ${entry.sourceUriOrPath}")
            }
        }

        assertEquals(items, visited)
        assertEquals(VaultIntakeResult(2, 2, "missing ${items[2].sourceUriOrPath}"), result)
        assertFalse(batch.exists())
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun cleanupFailureAndCancellationRetainFailedItemAfterMissingSourcesAreSkipped() = runTest {
        for (failure in listOf(IOException("cleanup failed"), CancellationException("auth cancelled"))) {
            val directory = temporaryFolder.newFolder()
            val batch = File(directory, "batch.rki")
            val items = (1..4).map { VaultIntakeItem("file:///source$it") }
            writeManifestFileAtomically(batch, items)

            try {
                consumeVaultIntake(items, batch) { entry ->
                    when (entry) {
                        items[0] -> throw VaultSourceMissingException("missing source")
                        items[2] -> throw failure
                        else -> Unit
                    }
                }
                fail("Expected the original failure to propagate")
            } catch (caught: Exception) {
                assertSame(failure, caught)
            }

            val remaining = Json.decodeFromString<VaultIntakeManifest>(batch.readText()).items
            assertEquals(items.drop(2), remaining)
            assertEquals(listOf(batch), directory.listFiles()!!.toList())
            val resumed = consumeVaultIntake(remaining, batch) { }
            assertEquals(VaultIntakeResult(2, 0), resumed)
            assertFalse(batch.exists())
        }
    }

    @Test fun missingDirectSourceReturnsSummaryWithoutManifest() = runTest {
        val cause = IOException("unreadable")
        val result = consumeVaultIntake(listOf(VaultIntakeItem("content://missing")), null) {
            throw VaultSourceMissingException("missing source", cause)
        }
        assertEquals(VaultIntakeResult(0, 1, "missing source"), result)
    }

    @Test fun atomicManifestReplacementPreservesOtherFilesAndRemovesStagingFile() {
        val directory = temporaryFolder.newFolder()
        val batch = File(directory, "batch.rki")
        val unrelated = File(directory, "malformed.rki").apply { writeText("unrelated malformed file") }
        writeManifestFileAtomically(batch, listOf(VaultIntakeItem("file:///old")))
        val replacement = listOf(VaultIntakeItem("file:///new", listOf("/cleanup"), 42L))

        writeManifestFileAtomically(batch, replacement)

        assertEquals(replacement, Json.decodeFromString<VaultIntakeManifest>(batch.readText()).items)
        assertEquals("unrelated malformed file", unrelated.readText())
        assertFalse(File(directory, "${batch.name}.tmp").exists())
    }

    @Test fun failedAtomicManifestReplacementRemovesStagingAndPreservesTarget() {
        val directory = temporaryFolder.newFolder()
        val target = File(directory, "batch.rki").apply { mkdir() }
        val existing = File(target, "existing").apply { writeText("preserve me") }

        try {
            writeManifestFileAtomically(target, listOf(VaultIntakeItem("file:///new")))
            fail("A nonempty directory must not be replaced with a manifest")
        } catch (_: IOException) { }

        assertEquals("preserve me", existing.readText())
        assertFalse(File(directory, "${target.name}.tmp").exists())
    }

    @Test fun manifestParserSupportsLegacyNewlineUrisAndRejectsCorruptPayloads() {
        val legacy = parseVaultIntakeManifestItems("file:///a.mp4\n\ncontent://media/external/video/media/7\n/data/user/0/c.jpg\n")
        assertEquals(
            listOf(
                VaultIntakeItem("file:///a.mp4"),
                VaultIntakeItem("content://media/external/video/media/7"),
                VaultIntakeItem("/data/user/0/c.jpg"),
            ),
            legacy,
        )
        assertEquals(emptyList<VaultIntakeItem>(), parseVaultIntakeManifestItems("   \n "))
        assertNull(parseVaultIntakeManifestItems("{corrupt json"))
        assertNull(parseVaultIntakeManifestItems("not a uri or json"))
    }
}
