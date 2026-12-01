package com.kodme.pwa

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage as FcmRemoteMessage
import com.huawei.hms.push.HmsMessageService
import com.huawei.hms.push.RemoteMessage as HmsRemoteMessage

private const val INCOMING_CALL_CHANNEL_ID = "incoming_calls"
private const val INCOMING_CALL_CHANNEL_NAME = "Входящие вызовы"
private const val FOREGROUND_SERVICE_CHANNEL_ID = "service_channel"
private const val FOREGROUND_SERVICE_CHANNEL_NAME = "Служебный"

// Id уведомления звонка — шарится с PushNotifications (отмена по нему)
const val INCOMING_CALL_NOTIFICATION_ID = 1
private const val FOREGROUND_SERVICE_NOTIFICATION_ID = 2

class FcmService : FirebaseMessagingService() {
    override fun onMessageReceived(remoteMessage: FcmRemoteMessage) {
        Log.d("FcmService", "Push received from: ${remoteMessage.from}")
        handleMessage(this, remoteMessage.data)
    }
}

class HmsService : HmsMessageService() {
    override fun onMessageReceived(remoteMessage: HmsRemoteMessage) {
        Log.d("HmsService", "Push received from: ${remoteMessage.from}")
        handleMessage(this, remoteMessage.dataOfMap)
    }
}

/**
 * Диспетчер data-push: сервер шлёт FCM/HMS как data-сообщения (Service
 * Worker в GeckoView не работает) — показ и отмена уведомлений задачи
 * обёртки. Неизвестные типы молча отбрасываются.
 */
private fun handleMessage(context: Context, data: Map<String, String>) {
    when (data["type"]) {

        // Входящий звонок: показ через foreground-сервис
        "INCOMING-CALL" -> {
            val intent = Intent(context, CallService::class.java).apply {
                putExtra("url", data["url"] ?: "")
                putExtra("title", data["title"] ?: "")
                putExtra("body", data["body"] ?: "")
                putExtra("callId", data["callId"] ?: "")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        // Звонок принят/отменён/завершён: снимаем уведомление звонка
        "CALL-CANCEL" -> PushNotifications.cancelCall(context, data["callId"] ?: "")

        // Сообщения и комментарии: обычное нативное уведомление
        "message", "comment" -> PushNotifications.showMessage(context, data)

        // Трансляция запущена
        "broadcast" -> PushNotifications.showBroadcast(context, data)
    }
}

class CallService : Service() {

    companion object {
        /** Id текущего «звенящего» звонка (отмена CALL-CANCEL снимает только его). */
        var activeCallId: String? = null
            private set
    }

    /** Отложенная остановка сервиса: уведомление звонка не висит вечно. */
    private val stopHandler = Handler(Looper.getMainLooper())
    private val stopRunnable = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra("url")
        val title = intent?.getStringExtra("title")
        val body = intent?.getStringExtra("body")
        val callId = intent?.getStringExtra("callId") ?: ""

        if (url.isNullOrEmpty()) {
            Log.e("CallService", "URL is missing, stopping service.")
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannels()

        val foregroundNotification = createForegroundNotification()
        startForeground(FOREGROUND_SERVICE_NOTIFICATION_ID, foregroundNotification)

        val callNotification = createCallNotification(title, body, url)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(INCOMING_CALL_NOTIFICATION_ID, callNotification)

        // Запоминаем звонок: отмена CALL-CANCEL снимает только его
        activeCallId = callId

        // Stop the service after 60 seconds to prevent it from running indefinitely
        // (страховка: основная отмена — silent push CALL-CANCEL)
        stopHandler.removeCallbacks(stopRunnable)
        stopHandler.postDelayed(stopRunnable, 60000)

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Убираем отложенную остановку и уведомление звонка
        stopHandler.removeCallbacks(stopRunnable)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(INCOMING_CALL_NOTIFICATION_ID)
        activeCallId = null
        super.onDestroy()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val callChannel = NotificationChannel(
                INCOMING_CALL_CHANNEL_ID,
                INCOMING_CALL_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Уведомления о входящих звонках"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1000, 500, 1000)
                setSound(null, null)
            }

            val serviceChannel = NotificationChannel(
                FOREGROUND_SERVICE_CHANNEL_ID,
                FOREGROUND_SERVICE_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            )

            notificationManager.createNotificationChannel(callChannel)
            notificationManager.createNotificationChannel(serviceChannel)
        }
    }

    private fun createForegroundNotification(): Notification {
        return NotificationCompat.Builder(this, FOREGROUND_SERVICE_CHANNEL_ID)
            .setContentTitle("Активный звонок")
            .setContentText("Приложение обрабатывает входящий звонок...")
            .setSmallIcon(R.drawable.ic_launcher)
            .build()
    }

    private fun createCallNotification(title: String?, body: String?, url: String): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra("url", url)
            putExtra("isIncomingCall", true)
        }

        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val fullScreenPendingIntent = PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notificationTitle = if (title.isNullOrEmpty()) "Входящий звонок" else title
        val notificationBody = if (body.isNullOrEmpty()) "Нажмите, чтобы ответить" else body

        return NotificationCompat.Builder(this, INCOMING_CALL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(notificationTitle)
            .setContentText(notificationBody)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true) // Makes the notification persistent
            .setAutoCancel(true) // Will be dismissed when the user clicks on it
            .setTimeoutAfter(60000) // Automatically dismisses after 60 seconds
            .setContentIntent(pendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .build()
    }
}
