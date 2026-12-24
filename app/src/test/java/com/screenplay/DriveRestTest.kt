/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress

class DriveRestTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun aRefusedTokenIsDroppedAndTheUploadStillArrives() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        var received = ""
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val refused = exchange.requestHeaders.getFirst("Authorization") == "Bearer old"
            if (!refused && exchange.requestMethod == "POST") exchange.responseHeaders.add("Location", "$base/session")
            if (exchange.requestMethod == "PUT") received = body
            exchange.sendResponseHeaders(if (refused) 401 else 200, -1)
            exchange.close()
        }
        server.start()
        try {
            var token = "old"
            val dropped = ArrayList<String>()
            val drive = DriveRest({ token }, { dropped += it; token = "new" }, base)
            drive.upload("root", "notes.json", null, folder.newFile().apply { writeText("[1]") })
            assertEquals("[1]", received)
            assertEquals(listOf("old"), dropped)
        } finally {
            server.stop(0)
        }
    }
}
