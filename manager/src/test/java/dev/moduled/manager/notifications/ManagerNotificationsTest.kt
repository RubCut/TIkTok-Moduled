package dev.moduled.manager.notifications

import android.app.NotificationManager
import android.app.NotificationChannel
import android.app.job.JobScheduler
import android.content.Context
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.SettingsStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = TModulesApplication::class)
class ManagerNotificationsTest {
    private val app get() = RuntimeEnvironment.getApplication() as TModulesApplication

    @Test fun moduleAlertsArePersistentlyDeduplicatedAndDifferentModulesDoNotOverwriteEachOther() {
        assertTrue(ManagerNotifications.moduleUpdate(app, "one", "First", "2.0", 2))
        assertFalse(ManagerNotifications.moduleUpdate(app, "one", "First", "2.0", 2))
        assertFalse(ManagerNotifications.moduleUpdate(app, "one", "First", "1.0", 1))
        assertTrue(ManagerNotifications.moduleUpdate(app, "two", "Second", "2.0", 2))
        assertEquals(2, shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size)
        assertEquals(2L, app.getSharedPreferences("update-notifications", 0).getLong("module:one", 0))
        assertTrue(ManagerNotifications.moduleUpdate(app, "one", "First", "3.0", 3))
        assertEquals(2, shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size)
    }

    @Test fun blockedNotificationsDoNotConsumeAnUpdate() {
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(false)
        assertFalse(ManagerNotifications.moduleUpdate(app, "one", "First", "2.0", 2))
        assertFalse(app.getSharedPreferences("update-notifications", 0).contains("module:one"))
        shadowOf(manager).setNotificationsEnabled(true)
        assertTrue(ManagerNotifications.moduleUpdate(app, "one", "First", "2.0", 2))
    }

    @Test fun backgroundJobsArePersistedNetworkConstrainedAndRespectAllToggles() {
        UpdateCheckService.schedule(app, true)
        val jobs = app.getSystemService(JobScheduler::class.java).allPendingJobs
        assertEquals(2, jobs.size)
        val periodic = jobs.single { it.isPeriodic }
        assertTrue(periodic.isPersisted)
        assertEquals(6 * 60 * 60 * 1000L, periodic.intervalMillis)
        assertTrue(periodic.isRequireBatteryNotLow)
        app.settings().setBoolean(SettingsStore.KEY_AUTO_CHECK_UPDATES, false)
        app.settings().setBoolean(SettingsStore.KEY_NOTIFY_MODULE_UPDATES, false)
        app.settings().setBoolean(SettingsStore.KEY_NOTIFY_TIKTOK_UPDATES, true)
        UpdateCheckService.schedule(app, true)
        assertTrue(app.getSystemService(JobScheduler::class.java).allPendingJobs.isEmpty())
    }

    @Test fun legacyOriginalChannelIsRemovedAndExistingChannelsKeepTheirSettings() {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("original-tiktok-updates", "Original", NotificationManager.IMPORTANCE_DEFAULT))
        val before = manager.getNotificationChannel(ManagerNotifications.MODULES)
        ManagerNotifications.createChannels(app)
        assertNull(manager.getNotificationChannel("original-tiktok-updates"))
        assertEquals(setOf(ManagerNotifications.PROGRESS, ManagerNotifications.MODULES, ManagerNotifications.MANAGER),
            manager.notificationChannels.map { it.id }.toSet())
        assertEquals(before.importance, manager.getNotificationChannel(ManagerNotifications.MODULES).importance)
    }

    @Test fun progressContainsActualPercentageAndOpensPatcher() {
        val notification = ManagerNotifications.progress(app, "Patching APK", "Packing APK", 40)
        assertEquals(40, notification.extras.getInt("android.progress"))
        assertEquals(100, notification.extras.getInt("android.progressMax"))
        assertFalse(notification.extras.getBoolean("android.progressIndeterminate"))
        assertNotNull(notification.contentIntent)
        assertEquals("patcher", shadowOf(notification.contentIntent).savedIntent.getStringExtra(ManagerNotifications.EXTRA_DESTINATION))
    }
}
