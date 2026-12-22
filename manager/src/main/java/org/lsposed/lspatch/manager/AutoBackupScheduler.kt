package org.lsposed.lspatch.manager

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AutoBackupScheduler {
    private const val TAG = "LSPatch-AutoBackup"
    private const val PREFS_NAME = "lspatch_auto_backup"
    private const val KEY_PREFIX = "interval_hours_"
    private const val KEY_CLOUD_PREFIX = "cloud_interval_hours_"
    private const val KEY_RCLONE_DRIVE_PREFIX = "rclone_drive_interval_hours_"
    private const val KEY_RCLONE_ONEDRIVE_PREFIX = "rclone_onedrive_interval_hours_"
    private const val KEY_RCLONE_MEGA_PREFIX = "rclone_mega_interval_hours_"
    private const val KEY_RCLONE_UNIFIED_PREFIX = "rclone_unified_interval_hours_"
    private const val KEY_HF_PREFIX = "hf_interval_hours_"
    private const val KEY_LAST_RUN_PREFIX = "last_run_"
    private const val KEY_CLOUD_LAST_RUN_PREFIX = "cloud_last_run_"
    private const val KEY_RCLONE_LAST_RUN_PREFIX = "rclone_last_run_"
    private const val KEY_HF_LAST_RUN_PREFIX = "hf_last_run_"
    private const val KEY_LAST_ATTEMPT_PREFIX = "last_attempt_"
    private const val KEY_CLOUD_LAST_ATTEMPT_PREFIX = "cloud_last_attempt_"
    private const val KEY_RCLONE_LAST_ATTEMPT_PREFIX = "rclone_last_attempt_"
    private const val KEY_HF_LAST_ATTEMPT_PREFIX = "hf_last_attempt_"
    private const val FAILURE_RETRY_BACKOFF_MS = 15 * 60_000L
    private const val JOB_DEADLINE_SLACK_MS = 15 * 60_000L
    internal const val EXTRA_PACKAGE = "package_name"
    internal const val EXTRA_IS_CLOUD = "is_cloud"
    internal const val EXTRA_IS_RCLONE = "is_rclone"
    internal const val EXTRA_IS_HF = "is_hf"
    internal const val EXTRA_RCLONE_REMOTE = "rclone_remote"

    private val runMutex = Mutex()

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun rcloneIntervalPrefix(remoteName: String) = when (remoteName) {
        RcloneManager.REMOTE_ONEDRIVE -> KEY_RCLONE_ONEDRIVE_PREFIX
        RcloneManager.REMOTE_MEGA -> KEY_RCLONE_MEGA_PREFIX
        RcloneManager.REMOTE_UNIFIED -> KEY_RCLONE_UNIFIED_PREFIX
        else -> KEY_RCLONE_DRIVE_PREFIX
    }

    private fun intervalKey(
        packageName: String,
        isCloud: Boolean,
        isRclone: Boolean = false,
        rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        isHf: Boolean = false,
    ) = when {
        isHf -> KEY_HF_PREFIX + packageName
        isRclone -> rcloneIntervalPrefix(rcloneRemote) + packageName
        isCloud -> KEY_CLOUD_PREFIX + packageName
        else -> KEY_PREFIX + packageName
    }

    private fun lastRunKey(
        packageName: String,
        isCloud: Boolean,
        isRclone: Boolean = false,
        rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        isHf: Boolean = false,
    ) = when {
        isHf -> KEY_HF_LAST_RUN_PREFIX + packageName
        isRclone && rcloneRemote != RcloneManager.REMOTE_GDRIVE -> "rclone_${rcloneRemote}_last_run_$packageName"
        isRclone -> KEY_RCLONE_LAST_RUN_PREFIX + packageName
        isCloud -> KEY_CLOUD_LAST_RUN_PREFIX + packageName
        else -> KEY_LAST_RUN_PREFIX + packageName
    }

    private fun lastAttemptKey(
        packageName: String,
        isCloud: Boolean,
        isRclone: Boolean = false,
        rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        isHf: Boolean = false,
    ) = when {
        isHf -> KEY_HF_LAST_ATTEMPT_PREFIX + packageName
        isRclone && rcloneRemote != RcloneManager.REMOTE_GDRIVE -> "rclone_${rcloneRemote}_last_attempt_$packageName"
        isRclone -> KEY_RCLONE_LAST_ATTEMPT_PREFIX + packageName
        isCloud -> KEY_CLOUD_LAST_ATTEMPT_PREFIX + packageName
        else -> KEY_LAST_ATTEMPT_PREFIX + packageName
    }

    private fun jobIdFor(
        packageName: String,
        isCloud: Boolean,
        isRclone: Boolean = false,
        rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        isHf: Boolean = false,
    ): Int {
        val prefix = when {
            isHf -> "lspatch_hf_autobackup_"
            isRclone && rcloneRemote != RcloneManager.REMOTE_GDRIVE -> "lspatch_rclone_${rcloneRemote}_autobackup_"
            isRclone -> "lspatch_rclone_autobackup_"
            isCloud -> "lspatch_cloud_autobackup_"
            else -> "lspatch_autobackup_"
        }
        return (prefix + packageName).hashCode()
    }

    fun getIntervalHours(context: Context, packageName: String): Int =
        prefs(context).getInt(KEY_PREFIX + packageName, 0)

    fun getCloudIntervalHours(context: Context, packageName: String): Int =
        prefs(context).getInt(KEY_CLOUD_PREFIX + packageName, 0)

    fun getHfIntervalHours(context: Context, packageName: String): Int =
        prefs(context).getInt(KEY_HF_PREFIX + packageName, 0)

    fun scheduleHf(context: Context, packageName: String, intervalHours: Int) {
        scheduleInternal(
            context = context,
            packageName = packageName,
            intervalHours = intervalHours,
            isCloud = false,
            isRclone = false,
            isHf = true,
        )
    }

    fun getRcloneIntervalHours(context: Context, packageName: String, remoteName: String): Int =
        prefs(context).getInt(rcloneIntervalPrefix(remoteName) + packageName, 0)

    fun scheduleRclone(context: Context, packageName: String, remoteName: String, intervalHours: Int) {
        scheduleInternal(
            context = context,
            packageName = packageName,
            intervalHours = intervalHours,
            isCloud = false,
            isRclone = true,
            rcloneRemote = remoteName,
        )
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

    fun schedule(context: Context, packageName: String, intervalHours: Int) =
        scheduleInternal(context, packageName, intervalHours, isCloud = false, isRclone = false)

    fun scheduleCloud(context: Context, packageName: String, intervalHours: Int) =
        scheduleInternal(context, packageName, intervalHours, isCloud = true, isRclone = false)

    private fun scheduleInternal(
        context: Context,
        packageName: String,
        intervalHours: Int,
        isCloud: Boolean,
        isRclone: Boolean,
        rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        isHf: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val editor = prefs(context).edit()
            .putInt(intervalKey(packageName, isCloud, isRclone, rcloneRemote, isHf), intervalHours)
            .remove(lastAttemptKey(packageName, isCloud, isRclone, rcloneRemote, isHf))
        if (intervalHours > 0) {
            // Anchor next run to now when (re)enabled so it fires after intervalHours.
            editor.putLong(lastRunKey(packageName, isCloud, isRclone, rcloneRemote, isHf), now)
        } else {
            editor.remove(lastRunKey(packageName, isCloud, isRclone, rcloneRemote, isHf))
        }
        editor.apply()

        scheduleJob(context, packageName, intervalHours, isCloud, isRclone, rcloneRemote, isHf, delayMsOverride = null)
    }

    private fun scheduleJob(
        context: Context,
        packageName: String,
        intervalHours: Int,
        isCloud: Boolean,
        isRclone: Boolean,
        rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        isHf: Boolean = false,
        delayMsOverride: Long?,
    ) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
        val jobId = jobIdFor(packageName, isCloud, isRclone, rcloneRemote, isHf)
        if (intervalHours <= 0) {
            scheduler.cancel(jobId)
            return
        }

        val intervalMs = intervalHours.toLong() * 3600_000L
        val lastRun = prefs(context).getLong(lastRunKey(packageName, isCloud, isRclone, rcloneRemote, isHf), 0L)
        val remainingMs = delayMsOverride ?: if (lastRun > 0L) {
            (lastRun + intervalMs - System.currentTimeMillis()).coerceAtLeast(60_000L)
        } else {
            intervalMs
        }

        val extras = PersistableBundle().apply {
            putString(EXTRA_PACKAGE, packageName)
            putBoolean(EXTRA_IS_CLOUD, isCloud)
            putBoolean(EXTRA_IS_RCLONE, isRclone)
            putBoolean(EXTRA_IS_HF, isHf)
            putString(EXTRA_RCLONE_REMOTE, rcloneRemote)
        }
        val builder = JobInfo.Builder(jobId, ComponentName(context, AutoBackupJobService::class.java))
            .setMinimumLatency(remainingMs)
            .setOverrideDeadline(remainingMs + JOB_DEADLINE_SLACK_MS)
            .setPersisted(true)
            .setExtras(extras)
        if (isCloud || isRclone || isHf) {
            builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }
        val result = scheduler.schedule(builder.build())
        Log.d(TAG, "Scheduled jobId=$jobId pkg=$packageName cloud=$isCloud rclone=$isRclone hf=$isHf remote=$rcloneRemote in ${remainingMs / 1000}s result=$result")
    }

    fun rescheduleAll(context: Context) {
        val all = prefs(context).all
        for ((key, value) in all) {
            val hours = value as? Int ?: continue
            if (hours <= 0) continue
            when {
                key.startsWith(KEY_PREFIX) -> {
                    val pkg = key.removePrefix(KEY_PREFIX)
                    scheduleJob(context, pkg, hours, isCloud = false, isRclone = false, delayMsOverride = null)
                }
                key.startsWith(KEY_CLOUD_PREFIX) -> {
                    val pkg = key.removePrefix(KEY_CLOUD_PREFIX)
                    scheduleJob(context, pkg, hours, isCloud = true, isRclone = false, delayMsOverride = null)
                }
                key.startsWith(KEY_HF_PREFIX) -> {
                    val pkg = key.removePrefix(KEY_HF_PREFIX)
                    scheduleJob(context, pkg, hours, isCloud = false, isRclone = false, isHf = true, delayMsOverride = null)
                }
                key.startsWith(KEY_RCLONE_DRIVE_PREFIX) -> {
                    val pkg = key.removePrefix(KEY_RCLONE_DRIVE_PREFIX)
                    scheduleJob(context, pkg, hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_GDRIVE, delayMsOverride = null)
                }
                key.startsWith(KEY_RCLONE_ONEDRIVE_PREFIX) -> {
                    val pkg = key.removePrefix(KEY_RCLONE_ONEDRIVE_PREFIX)
                    scheduleJob(context, pkg, hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_ONEDRIVE, delayMsOverride = null)
                }
                key.startsWith(KEY_RCLONE_MEGA_PREFIX) -> {
                    val pkg = key.removePrefix(KEY_RCLONE_MEGA_PREFIX)
                    scheduleJob(context, pkg, hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_MEGA, delayMsOverride = null)
                }
                key.startsWith(KEY_RCLONE_UNIFIED_PREFIX) -> {
                    val pkg = key.removePrefix(KEY_RCLONE_UNIFIED_PREFIX)
                    scheduleJob(context, pkg, hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_UNIFIED, delayMsOverride = null)
                }
            }
        }
    }

    private data class ScheduledJob(
        val pkg: String,
        val hours: Int,
        val isCloud: Boolean,
        val isRclone: Boolean,
        val rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        val isHf: Boolean = false,
    )

    suspend fun runDueBackups(context: Context) {
        runMutex.withLock {
            val sp = prefs(context)
            val all = sp.all
            val now = System.currentTimeMillis()
            val jobs = mutableListOf<ScheduledJob>()
            for ((key, value) in all) {
                val hours = value as? Int ?: continue
                if (hours <= 0) continue
                when {
                    key.startsWith(KEY_PREFIX) ->
                        jobs += ScheduledJob(key.removePrefix(KEY_PREFIX), hours, isCloud = false, isRclone = false)
                    key.startsWith(KEY_CLOUD_PREFIX) ->
                        jobs += ScheduledJob(key.removePrefix(KEY_CLOUD_PREFIX), hours, isCloud = true, isRclone = false)
                    key.startsWith(KEY_HF_PREFIX) ->
                        jobs += ScheduledJob(key.removePrefix(KEY_HF_PREFIX), hours, isCloud = false, isRclone = false, isHf = true)
                    key.startsWith(KEY_RCLONE_DRIVE_PREFIX) ->
                        jobs += ScheduledJob(key.removePrefix(KEY_RCLONE_DRIVE_PREFIX), hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_GDRIVE)
                    key.startsWith(KEY_RCLONE_ONEDRIVE_PREFIX) ->
                        jobs += ScheduledJob(key.removePrefix(KEY_RCLONE_ONEDRIVE_PREFIX), hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_ONEDRIVE)
                    key.startsWith(KEY_RCLONE_MEGA_PREFIX) ->
                        jobs += ScheduledJob(key.removePrefix(KEY_RCLONE_MEGA_PREFIX), hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_MEGA)
                    key.startsWith(KEY_RCLONE_UNIFIED_PREFIX) ->
                        jobs += ScheduledJob(key.removePrefix(KEY_RCLONE_UNIFIED_PREFIX), hours, isCloud = false, isRclone = true, rcloneRemote = RcloneManager.REMOTE_UNIFIED)
                }
            }
            for (job in jobs) {
                val intervalMs = job.hours.toLong() * 3600_000L
                val lastRun = sp.getLong(lastRunKey(job.pkg, job.isCloud, job.isRclone, job.rcloneRemote, job.isHf), 0L)
                if (lastRun == 0L) {
                    sp.edit().putLong(lastRunKey(job.pkg, job.isCloud, job.isRclone, job.rcloneRemote, job.isHf), now).apply()
                    continue
                }
                if (now - lastRun < intervalMs) continue
                val lastAttempt = sp.getLong(lastAttemptKey(job.pkg, job.isCloud, job.isRclone, job.rcloneRemote, job.isHf), 0L)
                if (now - lastAttempt < FAILURE_RETRY_BACKOFF_MS) continue

                executeBackup(context, job.pkg, job.isCloud, job.isRclone, job.rcloneRemote, job.isHf)
            }
        }
    }

    internal suspend fun executeBackup(
        context: Context,
        pkg: String,
        isCloud: Boolean,
        isRclone: Boolean = false,
        rcloneRemote: String = RcloneManager.REMOTE_GDRIVE,
        isHf: Boolean = false,
    ): Boolean {
        val sp = prefs(context)
        val now = System.currentTimeMillis()
        sp.edit().putLong(lastAttemptKey(pkg, isCloud, isRclone, rcloneRemote, isHf), now).apply()

        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val containerPath = BackupManager.getEffectiveContainerPath(pkg)
        val savedInternal = BackupManager.getSavedInternalDirs(pkg)
        val savedExternal = BackupManager.getSavedExternalPaths(pkg)

        val result: Result<Any> = runCatching {
            when {
                isHf -> {
                    if (!HuggingFaceBackupManager.isConnected()) {
                        throw IllegalStateException("Hugging Face repository is not connected")
                    }
                    val tmp = File(context.cacheDir, "hf_auto_${pkg}_$ts.zip")
                    try {
                        BackupManager.backupAppToFile(
                            packageName = pkg,
                            destFile = tmp,
                            containerPath = containerPath,
                            selectedInternalDirs = savedInternal,
                            selectedExternalPaths = savedExternal,
                        ).getOrThrow()
                        HuggingFaceBackupManager.uploadBackup(pkg, tmp).getOrThrow()
                    } finally {
                        tmp.delete()
                    }
                }
                isRclone -> {
                    val remote = rcloneRemote.ifBlank { RcloneManager.REMOTE_UNIFIED }
                    if (!RcloneManager.isRemoteConnected(remote, context)) {
                        throw IllegalStateException("Rclone remote $remote is not connected")
                    }
                    val tmp = File(context.cacheDir, "rclone_auto_${pkg}_$ts.zip")
                    try {
                        BackupManager.backupAppToFile(
                            packageName = pkg,
                            destFile = tmp,
                            containerPath = containerPath,
                            selectedInternalDirs = savedInternal,
                            selectedExternalPaths = savedExternal,
                        ).getOrThrow()
                        RcloneManager.uploadBackup(remote, pkg, tmp, context).getOrThrow()
                    } finally {
                        tmp.delete()
                    }
                }
                isCloud -> {
                    if (!GitHubBackupManager.isConnected()) {
                        throw IllegalStateException("GitHub backup repository is not connected")
                    }
                    val tmp = File(context.cacheDir, "cloud_auto_${pkg}_$ts.zip")
                    try {
                        BackupManager.backupAppToFile(
                            packageName = pkg,
                            destFile = tmp,
                            containerPath = containerPath,
                            selectedInternalDirs = savedInternal,
                            selectedExternalPaths = savedExternal,
                        ).getOrThrow()
                        GitHubBackupManager.uploadBackup(pkg, tmp).getOrThrow()
                    } finally {
                        tmp.delete()
                    }
                }
                else -> {
                    if (!BackupManager.hasBackupDir(context)) {
                        throw IllegalStateException("Backup folder is not configured or writable")
                    }
                    val bkpName = if (GitHubBackupManager.isOverwriteEnabled()) "backup" else "auto_$ts"
                    BackupManager.backupApp(
                        packageName = pkg,
                        backupName = bkpName,
                        containerPath = containerPath,
                        selectedInternalDirs = savedInternal,
                        selectedExternalPaths = savedExternal,
                    ).getOrThrow()
                }
            }
        }

        val hours = sp.getInt(intervalKey(pkg, isCloud, isRclone, rcloneRemote, isHf), 0)
        return result.fold(
            onSuccess = {
                Log.i(TAG, "Auto backup succeeded for $pkg (cloud=$isCloud, rclone=$isRclone, hf=$isHf, remote=$rcloneRemote)")
                sp.edit().putLong(lastRunKey(pkg, isCloud, isRclone, rcloneRemote, isHf), System.currentTimeMillis()).apply()
                if (hours > 0) {
                    scheduleJob(context, pkg, hours, isCloud, isRclone, rcloneRemote, isHf, delayMsOverride = hours.toLong() * 3600_000L)
                }
                true
            },
            onFailure = { e ->
                Log.e(TAG, "Auto backup failed for $pkg (cloud=$isCloud, rclone=$isRclone, hf=$isHf, remote=$rcloneRemote): ${e.message}", e)
                if (hours > 0) {
                    scheduleJob(context, pkg, hours, isCloud, isRclone, rcloneRemote, isHf, delayMsOverride = FAILURE_RETRY_BACKOFF_MS)
                }
                false
            },
        )
    }
}

class AutoBackupJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        val pkg = params.extras.getString(AutoBackupScheduler.EXTRA_PACKAGE) ?: return false
        val isCloud = params.extras.getBoolean(AutoBackupScheduler.EXTRA_IS_CLOUD, false)
        val isRclone = params.extras.getBoolean(AutoBackupScheduler.EXTRA_IS_RCLONE, false)
        val isHf = params.extras.getBoolean(AutoBackupScheduler.EXTRA_IS_HF, false)
        val rcloneRemote = params.extras.getString(AutoBackupScheduler.EXTRA_RCLONE_REMOTE)
            ?: RcloneManager.REMOTE_UNIFIED
        scope.launch {
            try {
                AutoBackupScheduler.executeBackup(applicationContext, pkg, isCloud, isRclone, rcloneRemote, isHf)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
