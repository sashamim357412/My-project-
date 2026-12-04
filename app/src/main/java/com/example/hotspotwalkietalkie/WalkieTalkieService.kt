package com.example.hotspotwalkietalkie

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class WalkieTalkieService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): WalkieTalkieService = this@WalkieTalkieService
    }

    private val binder = LocalBinder()
    lateinit var engine: WalkieTalkieEngine
        private set

    var onSpeakerStateChanged: ((Boolean, String?) -> Unit)? = null
    var onPeersChanged: ((Int) -> Unit)? = null
    var onMessageReceived: ((ChatMessage) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = buildNotification("Mesh Walkie Active")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                101,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(101, notification)
        }

        engine = WalkieTalkieEngine(
            context = applicationContext,
            onSpeakerState = { receiving, label -> onSpeakerStateChanged?.invoke(receiving, label) },
            onPeersUpdate = { count -> onPeersChanged?.invoke(count) },
            onNewMessage = { msg -> onMessageReceived?.invoke(msg) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        if (::engine.isInitialized) {
            engine.stop()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "walkie_mesh_channel",
                "Wi-Fi Mesh Walkie Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, "walkie_mesh_channel")
            .setContentTitle("Wi-Fi Mesh Walkie")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }
}
