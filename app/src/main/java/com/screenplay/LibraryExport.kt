/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Writes the whole library's backup zip to the file the user chose, as work that goes on when the app is left. */
object LibraryExport {
    private const val WORK = "library-export"
    private const val URI = "uri"
    private const val PERCENT = "percent"
    private const val ERROR = "error"
    private const val CHANNEL = "export"
    private const val PROGRESS_ID = 3 // The import's notification is 1, the Drive backup's 2.
    private const val DONE_ID = 4 // Its own id: the progress notification goes when the work ends.

    fun run(ctx: Context, to: Uri) {
        // Keeps the grant if the process restarts mid-export. A provider that offers none still works while the app lives.
        try { ctx.contentResolver.takePersistableUriPermission(to, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: SecurityException) {}
        val work = OneTimeWorkRequestBuilder<ExportWorker>().setInputData(workDataOf(URI to to.toString())).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, work)
    }

    private fun notification(ctx: Context, title: String, percent: Int?, text: String? = null): Notification {
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Backup export", NotificationManager.IMPORTANCE_LOW))
        val builder = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title).setContentText(text).setOnlyAlertOnce(true)
        // Shown at once: Android otherwise holds a foreground service's notice back for up to ten seconds.
        if (percent != null) builder.setProgress(100, percent, false).setOngoing(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    class ExportWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
        private val notifications = context.getSystemService(NotificationManager::class.java)

        override suspend fun doWork(): Result {
            val ctx = applicationContext
            val to = Uri.parse(inputData.getString(URI))
            return try {
                // Android refuses this from the background; the run then goes on as ordinary work.
                try { setForeground(foreground(ctx)) } catch (_: IllegalStateException) {}
                withContext(Dispatchers.IO) { write(ctx, to) }
                notifications.notify(DONE_ID, notification(ctx, "Backup saved", null))
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Half a zip would pass for a backup. Not every provider can delete.
                runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, to) }
                val reason = e.message ?: e.javaClass.simpleName
                notifications.notify(DONE_ID, notification(ctx, "Could not export the backup", null, reason))
                Result.failure(workDataOf(ERROR to reason))
            } finally {
                notifications.cancel(PROGRESS_ID)
                runCatching { ctx.contentResolver.releasePersistableUriPermission(to, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            }
        }

        private fun write(ctx: Context, to: Uri) {
            Library.refresh(ctx) // The work may start in a fresh process.
            val out = ctx.contentResolver.openOutputStream(to, "wt") ?: throw IOException("Could not open the chosen file")
            var shown = 0
            out.use {
                Backup.zipLibrary(ctx, it) { percent ->
                    if (isStopped) throw CancellationException()
                    if (percent != shown) {
                        shown = percent
                        setProgressAsync(workDataOf(PERCENT to percent))
                        notifications.notify(PROGRESS_ID, notification(ctx, "Exporting backup", percent))
                    }
                }
            }
        }

        private fun foreground(ctx: Context): ForegroundInfo {
            val notification = notification(ctx, "Exporting backup", 0)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(PROGRESS_ID, notification)
        }
    }

    /** The settings panel's export button, and how the last export went. */
    @Composable
    fun Section() {
        val ctx = LocalContext.current
        val askNotifications = rememberNotificationAsk()
        val works by remember { WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow(WORK) }.collectAsState(emptyList())
        val work = works.firstOrNull()
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { to ->
            if (to == null) return@rememberLauncherForActivityResult
            run(ctx, to)
            askNotifications()
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            OutlinedButton({ picker.launch("Screenplay library.zip") }, Modifier.testTag("export-backup"), enabled = work?.state?.isFinished != false) {
                Text("Export backup", maxLines = 1)
            }
            val status = when (work?.state) {
                null, WorkInfo.State.CANCELLED -> null
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "Waiting to export…"
                WorkInfo.State.RUNNING -> "Exporting: ${work.progress.getInt(PERCENT, 0)}%"
                WorkInfo.State.SUCCEEDED -> "Backup saved"
                WorkInfo.State.FAILED -> "Could not export the backup: ${work.outputData.getString(ERROR)}"
            }
            if (work?.state == WorkInfo.State.RUNNING) {
                LinearProgressIndicator({ work.progress.getInt(PERCENT, 0) / 100f }, Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("export-progress"))
            }
            status?.let { Text(it, Modifier.padding(horizontal = 8.dp).testTag("export-status"), style = MaterialTheme.typography.bodySmall) }
        }
    }
}
