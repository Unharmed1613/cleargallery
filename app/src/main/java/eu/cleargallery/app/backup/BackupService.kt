package eu.cleargallery.app.backup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import eu.cleargallery.app.ClearGalleryApp
import eu.cleargallery.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val CHANNEL = "backup"
private const val RUNNING = 1
private const val ENDED = 2

/** Longer than Android lets such a service run. */
private const val LONGEST_MS = 7 * 60 * 60_000L

/** Shows a running backup and keeps the phone at it, also while the app is out of sight. The work itself is in [BackupRunner]. */
class BackupService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runner get() = (application as ClearGalleryApp).backups
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private lateinit var awake: PowerManager.WakeLock
    private var following = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL, getString(R.string.backup_channel), NotificationManager.IMPORTANCE_LOW)
        notifications.createNotificationChannel(channel)
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cleargallery:backup")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android demands it even if there is nothing left to do.
        startForeground(RUNNING, running(runner.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        notifications.cancel(ENDED)
        if (!awake.isHeld) awake.acquire(LONGEST_MS)
        if (!following) follow()
        return START_NOT_STICKY
    }

    private fun follow() {
        following = true
        scope.launch {
            // Not for each step: Android drops notifications that come too fast.
            runner.state.map { it to percent(it) }.distinctUntilChanged { a, b ->
                a.first is BackupState.Running && b.first is BackupState.Running && a.second == b.second
            }.collect { (state, _) ->
                if (state is BackupState.Running) {
                    notifications.notify(RUNNING, running(state))
                } else {
                    end(state)
                }
            }
        }
    }

    private fun percent(state: BackupState): Int? =
        (state as? BackupState.Running)?.progress?.fraction?.let { (it * 100).toInt() }

    private fun builder(): Notification.Builder {
        val open = Intent(this, BackupActivity::class.java)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
    }

    private fun running(state: BackupState): Notification {
        val percent = percent(state)
        val restores = (state as? BackupState.Running)?.task?.restores == true
        return builder()
            .setContentTitle(getString(if (restores) R.string.restore_running else R.string.backup_running))
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun end(state: BackupState) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        val title = when (state) {
            is BackupState.Done -> if (state.success.task.restores) R.string.restore_done else R.string.backup_done
            is BackupState.Failed -> if (state.task.restores) R.string.restore_failed else R.string.backup_failed
            else -> null
        }
        if (title != null && !runner.watched) {
            notifications.notify(ENDED, builder().setContentTitle(getString(title)).setAutoCancel(true).build())
        }
        stopSelf()
    }

    /** Android 15 and later allow six hours a day. The next run goes on from there. */
    override fun onTimeout(startId: Int, fgsType: Int) = runner.stop()

    override fun onDestroy() {
        scope.cancel()
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }
}
