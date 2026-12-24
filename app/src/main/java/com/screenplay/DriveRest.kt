/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

private const val API = "https://www.googleapis.com"
private const val FOLDER_TYPE = "application/vnd.google-apps.folder"
private const val TIMEOUT_MS = 60_000
private const val UNAUTHORIZED = 401

/**
 * Drive's REST API over the platform's HTTP client. [token] gives an access token for each request; [expired] drops a token Drive
 * refused, and the request is then tried once more. [base] is a parameter so a test can stand in for Drive.
 */
class DriveRest(private val token: () -> String, private val expired: (String) -> Unit, private val base: String = API) : DriveStore {
    override fun list(parent: String): List<RemoteFile> {
        val files = ArrayList<RemoteFile>()
        var page: String? = null
        do {
            val query = "q=${encode("'$parent' in parents and trashed = false")}&pageSize=1000&fields=${encode("nextPageToken,files(id,name,md5Checksum,mimeType)")}" +
                (page?.let { "&pageToken=${encode(it)}" } ?: "")
            val json = request("GET", "$base/drive/v3/files?$query") { JSONObject(it.inputStream.reader().readText()) }
            val found = json.optJSONArray("files") ?: JSONArray()
            for (i in 0 until found.length()) {
                val f = found.getJSONObject(i)
                files += RemoteFile(f.getString("id"), f.getString("name"), if (f.has("md5Checksum")) f.getString("md5Checksum") else null, f.optString("mimeType") == FOLDER_TYPE)
            }
            page = if (json.has("nextPageToken")) json.getString("nextPageToken") else null
        } while (page != null)
        return files
    }

    override fun createFolder(parent: String, name: String): String {
        val body = JSONObject().put("name", name).put("mimeType", FOLDER_TYPE).put("parents", JSONArray().put(parent))
        return request("POST", "$base/drive/v3/files?fields=id", json = body) { JSONObject(it.inputStream.reader().readText()).getString("id") }
    }

    /** A resumable upload, which Drive needs for large files: one request opens it, a second sends the bytes. */
    override fun upload(parent: String, name: String, existingId: String?, source: File) {
        val metadata = if (existingId == null) JSONObject().put("name", name).put("parents", JSONArray().put(parent)) else JSONObject()
        val target = if (existingId == null) "$base/upload/drive/v3/files?uploadType=resumable" else "$base/upload/drive/v3/files/$existingId?uploadType=resumable"
        // The platform client has no PATCH everywhere; Google's APIs take the override header.
        val override = if (existingId == null) null else "PATCH"
        val session = request("POST", target, json = metadata, override = override) { it.getHeaderField("Location") ?: throw IOException("Drive gave no upload address") }
        request("PUT", session, file = source) { it.inputStream.readBytes() }
    }

    override fun download(id: String, target: File) {
        request("GET", "$base/drive/v3/files/$id?alt=media") { connection ->
            connection.inputStream.use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    private fun <T> request(method: String, url: String, json: JSONObject? = null, file: File? = null, override: String? = null, read: (HttpURLConnection) -> T): T {
        var retried = false
        while (true) {
            val used = token()
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.setRequestProperty("Authorization", "Bearer $used")
                override?.let { connection.setRequestProperty("X-HTTP-Method-Override", it) }
                if (json != null) {
                    val bytes = json.toString().toByteArray()
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                } else if (file != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/octet-stream")
                    connection.setFixedLengthStreamingMode(file.length())
                    connection.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
                }
                val code = connection.responseCode
                if (code == UNAUTHORIZED && !retried) {
                    retried = true
                    expired(used)
                    continue
                }
                if (code !in 200..299) throw IOException("Drive answered $code: ${connection.errorStream?.reader()?.readText()?.take(300).orEmpty()}")
                return read(connection)
            } finally {
                connection.disconnect()
            }
        }
    }
}
