/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.screenplay

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Signing in with Google, the daily backup, and the "Back up now" and "Restore" runs. */
object DriveSync {
    /** Only the files this app made: it cannot see the rest of the user's Drive. */
    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file"))).build()
    private const val DAILY = "drive-backup-daily"
    private const val NOW = "drive-backup-now"
    private const val RESTORE = "restore"
    private const val PREFS = "drive" // Not "settings": whether this phone is connected is not something to back up.

    private val status = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = status

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun connected(ctx: Context) = prefs(ctx).getBoolean("connected", false)

    fun lastMessage(ctx: Context): String? = prefs(ctx).getString("message", null)

    fun report(ctx: Context, text: String) {
        prefs(ctx).edit { putString("message", text) }
        status.value = text
    }

    /** Asks Google for access. [result] may need a screen shown first ([AuthorizationResult.hasResolution]). */
    fun authorize(activity: Activity, result: (AuthorizationResult) -> Unit) {
        Identity.getAuthorizationClient(activity).authorize(request)
            .addOnSuccessListener(result)
            .addOnFailureListener { report(activity, "Could not sign in: ${it.message}") }
    }

    /** Turns the daily backup on, once access is granted, and backs up straight away. */
    fun connect(ctx: Context) {
        prefs(ctx).edit { putBoolean("connected", true) }
        val daily = PeriodicWorkRequestBuilder<DriveWorker>(1, java.util.concurrent.TimeUnit.DAYS)
            .setConstraints(Constraints(requiredNetworkType = NetworkType.UNMETERED)).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.KEEP, daily)
        run(ctx, restore = false)
    }

    fun disconnect(ctx: Context) {
        WorkManager.getInstance(ctx).cancelUniqueWork(DAILY)
        WorkManager.getInstance(ctx).cancelUniqueWork(NOW)
        prefs(ctx).edit { clear() }
        status.value = null
    }

    fun run(ctx: Context, restore: Boolean) {
        report(ctx, if (restore) "Waiting to restore…" else "Waiting to back up…")
        val work = OneTimeWorkRequestBuilder<DriveWorker>().setInputData(workDataOf(RESTORE to restore))
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, work)
    }

    /** A token for Drive, without showing anything: fails when the user has to sign in again. */
    private fun token(ctx: Context): String {
        val result = Tasks.await(Identity.getAuthorizationClient(ctx).authorize(request))
        if (result.hasResolution()) throw IOException("Sign in to Google Drive again in the settings")
        return result.accessToken ?: throw IOException("Google gave no access token")
    }

    class DriveWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
        override suspend fun doWork(): Result = runs.withLock {
            val ctx = applicationContext
            val restore = inputData.getBoolean(RESTORE, false)
            try {
                // Android refuses this from the background; the run then goes on as ordinary work.
                try { setForeground(notice(ctx)) } catch (_: IllegalStateException) {}
                report(ctx, if (restore) "Restoring…" else "Backing up…")
                val done = withContext(Dispatchers.IO) { if (restore) restore(ctx) else backup(ctx) }
                report(ctx, "$done ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM HH:mm"))}")
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(ctx, "${if (restore) "Restore" else "Backup"} failed: ${e.message ?: e.javaClass.simpleName}")
                Result.failure()
            }
        }

        private fun drive(ctx: Context) = DriveBackup(
            DriveRest({ token(ctx) }, { Tasks.await(Identity.getAuthorizationClient(ctx).clearToken(ClearTokenRequest.builder().setToken(it).build())) }),
        )

        private fun books(ctx: Context) = File(ctx.filesDir, "books")

        private fun settings(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

        private fun backup(ctx: Context): String {
            val sent = drive(ctx).backup(books(ctx).also { it.mkdirs() }, DriveBackup.settingsJson(settings(ctx).all))
            return "Backed up ($sent files changed)"
        }

        private fun restore(ctx: Context): String {
            val restored = drive(ctx).restore(books(ctx))
            restored.settings?.let { saved ->
                settings(ctx).edit {
                    for ((key, value) in DriveBackup.settingsValues(saved)) when (value) {
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is String -> putString(key, value)
                        is Set<*> -> putStringSet(key, value.map { it.toString() }.toSet())
                    }
                }
            }
            Library.refresh(ctx)
            return "Restored ${restored.books} books"
        }

        private fun notice(ctx: Context): ForegroundInfo {
            val channel = "drive"
            ctx.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(channel, "Drive backup", NotificationManager.IMPORTANCE_LOW))
            val notification = NotificationCompat.Builder(ctx, channel).setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("Google Drive backup").setOngoing(true).build()
            val id = 2 // The import's notification is 1.
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(id, notification)
        }
    }

    /** One run at a time: two would each make their own folders in Drive. */
    private val runs = Mutex()
}

/** The settings panel's Drive part: connect, back up now, restore, disconnect, and how the last run went. */
@Composable
fun DriveSection() {
    val ctx = LocalContext.current
    var connected by remember { mutableStateOf(DriveSync.connected(ctx)) }
    val live by DriveSync.message.collectAsState()
    fun connect() { DriveSync.connect(ctx); connected = true }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) connect() else DriveSync.report(ctx, "Google sign-in was not completed")
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Google Drive backup", Modifier.padding(horizontal = 8.dp))
        Text(
            "Books, notes, highlights and settings go to a \"Screenplay\" folder in your Drive, daily on Wi-Fi.",
            Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (connected) {
                OutlinedButton({ DriveSync.run(ctx, restore = false) }, Modifier.testTag("drive-backup")) { Text("Back up now") }
                OutlinedButton({ DriveSync.run(ctx, restore = true) }, Modifier.testTag("drive-restore")) { Text("Restore") }
                OutlinedButton({ DriveSync.disconnect(ctx); connected = false }, Modifier.testTag("drive-disconnect")) { Text("Disconnect") }
            } else {
                OutlinedButton({
                    (ctx.activity())?.let { activity ->
                        DriveSync.authorize(activity) { result ->
                            val screen = result.pendingIntent
                            if (result.hasResolution() && screen != null) consent.launch(IntentSenderRequest.Builder(screen.intentSender).build()) else connect()
                        }
                    }
                }, Modifier.testTag("drive-connect")) { Text("Sign in with Google") }
            }
        }
        (live ?: DriveSync.lastMessage(ctx))?.let { Text(it, Modifier.padding(horizontal = 8.dp).testTag("drive-status"), style = MaterialTheme.typography.bodySmall) }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.activity()
    else -> null
}
