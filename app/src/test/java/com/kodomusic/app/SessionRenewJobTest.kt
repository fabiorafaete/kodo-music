package com.kodomusic.app

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import com.kodomusic.app.session.SessionRenewJob
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionRenewJobTest {
    @Test
    fun jobOfAnOldVersionGivesItsPlaceToThisOne() {
        val app = RuntimeEnvironment.getApplication()
        val scheduler = app.getSystemService(JobScheduler::class.java)
        SessionRenewJob.schedule(app)
        val id = scheduler.allPendingJobs.single().id
        scheduler.schedule(JobInfo.Builder(id, ComponentName(app.packageName, "old.Job")).setPeriodic(43_200_000).build())
        SessionRenewJob.schedule(app)
        assertEquals(ComponentName(app, SessionRenewJob::class.java), scheduler.allPendingJobs.single().service)
    }
}
