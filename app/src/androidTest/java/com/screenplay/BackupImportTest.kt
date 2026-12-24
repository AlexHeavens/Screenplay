/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.core.content.FileProvider
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Backs a seeded book up with the real zipper and imports it through the shelf's "Import" button; only the system file picker is faked. */
@RunWith(AndroidJUnit4::class)
class BackupImportTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private val audio = ByteArray(2048) { (it * 7).toByte() }

    @Before
    fun seededBook() {
        TestStateCleaner.wipeBooks(ctx)
        WorkManager.getInstance(ctx).pruneWork().result.get() // An earlier export's "Backup saved" would pass for this one's.
        Fixtures.seedBook(
            ctx, "seed0001", "Seeded",
            listOf(Segment(0, 1500, "First sentence."), Segment(1500, 3000, "Second sentence.")),
            audio, author = "Ada Author", contents = listOf("One", "Two"),
        )
        Library.saveNotes(ctx, "seed0001", listOf(Note("n1", 1200, "remember this")))
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun close() {
        scenario?.close()
        // A refused backup leaves a failed row in the process-wide pending list; later test classes would find the shelf still importing.
        for (p in Library.pending.value) Library.finish(p.key)
    }

    private fun pick(uri: android.net.Uri?) {
        Intents.init()
        try {
            val result = Instrumentation.ActivityResult(Activity.RESULT_OK, uri?.let { Intent().setData(it) })
            Intents.intending(hasAction(Intent.ACTION_OPEN_DOCUMENT)).respondWith(result)
            compose.onNodeWithTag("import").assertTextEquals("Import")
            compose.onNodeWithTag("import").performClick()
            compose.waitUntil(30_000) { Intents.getIntents().any { it.action == Intent.ACTION_OPEN_DOCUMENT } }
            val asked = Intents.getIntents().first { it.action == Intent.ACTION_OPEN_DOCUMENT }.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toList()
            assertTrue(asked.toString(), listOf("application/pdf", "application/epub+zip", "application/zip").all { it in asked })
        } finally {
            Intents.release()
        }
    }

    private fun waitForText(text: String) =
        compose.waitUntil(30_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Smoke @Test
    fun importsABackupAsANewBookWithTranscriptNotesAndDetails() {
        pick(Backup.zip(ctx, "seed0001", "Seeded"))
        // The snackbar, not the shelf's "Imported" section header, which is there from the start.
        compose.waitUntil(30_000) { Library.books.value.size == 2 }

        val books = Library.books.value
        assertEquals(2, books.size)
        val copy = books.single { it.id != "seed0001" }
        assertEquals("Seeded", copy.title)
        assertEquals("Ada Author", copy.author)
        assertEquals(Status.READY, copy.status)
        assertEquals(listOf("One", "Two"), copy.contents)
        assertEquals(Library.segments(ctx, "seed0001"), Library.segments(ctx, copy.id))
        assertEquals(listOf(Note("n1", 1200, "remember this")), Library.notes(ctx, copy.id))
        assertArrayEquals(audio, File(Library.dir(ctx, copy.id), Files.AUDIO).readBytes())
        assertEquals("the original stays untouched", 2, Library.segments(ctx, "seed0001").size)
    }

    @Smoke @Test
    fun refusesAZipThatIsNotABackupAndSaysSo() {
        val bogus = File(ctx.cacheDir, "backup/bogus.zip").apply { parentFile!!.mkdirs() }
        java.util.zip.ZipOutputStream(bogus.outputStream()).use { it.putNextEntry(java.util.zip.ZipEntry("readme.txt")); it.write(1); it.closeEntry() }
        pick(FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", bogus))
        waitForText("Not an audiobook backup")
        assertEquals(1, Library.books.value.size)
    }

    @Smoke @Test
    fun exportsTheWholeLibraryFromTheSettingsAndImportsItBack() {
        pick(Backup.zip(ctx, "seed0001", "Seeded"))
        compose.waitUntil(30_000) { Library.books.value.size == 2 }
        assertEquals(2, Library.books.value.size)

        val saved = File(ctx.cacheDir, "backup/saved.zip").apply { parentFile!!.mkdirs(); delete() }
        val target = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", saved)
        exportTo(target)
        waitForText("Backup saved")
        val entryNames = ArrayList<String>()
        ctx.contentResolver.openInputStream(target)!!.use { input ->
            java.util.zip.ZipInputStream(input).use { z -> generateSequence { z.nextEntry }.forEach { entryNames += it.name } }
        }
        assertEquals("one backup per book", 2, entryNames.size)
        assertEquals(listOf(true, true), entryNames.map { it.endsWith(".zip") })

        scenario!!.recreate() // Closes the settings sheet, which covers the shelf.
        pick(target)
        compose.waitUntil(30_000) { Library.books.value.size == 4 }
        assertEquals(4, Library.books.value.count { it.title == "Seeded" })
    }

    @Smoke @Test
    fun saysWhyAnExportCouldNotBeWritten() {
        exportTo(android.net.Uri.parse("content://${ctx.packageName}.nowhere/backup.zip"))
        waitForText("Could not export the backup")
    }

    /** Presses Export backup in the settings and answers the "Save to" picker with [target]. */
    private fun exportTo(target: android.net.Uri) {
        Intents.init()
        try {
            Intents.intending(hasAction(Intent.ACTION_CREATE_DOCUMENT)).respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(target)))
            compose.onNodeWithTag("settings").performClick()
            // The panel is taller than the sheet's first height: the export button is at its foot.
            compose.onNodeWithTag("settings-panel").performTouchInput { swipeUp() }
            compose.onNodeWithTag("export-backup").performScrollTo().performClick()
            compose.waitUntil(30_000) { Intents.getIntents().any { it.action == Intent.ACTION_CREATE_DOCUMENT } }
        } finally {
            Intents.release()
        }
    }
}
