package com.kodme.pwa

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import java.net.HttpURLConnection
import java.net.URL

/**
 * Нативные уведомления обёртки: показ сообщений/комментариев/трансляций
 * и отмена уведомления входящего звонка.
 *
 * Сервер шлёт FCM/HMS как data-сообщения — показывает их обёртка сама
 * (Service Worker в GeckoView не работает). Уведомления показываются
 * только когда приложение не на экране: иначе пользователь видит
 * интерфейс и так, уведомление было бы дублем.
 */
object PushNotifications {

    // Тег лога
    private const val TAG = "PushNotifications"

    // Канал «Сообщения» (сообщения и комментарии)
    private const val MESSAGES_CHANNEL_ID = "messages"
    private const val MESSAGES_CHANNEL_NAME = "Сообщения"

    // Канал «Трансляции»
    private const val BROADCASTS_CHANNEL_ID = "broadcasts"
    private const val BROADCASTS_CHANNEL_NAME = "Трансляции"

    // Теги группировки уведомлений
    private const val MESSAGE_TAG_PREFIX = "message-"
    private const val COMMENT_TAG_PREFIX = "comment-"
    private const val BROADCAST_TAG_PREFIX = "broadcast-"

    // Id уведомления внутри тега (тег + id — полный ключ уведомления)
    private const val NOTIFICATION_ID = 0

    /** Приложение сейчас на экране (MainActivity выставляет в onResume/onPause). */
    @Volatile
    private var isAppVisible: Boolean = false

    /**
     * Запоминает, видно ли приложение на экране: показ уведомлений при
     * открытом приложении — дубль, пользователь видит интерфейс и так.
     */
    fun setAppVisible(visible: Boolean) {
        isAppVisible = visible
    }

    /**
     * Создаёт каналы уведомлений (идемпотентно): вызывается при старте
     * приложения, чтобы каналы появились в настройках системы заранее.
     */
    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val messagesChannel = NotificationChannel(
            MESSAGES_CHANNEL_ID,
            MESSAGES_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Уведомления о новых сообщениях и комментариях"
        }

        val broadcastsChannel = NotificationChannel(
            BROADCASTS_CHANNEL_ID,
            BROADCASTS_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Уведомления о начале трансляций"
        }

        notificationManager.createNotificationChannel(messagesChannel)
        notificationManager.createNotificationChannel(broadcastsChannel)
    }

    /**
     * Показывает уведомление о новом сообщении или комментарии
     * (data-push type=message|comment).
     *
     * Тег группирует уведомления: сообщения заменяются в разрезе канала,
     * комментарии — в разрезе записи.
     */
    fun showMessage(context: Context, data: Map<String, String>) {

        // Приложение на экране — без дублей
        if (isAppVisible) return

        val url = data["url"] ?: return

        // Тег: у сообщений — канал, у комментариев — запись
        val tag = when (data["type"]) {
            "comment" -> COMMENT_TAG_PREFIX + "${data["entityType"]}-${data["entityId"]}"
            else -> MESSAGE_TAG_PREFIX + (data["channelId"] ?: return)
        }

        // Показываем уведомление
        notify(
            context,
            MESSAGES_CHANNEL_ID,
            tag,
            data["title"] ?: "",
            data["body"] ?: "",
            url,
            data["imageUrl"]
        )
    }

    /**
     * Показывает уведомление о начале трансляции (data-push type=broadcast).
     * Тег заменяет повторные уведомления одной трансляции.
     */
    fun showBroadcast(context: Context, data: Map<String, String>) {

        // Приложение на экране — без дублей
        if (isAppVisible) return

        val castId = data["castId"] ?: return

        // Показываем уведомление
        notify(
            context,
            BROADCASTS_CHANNEL_ID,
            BROADCAST_TAG_PREFIX + castId,
            data["title"] ?: "",
            data["body"] ?: "",
            data["url"] ?: "/?broadcastId=$castId",
            data["imageUrl"]
        )
    }

    /**
     * Снимает уведомление входящего звонка и останавливает сервис звонка
     * (data-push type=CALL-CANCEL): звонок принят/отменён/завершён —
     * уведомление не доживает до своего таймера.
     */
    fun cancelCall(context: Context, callId: String) {

        // Отмена относится к другому звонку — текущий не трогаем
        val activeCallId = CallService.activeCallId
        if (!activeCallId.isNullOrEmpty() && !callId.isNullOrEmpty() && activeCallId != callId) return

        // Снимаем уведомление звонка
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(INCOMING_CALL_NOTIFICATION_ID)

        // Останавливаем сервис: он уберёт foreground-уведомление
        context.stopService(Intent(context, CallService::class.java))

        Log.d(TAG, "Уведомление звонка снято")
    }

    /**
     * Показывает уведомление: сначала сразу без картинки, затем обновляет
     * его с большой иконкой после загрузки imageUrl (аватар/обложка).
     */
    private fun notify(
        context: Context,
        channelId: String,
        tag: String,
        title: String,
        body: String,
        url: String,
        image: String?
    ) {

        val builder = buildBuilder(context, channelId, title, body, url)
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Показываем сразу (без картинки) — не ждём загрузку
        notificationManager.notify(tag, NOTIFICATION_ID, builder.build())

        // Догружаем картинку и обновляем уведомление
        if (!image.isNullOrBlank()) {
            Thread {
                try {
                    val bitmap = downloadBitmap(image) ?: return@Thread
                    builder.setLargeIcon(bitmap)
                    notificationManager.notify(tag, NOTIFICATION_ID, builder.build())
                } catch (e: Exception) {
                    Log.e(TAG, "Не удалось загрузить картинку уведомления", e)
                }
            }.start()
        }
    }

    /**
     * Собирает builder уведомления: клик открывает приложение по deep-link
     * url (MainActivity парсит extra «url»).
     */
    private fun buildBuilder(
        context: Context,
        channelId: String,
        title: String,
        body: String,
        url: String
    ): NotificationCompat.Builder {

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("url", url)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            url.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
    }

    /**
     * Скачивает картинку уведомления (аватар/обложка) — вызывается
     * из фонового потока.
     */
    private fun downloadBitmap(url: String): Bitmap? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.instanceFollowRedirects = true
        return try {
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            connection.disconnect()
        }
    }
}
