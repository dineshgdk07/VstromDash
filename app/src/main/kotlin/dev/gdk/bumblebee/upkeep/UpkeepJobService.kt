package dev.gdk.bumblebee.upkeep

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import dev.gdk.bumblebee.DashApp
import dev.gdk.bumblebee.dev.DevLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Runs [Upkeep] about twice a day, only while the phone is charging and the battery isn't low. */
class UpkeepJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as DashApp
        work = scope.launch {
            try {
                Upkeep.run(app)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                DevLog.d("upkeep", "failed: ${error.message ?: error.javaClass.simpleName}")
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    /** Android wants the phone back (unplugged, or the time is up): stop and try next time. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        private const val JOB_ID = 43_071

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            if (jobs.getPendingJob(JOB_ID) != null) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, UpkeepJobService::class.java))
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .setPeriodic(TimeUnit.HOURS.toMillis(12))
                .setPersisted(true)
                .build()
            jobs.schedule(info)
        }
    }
}
