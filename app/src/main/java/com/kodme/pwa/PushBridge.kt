package com.kodme.pwa

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import com.google.firebase.messaging.FirebaseMessaging
import com.huawei.hms.aaid.HmsInstanceId
import com.huawei.hms.api.HuaweiApiAvailability
import com.huawei.hms.api.ConnectionResult

class PushBridge(
    private val context: Context,
    private val onTokenReceived: (reqId: String, token: String?, provider: String, error: String?) -> Unit
) {
    suspend fun getPushToken(reqId: String) {
        withContext(Dispatchers.IO) {
            try {
                // 1. Сначала проверяем наличие Huawei Mobile Services (HMS)
                if (isHmsAvailable()) {
                    Log.d("PushBridge", "HMS is available, fetching Huawei token...")
                    val appId = com.huawei.agconnect.config.AGConnectServicesConfig.fromContext(context).getString("client/app_id")
                    
                    // Оставляем только реальный вызов токена
                    val token = HmsInstanceId.getInstance(context).getToken(appId, "HCM")
                    onTokenReceived(reqId, token, "hms", null)
                    
                    return@withContext
                }

                // 2. Если Huawei сервисов нет, обращаемся к Google FCM
                Log.d("PushBridge", "Fetching FCM token...")
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                     if (!task.isSuccessful) {
                         Log.e("PushBridge", "FCM token failed", task.exception)
                         onTokenReceived(reqId, null, "fcm", task.exception?.message)
                         return@addOnCompleteListener
                     }
                     // Передаем реальный токен из task.result
                     onTokenReceived(reqId, task.result, "fcm", null)
                }

                // Заглушку val token = "google_token_stub" и синхронный onTokenReceived удаляем,
                // так как addOnCompleteListener отрабатывает асинхронно.

            } catch (e: Exception) {
                Log.e("PushBridge", "Error getting token", e)
                onTokenReceived(reqId, null, "unknown", e.message)
            }
        }
    }

    private fun isHmsAvailable(): Boolean {
        return try {
             val api = HuaweiApiAvailability.getInstance()
             val result = api.isHuaweiMobileServicesAvailable(context)
             result == ConnectionResult.SUCCESS
        } catch (e: Exception) {
             false
        }
        // Заглушка "return false" здесь удалена, так как блок try-catch 
        // уже возвращает Boolean и лишний return вызывал бы предупреждение Unreachable code.
    }
}