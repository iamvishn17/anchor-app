package com.anchor.app.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import com.anchor.app.R

/** Makes the noise. It runs until the alarm is snoozed or the key is typed. */
class AlarmService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var wake: PowerManager.WakeLock? = null
    private var volumeBefore = -1
    private var started = 0L
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val engine by lazy { AlarmEngine.get(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val alarm = engine.active.value
        val notification = notification(alarm)
        if (Build.VERSION.SDK_INT >= 34) startForeground(7, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED) else startForeground(7, notification)
        if (alarm == null || alarm.phase != Phase.RINGING) { stopSelf(); return START_NOT_STICKY }
        if (player == null) begin(alarm)
        return START_STICKY
    }

    private fun begin(alarm: ActiveAlarm) {
        started = SystemClock.elapsedRealtime()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anchor:alarm").apply { acquire(AlarmRules.RING_AT_MOST + AlarmRules.MINUTE) }
        volumeBefore = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val own = engine.soundFile(alarm.alarm.sound)?.let { Uri.fromFile(it) }
        val standard = listOfNotNull(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
        for (uri in listOfNotNull(own) + standard + Uri.parse("android.resource://$packageName/${R.raw.alarm}")) {
            player = runCatching { MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                setDataSource(this@AlarmService, uri); isLooping = true; prepare(); start()
            } }.getOrNull()
            if (player != null) break
        }
        if (alarm.alarm.vibrate) runCatching { getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()) }
        handler.post(loop)
        runCatching { startActivity(AlarmActivity.intent(this)) }
    }

    private val loop = object : Runnable {
        override fun run() {
            val alarm = engine.active.value
            if (alarm == null || alarm.phase != Phase.RINGING || !engine.beat()) { stopSelf(); return }
            // Louder during the first half minute. Turning the volume down does not help: it comes back.
            val seconds = (SystemClock.elapsedRealtime() - started) / 1000f
            val share = alarm.alarm.volume / 100f * (.45f + .55f * (seconds / 30f).coerceAtMost(1f))
            val top = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, Math.round(top * share).coerceIn(1, top), 0) }
            // Quiet during a phone call, so that nobody is ever kept from calling for help.
            val calling = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
            runCatching { player?.setVolume(if (calling) 0f else 1f, if (calling) 0f else 1f) }
            handler.postDelayed(this, 2_000)
        }
    }

    private fun notification(alarm: ActiveAlarm?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("wake_alarm", "Wake Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Rings until you type the key from your PC."; setSound(null, null); lockscreenVisibility = Notification.VISIBILITY_PUBLIC; setBypassDnd(true) })
        val open = PendingIntent.getActivity(this, 73, AlarmActivity.intent(this), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "wake_alarm").setSmallIcon(R.drawable.anchor_launcher_foreground).setContentTitle(alarm?.alarm?.name?.ifBlank { null } ?: "Wake up")
            .setContentText("Start your PC to get today's key.").setCategory(Notification.CATEGORY_ALARM).setOngoing(true).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open).setFullScreenIntent(open, true).build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { player?.stop() }; player?.release(); player = null
        runCatching { getSystemService(Vibrator::class.java).cancel() }
        if (volumeBefore >= 0) runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, volumeBefore, 0) }
        wake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}
