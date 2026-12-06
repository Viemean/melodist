package org.melodist.mobile.notification

import android.app.job.JobParameters
import android.app.job.JobService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DirectMessagePollJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val jobParams = params ?: return false
        activeJob?.cancel()
        activeJob =
            serviceScope.launch {
                var needsReschedule = false
                try {
                    DirectMessageNotifier.pollOnceFromBackgroundJob(applicationContext)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    needsReschedule = true
                } finally {
                    jobFinished(jobParams, needsReschedule)
                }
            }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeJob?.cancel()
        activeJob = null
        return true
    }
}
