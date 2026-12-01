package org.lsposed.lspatch.manager

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AutoBackupScheduler {
    private const val PREFS_NAME = "lspatch_auto_backup"
    private const val KEY_PREFIX = "interval_hours_"
    private const val KEY_CLOUD_PREFIX = "cloud_interval_hours_"
    internal const val EXTRA_PACKAGE = "package_name"
    internal const val EXTRA_IS_CLOUD = "is_cloud"

    fun getIntervalHours(context: Context, packageName: String): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PREFIX + packageName, 0)
    }

    fun getCloudIntervalHours(context: Context, packageName: String): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_CLOUD_PREFIX + packageName, 0)
    }

    fun formatInterval(hours: Int): String = when (hours) {
        0 -> "Off"
        1 -> "Hourly"
        6 -> "Every 6h"
        12 -> "Every 12h"
        24 -> "Daily"
        168 -> "Weekly"
        else -> "Every ${hours}h"
    }

    fun schedule(context: Context, packageName: String, intervalHours: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PREFIX + packageName, intervalHours)
            .apply()

        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val jobId = ("lspatch_autobackup_" + packageName).hashCode()
        if (intervalHours <= 0) {
            scheduler.cancel(jobId)
            return
        }

        val extras = PersistableBundle().apply {
            putString(EXTRA_PACKAGE, packageName)
        }
        val job = JobInfo.Builder(jobId, ComponentName(context, AutoBackupJobService::class.java))
            .setPeriodic(intervalHours.toLong() * 3600_000L)
            .setPersisted(true)
            .setExtras(extras)
            .build()
        scheduler.schedule(job)
    }

    fun scheduleCloud(context: Context, packageName: String, intervalHours: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CLOUD_PREFIX + packageName, intervalHours)
            .apply()

        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val jobId = ("lspatch_cloud_autobackup_" + packageName).hashCode()
        if (intervalHours <= 0) {
            scheduler.cancel(jobId)
            return
        }

        val extras = PersistableBundle().apply {
            putString(EXTRA_PACKAGE, packageName)
            putBoolean(EXTRA_IS_CLOUD, true)
        }
        val job = JobInfo.Builder(jobId, ComponentName(context, AutoBackupJobService::class.java))
            .setPeriodic(intervalHours.toLong() * 3600_000L)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setExtras(extras)
            .build()
        scheduler.schedule(job)
    }
}

class AutoBackupJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        val pkg = params.extras.getString(AutoBackupScheduler.EXTRA_PACKAGE) ?: return false
        val isCloud = params.extras.getBoolean(AutoBackupScheduler.EXTRA_IS_CLOUD, false)
        scope.launch {
            try {
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val containerPath = BackupManager.getEffectiveContainerPath(pkg)
                if (isCloud) {
                    if (GoogleDriveManager.isConnected()) {
                        val tmp = java.io.File(applicationContext.cacheDir, "cloud_auto_${pkg}_$ts.zip")
                        try {
                            BackupManager.backupAppToFile(pkg, tmp, containerPath).onSuccess {
                                GoogleDriveManager.uploadBackup(pkg, tmp)
                            }
                        } finally {
                            tmp.delete()
                        }
                    }
                } else if (BackupManager.hasBackupDir(applicationContext)) {
                    val bkpName = if (GoogleDriveManager.isOverwriteEnabled()) "backup" else "auto_$ts"
                    BackupManager.backupApp(
                        packageName = pkg,
                        backupName = bkpName,
                        containerPath = containerPath,
                    )
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
