/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import org.junit.Assert.assertEquals
import org.junit.Test

class StartingTryTest {
    @Test
    fun aTryThatStartsShowsNoBytesYet() {
        assertEquals(mapOf("a" to DownloadProgress(0, -1, 2)), QueueDownload.startingTry(emptyMap(), "a", 2))
    }

    @Test
    fun aSecondCallerAtTheSameBookKeepsTheBytesTheFirstHasShown() {
        val shown = mapOf("a" to DownloadProgress(2_000_000, 4_000_000))
        assertEquals(shown, QueueDownload.startingTry(shown, "a", 1))
    }

    @Test
    fun aRetryReplacesTheEntryOfTheTryThatFailedBeforeAnyByteCame() {
        val before = mapOf("a" to DownloadProgress(0, -1, 1), "b" to DownloadProgress(5, 10))
        assertEquals(mapOf("a" to DownloadProgress(0, -1, 2), "b" to DownloadProgress(5, 10)), QueueDownload.startingTry(before, "a", 2))
    }
}
