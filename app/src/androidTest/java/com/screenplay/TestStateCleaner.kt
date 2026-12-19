/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import org.junit.runner.Description
import org.junit.runner.notification.RunListener
import java.io.File

/**
 * Clears what one test leaves behind in the app's process before the next starts, so every test is independent of run order:
 * - The import worker: a test that queues a book leaves it running, and it reads [Engines] when it runs, so it would make
 *   books through the next test's fakes, or race that test for the shelf and the OCR engine.
 * - [Library.pending]: it lives in memory, so a failed import row left by one test hides the empty shelf from the next.
 */
class TestStateCleaner : RunListener() {
    override fun testStarted(description: Description) {
        stopImportWorker()
        Library.pending.value.forEach { Library.finish(it.key) }
    }

    companion object {
        /**
         * Deletes every book and reloads the shelf. A worker stopped by the previous test can still be finishing a step, and its last
         * progress write could recreate a book's `meta.json` part-way through the delete. [Library.update] holds the [Library] lock while it
         * writes, so holding it here makes the wipe whole: a later update finds no book and writes nothing.
         */
        fun wipeBooks(ctx: Context) = synchronized(Library) {
            File(ctx.filesDir, "books").deleteRecursively()
            Library.refresh(ctx)
        }

        fun stopImportWorker() {
            val work = WorkManager.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
            work.cancelUniqueWork("import-queue").result.get()
            val deadline = System.currentTimeMillis() + 10_000
            while (work.getWorkInfosForUniqueWork("import-queue").get().any { !it.state.isFinished }) {
                check(System.currentTimeMillis() < deadline) { "the import worker did not stop" }
                Thread.sleep(50)
            }
        }
    }
}
