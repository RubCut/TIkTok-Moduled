package dev.moduled.manager.notifications

import android.app.NotificationManager
import android.content.Intent
import dev.moduled.manager.TModulesApplication
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = TModulesApplication::class)
class PatcherTaskServiceTest {
    private val app get() = RuntimeEnvironment.getApplication() as TModulesApplication

    @Test fun workStartsAfterForegroundNotificationAndCompletesWithoutInterruption() {
        var started = false
        var interrupted = false
        val id = PatcherTaskService.submit(app, "Patching", interrupted = { interrupted = true }) { started = true }
        assertFalse(started)
        val intent = shadowOf(app).nextStartedService
        val controller = Robolectric.buildService(PatcherTaskService::class.java, intent).create().startCommand(0, 1)
        assertTrue(started)
        assertEquals("Patching", shadowOf(app.getSystemService(NotificationManager::class.java))
            .getNotification(ManagerNotifications.TASK_ID).extras.getString("android.title"))
        PatcherTaskService.progress(id, "Packing", 45)
        assertEquals(45, shadowOf(app.getSystemService(NotificationManager::class.java))
            .getNotification(ManagerNotifications.TASK_ID).extras.getInt("android.progress"))
        PatcherTaskService.finish(id, "Ready")
        controller.destroy()
        assertFalse(interrupted)
        assertEquals("Ready", shadowOf(app.getSystemService(NotificationManager::class.java))
            .getNotification(ManagerNotifications.TASK_ID).extras.getCharSequence("android.text").toString())
    }

    @Test fun cancelledBeforeServiceStartsNeverLaunchesTheDownloadAndAllowsRetry() {
        var starts = 0
        val first = PatcherTaskService.submit(app, "Download", interrupted = { fail("Cancelled task must not be interrupted again") }) { starts++ }
        val firstIntent = shadowOf(app).nextStartedService
        PatcherTaskService.finish(first, "Cancelled", false)
        val second = PatcherTaskService.submit(app, "Retry", interrupted = { }) { starts++ }
        val secondIntent = shadowOf(app).nextStartedService
        val controller = Robolectric.buildService(PatcherTaskService::class.java, firstIntent).create().startCommand(0, 1)
        assertEquals(0, starts)
        controller.get().onStartCommand(secondIntent, 0, 2)
        assertEquals(1, starts)
        PatcherTaskService.finish(first, "Late result")
        PatcherTaskService.progress(second, "Downloading", 20)
        assertEquals(20, shadowOf(app.getSystemService(NotificationManager::class.java))
            .getNotification(ManagerNotifications.TASK_ID).extras.getInt("android.progress"))
        PatcherTaskService.finish(second, "Done", false)
        controller.destroy()
    }

    @Test fun notificationCancellationAndUnexpectedServiceDestructionReachTheOwner() {
        var cancelled = false
        var interrupted = false
        val id = PatcherTaskService.submit(app, "Download", interrupted = { interrupted = true }, cancel = { cancelled = true }) { }
        val controller = Robolectric.buildService(PatcherTaskService::class.java, shadowOf(app).nextStartedService)
            .create().startCommand(0, 1)
        controller.get().onStartCommand(Intent().setAction("cancel").putExtra("task", "stale"), 0, 2)
        assertFalse(cancelled)
        controller.get().onStartCommand(Intent().setAction("cancel").putExtra("task", id), 0, 3)
        assertTrue(cancelled)
        controller.destroy()
        assertTrue(interrupted)
    }
}
