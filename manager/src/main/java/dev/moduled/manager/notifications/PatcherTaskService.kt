package dev.moduled.manager.notifications

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.moduled.manager.R
import java.util.UUID

/** Owns the lifetime of a single user-started operation; never restarts a half-written task. */
class PatcherTaskService : Service() {
    data class Task(val id: String, val title: String, val start: () -> Unit, val interrupted: () -> Unit,
                    val cancel: (() -> Unit)?)

    companion object {
        private const val CANCEL = "cancel"
        private val pending = mutableMapOf<String, Task>()
        private var running: PatcherTaskService? = null
        private val cancelledBeforeStart = mutableSetOf<String>()

        /** Called on the main thread. Work begins only after startForeground succeeds. */
        fun submit(context: Context, title: String, interrupted: () -> Unit, cancel: (() -> Unit)? = null,
                   start: () -> Unit): String {
            check(pending.keys.none { it !in cancelledBeforeStart } && running?.task == null) { "A patcher operation is already running" }
            val id = UUID.randomUUID().toString()
            pending[id] = Task(id, title, start, interrupted, cancel)
            try {
                ContextCompat.startForegroundService(context, Intent(context, PatcherTaskService::class.java).putExtra("task", id))
            } catch (error: RuntimeException) {
                pending.remove(id)
                throw error
            }
            return id
        }

        fun progress(id: String?, stage: String, percent: Int? = null) {
            val service = running ?: return
            val task = service.task?.takeIf { it.id == id } ?: return
            val now = android.os.SystemClock.elapsedRealtime()
            if (stage == service.lastStage && now - service.lastProgress < 400 && percent != 100) return
            service.lastStage = stage
            service.lastProgress = now
            val notification = ManagerNotifications.progress(service, task.title, stage, percent, service.cancelIntent(task))
            service.getSystemService(android.app.NotificationManager::class.java).notify(ManagerNotifications.TASK_ID, notification)
        }

        fun finish(id: String?, message: String, notify: Boolean = true) {
            if (id != null && pending.containsKey(id)) {
                cancelledBeforeStart += id
                return
            }
            val service = running ?: return
            val task = service.task?.takeIf { it.id == id } ?: return
            service.task = null
            service.stopForeground(STOP_FOREGROUND_REMOVE)
            if (notify) ManagerNotifications.completed(service, task.title, message)
            service.stopSelf()
        }
    }

    private var task: Task? = null
    private var lastProgress = 0L
    private var lastStage = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            task?.takeIf { it.id == intent.getStringExtra("task") }?.cancel?.invoke()
            return START_NOT_STICKY
        }
        val candidate = pending.remove(intent?.getStringExtra("task"))
        if (candidate == null) { if (task == null) stopSelf(); return START_NOT_STICKY }
        task = candidate
        running = this
        try {
            ServiceCompat.startForeground(this, ManagerNotifications.TASK_ID,
                ManagerNotifications.progress(this, candidate.title, getString(R.string.patcher_task_preparing), null, cancelIntent(candidate)),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
            if (cancelledBeforeStart.remove(candidate.id)) {
                task = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            candidate.start()
        } catch (_: RuntimeException) {
            val interrupted = task
            task = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            interrupted?.interrupted?.invoke()
        }
        return START_NOT_STICKY
    }

    private fun cancelIntent(task: Task): PendingIntent? = if (task.cancel == null) null else PendingIntent.getService(
        this, 4100, Intent(this, PatcherTaskService::class.java).setAction(CANCEL).putExtra("task", task.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    override fun onTimeout(startId: Int, fgsType: Int) {
        val interrupted = task
        task = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        interrupted?.interrupted?.invoke()
    }

    override fun onDestroy() {
        if (running === this) running = null
        val interrupted = task
        task = null
        interrupted?.interrupted?.invoke()
        super.onDestroy()
    }
}
