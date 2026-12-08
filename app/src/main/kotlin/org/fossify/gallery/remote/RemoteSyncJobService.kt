package org.fossify.gallery.remote

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import org.fossify.gallery.extensions.config
import java.util.concurrent.TimeUnit

/** Daily background run of the remote sync (and the upload, if enabled) on an unmetered network. */
class RemoteSyncJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        RemoteSync.syncAllAsync(applicationContext, force = true, onFinished = { jobFinished(params, false) })
        return true // work continues on the sync thread
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val JOB_ID = 4712

        /** Schedules or cancels the daily job depending on whether auto-upload is on. Cheap, call whenever. */
        fun ensureScheduled(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!context.config.remoteAutoUpload) {
                scheduler.cancel(JOB_ID)
                return
            }
            if (scheduler.getPendingJob(JOB_ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, RemoteSyncJobService::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setPeriodic(TimeUnit.HOURS.toMillis(24))
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
