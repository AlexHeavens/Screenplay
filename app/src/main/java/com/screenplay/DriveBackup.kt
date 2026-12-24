/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A file or folder in Drive. [md5] is null for a folder. */
data class RemoteFile(val id: String, val name: String, val md5: String?, val folder: Boolean)

/** The part of Google Drive the backup needs. [DriveRest] is the real one. */
interface DriveStore {
    /** The files and folders in [parent] that are not in the bin. */
    fun list(parent: String): List<RemoteFile>

    fun createFolder(parent: String, name: String): String

    /** Writes [source] as [name] in [parent], over the file [existingId] when there is one. */
    fun upload(parent: String, name: String, existingId: String?, source: File)

    fun download(id: String, target: File)
}

/**
 * The library in Drive: a "Screenplay" folder holding one folder per book, named by the book's id, with the same files the book
 * has on the phone, and `settings.json`. Unchanged files are not sent again. A book deleted on the phone stays in Drive.
 */
class DriveBackup(private val store: DriveStore) {
    /** Sends what changed in the finished books under [books], and [settings]. Returns how many files were sent. */
    fun backup(books: File, settings: JSONObject): Int {
        val root = rootFolder()
        val remoteRoot = store.list(root)
        var sent = 0
        for (dir in books.listFiles().orEmpty().filter { it.isDirectory && isFinished(it) }.sortedBy { it.name }) {
            val folder = remoteRoot.firstOrNull { it.folder && it.name == dir.name }?.id
            val remote = folder?.let { store.list(it) }.orEmpty().associateBy { it.name }
            val target = folder ?: store.createFolder(root, dir.name)
            // `meta.json` goes last: a book folder without it was never completely sent, and a restore passes it by.
            val files = dir.listFiles().orEmpty().filter { isBookFile(it.name) }.sortedBy { if (it.name == Files.META) 1 else 0 }
            for (file in files) sent += send(target, file, file.name, remote[file.name])
        }
        val saved = remoteRoot.firstOrNull { it.name == SETTINGS_FILE }
        // Merged over what Drive holds: a fresh phone, backing up before it restores, must not erase the saved settings.
        val merged = saved?.let { readSettings(it, books) } ?: JSONObject()
        for (key in settings.keys()) merged.put(key, settings.get(key))
        withScratch(books) { scratch ->
            scratch.writeText(sorted(merged).toString())
            sent += send(root, scratch, SETTINGS_FILE, saved)
        }
        return sent
    }

    private fun send(parent: String, file: File, name: String, remote: RemoteFile?): Int {
        if (remote?.md5 == md5(file)) return 0
        store.upload(parent, name, remote?.id, file)
        return 1
    }

    /** What a restore brought back: the number of books added, and the backed-up settings if there are any. */
    data class Restored(val books: Int, val settings: JSONObject?)

    /** Adds the books in Drive that [books] does not hold. A book already on the phone is left as it is. */
    fun restore(books: File): Restored {
        val remoteRoot = store.list(rootFolder())
        var added = 0
        for (folder in remoteRoot.filter { it.folder && bookId.matches(it.name) }) {
            val dest = File(books, folder.name)
            if (dest.exists()) continue
            val files = store.list(folder.id).filter { !it.folder && isBookFile(it.name) }
            val names = files.map { it.name }
            if (Files.META !in names || Files.TRANSCRIPT !in names) continue
            // Beside the books, so the finished folder moves into place in one rename.
            val part = File(books.parentFile, "restore-${folder.name}")
            try {
                part.deleteRecursively()
                part.mkdirs()
                for (file in files) store.download(file.id, File(part, file.name))
                books.mkdirs()
                if (!part.renameTo(dest)) throw IOException("Could not save a restored book")
                added++
            } finally {
                part.deleteRecursively()
            }
        }
        val settings = remoteRoot.firstOrNull { it.name == SETTINGS_FILE }?.let { readSettings(it, books) }
        return Restored(added, settings)
    }

    private fun readSettings(remote: RemoteFile, books: File) = withScratch(books) { scratch ->
        store.download(remote.id, scratch)
        JSONObject(scratch.readText())
    }

    private fun <T> withScratch(books: File, use: (File) -> T): T {
        val scratch = File.createTempFile("settings", ".json", books.parentFile)
        return try { use(scratch) } finally { scratch.delete() }
    }

    /** Keys in one order, so unchanged settings give an unchanged file. */
    private fun sorted(json: JSONObject) = JSONObject().also { out -> for (key in json.keys().asSequence().sorted()) out.put(key, json.get(key)) }

    private fun rootFolder(): String = store.list("root").firstOrNull { it.folder && it.name == ROOT_NAME }?.id ?: store.createFolder("root", ROOT_NAME)

    private fun isFinished(dir: File) = Library.readBook(dir)?.status == Status.READY

    companion object {
        const val ROOT_NAME = "Screenplay"
        const val SETTINGS_FILE = "settings.json"

        /** Book folders are named by the app; anything else in Drive is not a book, and must not become a path on the phone. */
        private val bookId = Regex("[A-Za-z0-9-]+")

        private fun isBookFile(name: String) = name in Backup.entries || Files.isSummaryAudio(name)

        fun md5(file: File): String {
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(64 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /** Preferences as JSON, each value with its type: JSON alone cannot tell an Int from a Long or a Float. */
        fun settingsJson(values: Map<String, Any?>): JSONObject {
            val json = JSONObject()
            for ((key, value) in values.toSortedMap()) {
                val typed = when (value) {
                    is Boolean -> JSONObject().put("type", "boolean").put("value", value)
                    is Int -> JSONObject().put("type", "int").put("value", value)
                    is Long -> JSONObject().put("type", "long").put("value", value)
                    is Float -> JSONObject().put("type", "float").put("value", value.toDouble())
                    is String -> JSONObject().put("type", "string").put("value", value)
                    is Set<*> -> JSONObject().put("type", "strings").put("value", JSONArray(value.map { it.toString() }.sorted()))
                    else -> null
                }
                typed?.let { json.put(key, it) }
            }
            return json
        }

        fun settingsValues(json: JSONObject): Map<String, Any> = json.keys().asSequence().mapNotNull { key ->
            val typed = json.getJSONObject(key)
            val value: Any? = when (typed.getString("type")) {
                "boolean" -> typed.getBoolean("value")
                "int" -> typed.getInt("value")
                "long" -> typed.getLong("value")
                "float" -> typed.getDouble("value").toFloat()
                "string" -> typed.getString("value")
                "strings" -> typed.getJSONArray("value").let { a -> List(a.length()) { a.getString(it) }.toSet() }
                else -> null // A newer app's type.
            }
            value?.let { key to it }
        }.toMap()
    }
}
