package dev.moduled.manager.notifications

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import dev.moduled.manager.AppExecutors
import dev.moduled.manager.TModulesApplication
import java.util.concurrent.atomic.AtomicBoolean

/** System-managed periodic checks survive reboot. They never download or install executable code. */
class UpdateCheckService : JobService() {
    companion object {
        private const val PERIODIC_JOB = 0x544D01
        private const val ENTRY_JOB = 0x544D02
        private const val INTERVAL = 6L * 60 * 60 * 1000

        @JvmStatic fun schedule(context: Context, onEntry: Boolean = false) {
            val app = context.applicationContext as TModulesApplication
            val settings = app.settings()
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!settings.autoCheckUpdates() && !settings.notifyModuleUpdates() && !settings.notifyTikTokUpdates()) {
                scheduler.cancel(PERIODIC_JOB)
                scheduler.cancel(ENTRY_JOB)
                return
            }
            val component = ComponentName(context, UpdateCheckService::class.java)
            if (scheduler.getPendingJob(PERIODIC_JOB) == null) {
                scheduler.schedule(JobInfo.Builder(PERIODIC_JOB, component)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true)
                    .setPeriodic(INTERVAL, 60 * 60 * 1000).setPersisted(true).build())
            }
            val preferences = context.getSharedPreferences("background-update-checks", MODE_PRIVATE)
            val elapsed = System.currentTimeMillis() - preferences.getLong("lastAttempt", 0)
            if (onEntry && (elapsed < 0 || elapsed >= INTERVAL) && scheduler.getPendingJob(ENTRY_JOB) == null) {
                scheduler.schedule(JobInfo.Builder(ENTRY_JOB, component).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setBackoffCriteria(30 * 60 * 1000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
            }
        }
    }

    private val operations = mutableMapOf<Int, AtomicBoolean>()

    override fun onStartJob(params: JobParameters): Boolean {
        val token = AtomicBoolean(false)
        operations[params.jobId] = token
        getSharedPreferences("background-update-checks", MODE_PRIVATE).edit()
            .putLong("lastAttempt", System.currentTimeMillis()).apply()
        AppExecutors.get().background {
            val retry = try {
                UpdateChecks(application as TModulesApplication).run(token)
            } catch (_: Exception) { true }
            AppExecutors.get().main {
                if (operations[params.jobId] === token) {
                    operations.remove(params.jobId)
                    jobFinished(params, retry && !token.get())
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        operations.remove(params.jobId)?.set(true)
        return true
    }

    override fun onDestroy() {
        operations.values.forEach { it.set(true) }
        operations.clear()
        super.onDestroy()
    }
}
