package com.felishash.app.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.felishash.app.FelisHashApp
import com.felishash.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class CrackingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var silentTrack: AudioTrack? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repo = (application as FelisHashApp).repository
        when (intent?.action) {
            ACTION_STOP -> {
                repo.stopJob()
                stopSilentAudio()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                repo.togglePause()
            }
            else -> {
                acquireWakeLock()
                startSilentAudio()
                startForegroundCompat(
                    buildNotification(
                        title = "FelisHash Engine Active",
                        text = "Initializing OpenCL compute...",
                        progress = 0f,
                        indeterminate = true,
                        isPaused = false
                    )
                )
                observeTelemetry(repo)
            }
        }
        return START_STICKY
    }

    private fun observeTelemetry(repo: HashcatRepository) {
        scope.launch {
            combine(repo.sessionState, repo.telemetry, repo.crackedThisRun) { state, tel, cracked ->
                Triple(state, tel, cracked.size)
            }.collectLatest { (state, tel, crackedCount) ->
                when (state) {
                    SessionState.RUNNING,
                    SessionState.STARTING,
                    SessionState.PREPARING_ASSETS,
                    SessionState.PAUSED -> {
                        val isPaused = state == SessionState.PAUSED
                        val speed = if (tel.speedHps > 0.0) formatHashrate(tel.speedHps) else "Warming up"
                        val pct = (tel.progressPercent * 100f).toInt().coerceIn(0, 100)
                        val title = if (isPaused) "FelisHash Paused ($pct%)" else "FelisHash • $speed"
                        val text = "Progress $pct% • ETA ${tel.etaText} • Cracked $crackedCount"
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                title = title,
                                text = text,
                                progress = tel.progressPercent,
                                indeterminate = tel.progressTotal <= 0L,
                                isPaused = isPaused
                            )
                        )
                    }
                    else -> {
                        releaseWakeLock()
                        stopSilentAudio()
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun startSilentAudio() {
        if (silentTrack != null) return
        try {
            val sampleRate = 8000
            val channelMask = AudioFormat.CHANNEL_OUT_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
            val samples = maxOf(8000, minBuf / 2)
            val data = ShortArray(samples) { i -> if (i % 2 == 0) 1.toShort() else (-1).toShort() }
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(encoding)
                        .setSampleRate(sampleRate)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(samples * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(data, 0, data.size)
            track.setLoopPoints(0, data.size, -1)
            track.setVolume(0.0001f)
            track.play()
            silentTrack = track
        } catch (_: Exception) {
        }
    }

    private fun stopSilentAudio() {
        silentTrack?.let {
            try {
                it.stop()
                it.release()
            } catch (_: Exception) {
            }
        }
        silentTrack = null
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FelisHash:engine")
            wakeLock?.setReferenceCounted(false)
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire()
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        progress: Float,
        indeterminate: Boolean,
        isPaused: Boolean
    ): Notification {
        val stopIntent = Intent(this, CrackingService::class.java).setAction(ACTION_STOP)
        val pauseIntent = Intent(this, CrackingService::class.java).setAction(ACTION_TOGGLE_PAUSE)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            pendingFlags
        )
        val stopPending = PendingIntent.getService(this, 1, stopIntent, pendingFlags)
        val pausePending = PendingIntent.getService(this, 2, pauseIntent, pendingFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, (progress * 100f).toInt().coerceIn(0, 100), indeterminate)
            .setContentIntent(contentIntent)
            .addAction(
                0,
                if (isPaused) "Resume" else "Pause",
                pausePending
            )
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "FelisHash Engine",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        scope.cancel()
        stopSilentAudio()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "felishash_engine"
        private const val NOTIFICATION_ID = 4001
        const val ACTION_STOP = "com.felishash.app.ACTION_STOP"
        const val ACTION_TOGGLE_PAUSE = "com.felishash.app.ACTION_TOGGLE_PAUSE"
    }
}
