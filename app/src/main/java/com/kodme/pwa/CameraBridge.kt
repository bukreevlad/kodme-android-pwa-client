package com.kodme.pwa

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject

class CameraBridge(private val context: Context) {

    @JavascriptInterface
    fun getNativeCameras(): String {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val jsonArray = JSONArray()

        try {
            for (cameraId in cameraManager.cameraIdList) {
                val characteristics = cameraManager.getCameraCharacteristics(cameraId)
                val jsonObject = JSONObject()
                
                // Направление камеры: 0 - BACK (основная), 1 - FRONT (фронталка), 2 - EXTERNAL
                val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
                
                // Фокусное расстояние (поможет отличить ультраширик от телевика)
                val focalLengths = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val focalLength = focalLengths?.firstOrNull() ?: 0.0f

                jsonObject.put("nativeId", cameraId)
                jsonObject.put("facing", when(facing) {
                    CameraCharacteristics.LENS_FACING_BACK -> "back"
                    CameraCharacteristics.LENS_FACING_FRONT -> "user"
                    else -> "external"
                })
                jsonObject.put("focalLength", focalLength)
                
                // Добавляем понятную метку в зависимости от фокусного расстояния
                val label = when {
                    facing == CameraCharacteristics.LENS_FACING_FRONT -> "Front Camera"
                    focalLength < 2.5f -> "Ultra-Wide Camera"
                    focalLength > 6.0f -> "Telephoto Camera"
                    else -> "Main Camera"
                }
                jsonObject.put("label", "$label (ID: $cameraId)")

                jsonArray.put(jsonObject)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return jsonArray.toString()
    }
}