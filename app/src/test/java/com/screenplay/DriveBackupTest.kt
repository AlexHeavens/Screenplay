/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DriveBackupTest {
    @get:Rule val folder = TemporaryFolder()

    /** Drive in memory: each entry's parent, name and bytes (null for a folder). */
    private class MemoryDrive : DriveStore {
        private class Entry(val parent: String, val name: String, var bytes: ByteArray?)
        private val entries = LinkedHashMap<String, Entry>()

        override fun list(parent: String) = entries.filterValues { it.parent == parent }.map { (id, e) ->
            val md5 = e.bytes?.let { bytes -> java.security.MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) } }
            RemoteFile(id, e.name, md5, e.bytes == null)
        }

        override fun createFolder(parent: String, name: String) = "id${entries.size}".also { entries[it] = Entry(parent, name, null) }

        override fun upload(parent: String, name: String, existingId: String?, source: File) {
            if (existingId == null) entries["id${entries.size}"] = Entry(parent, name, source.readBytes()) else entries.getValue(existingId).bytes = source.readBytes()
        }

        override fun download(id: String, target: File) = target.writeBytes(entries.getValue(id).bytes!!)
    }

    private fun book(books: File, id: String, status: Status): File = File(books, id).apply {
        mkdirs()
        File(this, Files.META).writeText("""{"title":"Book $id","status":"${status.name}"}""")
        File(this, Files.TRANSCRIPT).writeText("[]")
        File(this, Files.HIGHLIGHTS).writeText("[]")
    }

    private val noSettings = DriveBackup.settingsJson(emptyMap())

    @Test
    fun aSecondBackupSendsOnlyWhatChanged() {
        val books = folder.newFolder("books")
        val done = book(books, "aaaa", Status.READY)
        val drive = DriveBackup(MemoryDrive())
        val bookFilesAndSettings = 4
        assertEquals(bookFilesAndSettings, drive.backup(books, noSettings))
        assertEquals(0, drive.backup(books, noSettings))
        File(done, Files.HIGHLIGHTS).writeText("[1]")
        assertEquals(1, drive.backup(books, noSettings))
    }

    @Test
    fun aRestoreBringsBackFinishedBooksAndLeavesBooksOnThePhoneAlone() {
        val books = folder.newFolder("old", "books")
        book(books, "aaaa", Status.READY)
        book(books, "bbbb", Status.READY)
        book(books, "cccc", Status.SPEAKING)
        val store = MemoryDrive()
        DriveBackup(store).backup(books, DriveBackup.settingsJson(mapOf("speed" to 1.5f, "spell" to true)))

        val phone = folder.newFolder("new", "books")
        val kept = File(book(phone, "bbbb", Status.READY), Files.HIGHLIGHTS).apply { writeText("[2]") }
        val restored = DriveBackup(store).restore(phone)

        assertEquals(1, restored.books)
        assertEquals("[]", File(phone, "aaaa/${Files.TRANSCRIPT}").readText())
        assertEquals("[2]", kept.readText())
        assertFalse(File(phone, "cccc").exists())
        assertEquals(mapOf("speed" to 1.5f, "spell" to true), DriveBackup.settingsValues(restored.settings!!))
    }

    @Test
    fun aFreshPhonesBackupKeepsTheSavedSettings() {
        val store = MemoryDrive()
        DriveBackup(store).backup(folder.newFolder("old", "books"), DriveBackup.settingsJson(mapOf("speed" to 1.5f)))
        val fresh = folder.newFolder("new", "books")
        DriveBackup(store).backup(fresh, noSettings)
        assertEquals(mapOf("speed" to 1.5f), DriveBackup.settingsValues(DriveBackup(store).restore(fresh).settings!!))
    }

    @Test
    fun namesFromDriveNeverBecomePathsOutsideTheBooks() {
        val store = MemoryDrive()
        val root = store.createFolder("root", DriveBackup.ROOT_NAME)
        val payload = folder.newFile("payload").apply { writeText("{}") }
        val hostile = store.createFolder(root, "../escape")
        val plain = store.createFolder(root, "dddd")
        for (parent in listOf(hostile, plain)) for (name in listOf(Files.META, Files.TRANSCRIPT, "../escape.txt")) store.upload(parent, name, null, payload)

        val phone = folder.newFolder("phone", "books")
        assertEquals(1, DriveBackup(store).restore(phone).books)
        assertEquals(listOf(Files.META, Files.TRANSCRIPT).sorted(), File(phone, "dddd").list()!!.sorted())
        assertEquals(listOf("books"), phone.parentFile!!.list()!!.toList())
    }
}
