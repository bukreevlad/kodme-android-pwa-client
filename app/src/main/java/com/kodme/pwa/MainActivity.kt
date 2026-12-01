package com.kodme.pwa

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class MainActivity : AppCompatActivity() {

    private lateinit var geckoView: GeckoView
    private lateinit var geckoSession: GeckoSession
    private lateinit var geckoRuntime: GeckoRuntime

    private var canGoBack: Boolean = false
    private val PERMISSION_REQUEST_CODE = 1001
    private var pendingMediaCallback: GeckoSession.PermissionDelegate.MediaCallback? = null
    private var pendingVideoSource: GeckoSession.PermissionDelegate.MediaSource? = null
    private var pendingAudioSource: GeckoSession.PermissionDelegate.MediaSource? = null

    private var activePort: WebExtension.Port? = null

    // Хост приложения (из pwa-config.json через BuildConfig): свои ссылки
    // открываются внутри WebView, остальные — наружу в системный браузер
    private val appHost: String = Uri.parse(BuildConfig.APP_URL).host.orEmpty()

    private var lastTopDp = 0f
    private var lastBottomDp = 0f
    private var lastLeftDp = 0f
    private var lastRightDp = 0f

    private val FILE_PICKER_REQUEST = 2001
    private var pendingFilePrompt: GeckoSession.PromptDelegate.FilePrompt? = null
    private var pendingFileResult: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? = null
    private var pendingCaptureFiles: MutableList<File> = mutableListOf()
    private var pendingDownloadResponse: WebResponse? = null
    private val DOWNLOAD_PERMISSION_REQUEST = 3001
    private val downloadJobs = ConcurrentHashMap<String, Job>()

    private val NOTIFICATIONS_PERMISSION_REQUEST = 4001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.statusBarColor = Color.TRANSPARENT
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }

        geckoView = GeckoView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        setContentView(geckoView)

        geckoSession = GeckoSession()

        val runtimeSettings = org.mozilla.geckoview.GeckoRuntimeSettings.Builder()
            .remoteDebuggingEnabled(true)
            .build()

        geckoRuntime = org.mozilla.geckoview.GeckoRuntime.create(this, runtimeSettings)

        geckoRuntime.webExtensionController
            .ensureBuiltIn(
                "resource://android/assets/extension/",
                "extension@kodme.ru"
            )
            .accept(
                { extension ->
                    Log.d("KodmeBridge", "Extension installed: ${extension?.id}")

                    extension?.setMessageDelegate(
                        object : WebExtension.MessageDelegate {
                            override fun onConnect(port: WebExtension.Port) {
                                Log.d("KodmeBridge", "PORT CONNECTED: ${port.name}")

                                if (port.name != "kodme_bridge") {
                                    Log.d("KodmeBridge", "Ignoring port: ${port.name}")
                                    return
                                }

                                activePort = port

                                port.setDelegate(object : WebExtension.PortDelegate {
                                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                        Log.d("KodmeBridge", "MESSAGE: $message")
                                        handleJsMessage(message)
                                    }

                                    override fun onDisconnect(port: WebExtension.Port) {
                                        Log.d("KodmeBridge", "PORT DISCONNECTED")
                                        if (activePort == port) {
                                            activePort = null
                                        }
                                    }
                                })

                                sendSafeAreaToJs(lastTopDp, lastBottomDp, lastLeftDp, lastRightDp)
                            }
                        },
                        "kodme_bridge"
                    )
                },
                { e ->
                    Log.e("KodmeBridge", "ensureBuiltIn failed", e)
                }
            )

        setupGeckoDelegates()

        geckoSession.open(geckoRuntime)
        geckoView.setSession(geckoSession)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            geckoView.setOnApplyWindowInsetsListener { _, insets ->
                val density = resources.displayMetrics.density

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val statusBars = insets.getInsets(WindowInsets.Type.statusBars())
                    val navigationBars = insets.getInsets(WindowInsets.Type.navigationBars())
                    val displayCutout = insets.getInsets(WindowInsets.Type.displayCutout())
                    val imeBars = insets.getInsets(WindowInsets.Type.ime())

                    lastTopDp = maxOf(statusBars.top, displayCutout.top) / density
                    lastLeftDp = maxOf(statusBars.left, displayCutout.left) / density
                    lastRightDp = maxOf(statusBars.right, displayCutout.right) / density

                    val baseBottom = maxOf(navigationBars.bottom, displayCutout.bottom)
                    lastBottomDp = maxOf(baseBottom, imeBars.bottom) / density
                } else {
                    @Suppress("DEPRECATION")
                    lastTopDp = insets.systemWindowInsetTop / density
                    @Suppress("DEPRECATION")
                    lastLeftDp = insets.systemWindowInsetLeft / density
                    @Suppress("DEPRECATION")
                    lastRightDp = insets.systemWindowInsetRight / density
                    @Suppress("DEPRECATION")
                    lastBottomDp = insets.systemWindowInsetBottom / density
                }

                sendSafeAreaToJs(lastTopDp, lastBottomDp, lastLeftDp, lastRightDp)
                insets
            }
        }

        var url = BuildConfig.APP_URL
        try {
            val appInfo = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
            val manifestUrl = appInfo.metaData?.getString("url")
            if (!manifestUrl.isNullOrEmpty()) {
                url = manifestUrl
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (savedInstanceState == null) {
            handleIntent(intent)
        }

        // Создаём каналы уведомлений заранее — они появятся в настройках системы
        PushNotifications.ensureChannels(this)

        // Запрос разрешения на уведомления (Android 13+): без него нативные
        // уведомления молча не показываются
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATIONS_PERMISSION_REQUEST
            )
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (canGoBack) {
                    geckoSession.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            handleIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        // Приложение на экране — push-уведомления показывать не нужно
        PushNotifications.setAppVisible(true)
    }

    override fun onPause() {
        super.onPause()
        // Приложение ушло с экрана — push-уведомления снова показываем
        PushNotifications.setAppVisible(false)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.getBooleanExtra("isIncomingCall", false)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } else {
                @Suppress("DEPRECATION")
                window.addFlags(
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                )
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        var urlToLoad = ""
        try {
            val appInfo = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
            urlToLoad = appInfo.metaData?.getString("url") ?: BuildConfig.APP_URL
        } catch (e: Exception) {
            e.printStackTrace()
            urlToLoad = BuildConfig.APP_URL
        }

        if (intent.hasExtra("url")) {
            val extraUrl = intent.getStringExtra("url")
            if (!extraUrl.isNullOrEmpty()) {
                urlToLoad = urlToLoad.removeSuffix("/") + extraUrl
            }
        }
        
        geckoSession.loadUri(urlToLoad)
    }
    
    private fun handleJsMessage(message: Any) {
        Log.d("KodmeBridge", "Получено сообщение из JS: $message")
        try {
            val json = when (message) {
                is JSONObject -> message
                is Map<*, *> -> JSONObject(message as Map<*, *>)
                is String -> JSONObject(message)
                else -> JSONObject()
            }

            val type = json.optString("type", json.optString("action"))

            if (type == "INIT") {
                sendSafeAreaToJs(lastTopDp, lastBottomDp, lastLeftDp, lastRightDp)
            } else if (type == "CHANGE_THEME") {
                val isDark = json.optBoolean("isDark", false)
                runOnUiThread {
                    setStatusBarStyle(isDark)
                }
            } else if (type == "VIBRATE") {
                val duration = json.optLong("duration", 100L)
                runOnUiThread {
                    vibratePhone(duration)
                }
            } else if (type == "DOWNLOAD") {
                val downloadUrl = json.optString("url")
                val filename = json.optString("filename", "downloaded_file")
                val mime = json.optString("mime", "*/*")
                startDownloadWithManager(downloadUrl, filename, mime)
            } else if (type == "DOWNLOAD_FILE") {
                val id = json.getString("id")
                val urlString = json.getString("url")
                val fileName = json.getString("fileName")
                val headers = json.optJSONObject("headers") ?: JSONObject()

                val downloadBridge = DownloadBridge(this) { eventId, status, msg, loaded, total ->
                    sendEventToJS(eventId, status, msg, loaded, total)
                }

                downloadJobs.remove(id)?.cancel()
                val job = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
                    try {
                        downloadBridge.downloadFileToDevice(id, urlString, fileName, headers)
                    } finally {
                        downloadJobs.remove(id, coroutineContext[Job])
                    }
                }
                downloadJobs[id] = job
                job.start()
            } else if (type == "CANCEL_DOWNLOAD") {
                val id = json.optString("id")
                downloadJobs.remove(id)?.cancel()
            } else if (type == "GET_PUSH_TOKEN") {
                val reqId = json.optString("reqId", "")
                val pushBridge = PushBridge(this) { id, token, provider, error ->
                    sendPushEventToJS(id, token, provider, error)
                }
                
                CoroutineScope(Dispatchers.IO).launch {
                    pushBridge.getPushToken(reqId)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun sendSafeAreaToJs(top: Float, bottom: Float, left: Float, right: Float) {
        activePort?.let { port ->
            val json = JSONObject().apply {
                put("type", "SAFE_AREA")
                put("top", top)
                put("bottom", bottom)
                put("left", left)
                put("right", right)
            }
            runOnUiThread {
                try {
                    port.postMessage(json)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun sendEventToJS(id: String, status: String, message: String?, loaded: Long, total: Long) {
        val percent = if (total > 0) (loaded * 100 / total).toInt() else 0

        val json = JSONObject().apply {
            put("type", "DOWNLOAD_EVENT")
            put("id", id)
            put("status", status)
            put("message", message ?: "")
            put("loaded", loaded)
            put("total", total)
            put("percent", percent)
        }

        activePort?.let { port ->
            runOnUiThread {
                try {
                    port.postMessage(json)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun vibratePhone(milliseconds: Long) {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
        if (vibrator != null && vibrator.hasVibrator()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(android.os.VibrationEffect.createOneShot(milliseconds, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(milliseconds)
            }
        }
    }

    private fun setStatusBarStyle(isDarkTheme: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController
            if (controller != null) {
                if (isDarkTheme) {
                    controller.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
                } else {
                    controller.setSystemBarsAppearance(
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    )
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val decorView = window.decorView
            @Suppress("DEPRECATION")
            var flags = decorView.systemUiVisibility
            flags = if (isDarkTheme) {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = flags
        }
    }

    private fun sendPushEventToJS(reqId: String, token: String?, provider: String, error: String?) {
        val json = JSONObject().apply {
            put("type", "PUSH_TOKEN_RESULT")
            put("reqId", reqId)
            put("token", token ?: "")
            put("provider", provider)
            put("error", error ?: "")
        }

        activePort?.let { port ->
            runOnUiThread {
                try {
                    port.postMessage(json)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun setupGeckoDelegates() {
        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                // The body belongs to the app after this callback. Disable the
                // per-read timeout because downloads may legitimately be slow.
                response.setReadTimeoutMillis(0)
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingDownloadResponse?.body?.close()
                    pendingDownloadResponse = response
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
                        DOWNLOAD_PERMISSION_REQUEST
                    )
                    return
                }
                saveExternalResponse(response)
            }
        }

        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny>? {
                val url = request.uri

                if (url.startsWith("javascript:") ||
                    url.startsWith("about:") ||
                    url.startsWith("data:") ||
                    url.startsWith("blob:")) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }

                // Домен приложения и его поддомены — внутри, остальное наружу
                val host = Uri.parse(url).host.orEmpty()
                if (host.isNotEmpty() && (host == appHost || host.endsWith(".$appHost"))) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW)
                }

                if (url.startsWith("http://") || url.startsWith("https://")) {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        startActivity(intent)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }

                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession>? {
                session.loadUri(uri)
                return GeckoResult.fromValue(session)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                this@MainActivity.canGoBack = canGoBack
            }
        }

        geckoSession.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                permission: GeckoSession.PermissionDelegate.ContentPermission
            ): GeckoResult<Int>? {
                if (permission.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ||
                    permission.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE) {
                    return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
                }
                return super.onContentPermissionRequest(session, permission)
            }

            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
                callback: GeckoSession.PermissionDelegate.MediaCallback
            ) {
                val permissionsToRequest = mutableListOf<String>()

                val hasCamera = ContextCompat.checkSelfPermission(this@MainActivity, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                val hasMic = ContextCompat.checkSelfPermission(this@MainActivity, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

                if (!video.isNullOrEmpty() && !hasCamera) {
                    permissionsToRequest.add(android.Manifest.permission.CAMERA)
                }
                if (!audio.isNullOrEmpty() && !hasMic) {
                    permissionsToRequest.add(android.Manifest.permission.RECORD_AUDIO)
                }

                if (permissionsToRequest.isNotEmpty()) {
                    pendingMediaCallback = callback
                    pendingVideoSource = video?.firstOrNull()
                    pendingAudioSource = audio?.firstOrNull()

                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        permissionsToRequest.toTypedArray(),
                        PERMISSION_REQUEST_CODE
                    )
                } else {
                    val vSource = if (hasCamera) video?.firstOrNull() else null
                    val aSource = if (hasMic) audio?.firstOrNull() else null
                    callback.grant(vSource, aSource)
                }
            }
        }

        geckoSession.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                pendingFilePrompt = prompt
                pendingFileResult = result
                pendingCaptureFiles.clear()

                // Токены accept бывают расширениями (".pdf"), а не MIME —
                // нормализуем и определяем категорию запроса
                val types = normalizeMimeTypes(prompt.mimeTypes)
                val category = singleMimeCategory(types)

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)

                    // Базовый тип — категория запроса (image/* и т.п.): система
                    // открывает пикер картинок с живой камерой; при смешанных
                    // типах — "*/*" (иначе chooser не найдёт приложений).
                    // Фильтрация — через нормализованные типы ниже
                    type = if (category != null) "$category/*" else "*/*"

                    if (types.isNotEmpty()) {
                        putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
                    }

                    putExtra(
                        Intent.EXTRA_ALLOW_MULTIPLE,
                        prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE
                    )
                }

                try {
                    val chooser = Intent.createChooser(intent, "Выберите файл")

                    // Плитка съёмки в chooser — страховка для устройств, где
                    // пикер не показывает камеру; категория решает, что показать
                    val captureIntents = buildCaptureIntents(types)
                    if (captureIntents.isNotEmpty()) {
                        chooser.putParcelableArrayListExtra(
                            Intent.EXTRA_INITIAL_INTENTS,
                            ArrayList(captureIntents)
                        )
                    }

                    startActivityForResult(chooser, FILE_PICKER_REQUEST)
                } catch (e: Exception) {
                    result.complete(prompt.dismiss())
                    pendingFilePrompt = null
                    pendingFileResult = null
                }

                return result
            }
        }
    }

    // Приводит токены accept из FilePrompt к MIME-типам: канонические (с "/") остаются
    // как есть, расширения (".pdf", "*.pdf") переводятся через MimeTypeMap, неизвестные отбрасываются
    private fun normalizeMimeTypes(rawTypes: Array<String>?): List<String> {
        if (rawTypes.isNullOrEmpty()) return emptyList()
        val map = MimeTypeMap.getSingleton()
        return rawTypes
            .mapNotNull { raw ->
                val token = raw.trim().lowercase(Locale.ROOT)
                when {
                    token.isEmpty() -> null
                    token.contains("/") -> token
                    else -> map.getMimeTypeFromExtension(token.removePrefix("*.").removePrefix("."))
                }
            }
            .distinct()
    }

    // Категория запроса ("image", "video", "audio"), если все типы — одной
    // категории; иначе null (смешанный запрос)
    private fun singleMimeCategory(types: List<String>): String? {
        val categories = types.map { it.substringBefore("/") }.distinct()
        if (categories.size != 1) return null
        val category = categories[0]
        return if (category == "image" || category == "video" || category == "audio") category else null
    }

    // Интенты съёмки для плиток chooser: категория accept решает, что показать
    // (камера, видеокамера, диктофон); на каждый интент — свой временный файл
    private fun buildCaptureIntents(types: List<String>): List<Intent> {
        val intents = mutableListOf<Intent>()
        val hasImage = types.any { it.startsWith("image/") }
        val hasVideo = types.any { it.startsWith("video/") }
        val hasAudio = types.any { it.startsWith("audio/") }

        if (hasImage) buildCaptureIntent(MediaStore.ACTION_IMAGE_CAPTURE, ".jpg")?.let { intents.add(it) }
        if (intents.size < 2 && hasVideo) buildCaptureIntent(MediaStore.ACTION_VIDEO_CAPTURE, ".mp4")?.let { intents.add(it) }
        if (intents.size < 2 && hasAudio) intents.add(Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION))

        return intents
    }

    // Интент съёмки с записью во временный файл кэша через FileProvider: без
    // EXTRA_OUTPUT камера вернёт только уменьшенную копию снимка
    private fun buildCaptureIntent(action: String, suffix: String): Intent? {
        return try {
            val file = File.createTempFile("capture_", suffix, cacheDir)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            pendingCaptureFiles.add(file)
            Intent(action).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        } catch (e: Exception) {
            Log.e("KodmePWA", "Capture intent failed", e)
            null
        }
    }

    // Подтверждение промпта файлом съёмки (камера пишет в свой файл, без URI
    // в результате) или снятие промпта, если снимка нет
    private fun confirmCaptureOrDismiss(
        prompt: GeckoSession.PromptDelegate.FilePrompt
    ): GeckoSession.PromptDelegate.PromptResponse {
        // Плиток несколько, пишет только выбранная — берём непустой файл
        val captureFile = pendingCaptureFiles.firstOrNull { it.exists() && it.length() > 0L }
        pendingCaptureFiles.clear()

        if (captureFile != null) {
            return prompt.confirm(this@MainActivity, Uri.fromFile(captureFile))
        }

        return prompt.dismiss()
    }

    private fun saveExternalResponse(response: WebResponse) {
        val body = response.body
        if (body == null) {
            Toast.makeText(this, "Не удалось получить содержимое файла", Toast.LENGTH_SHORT).show()
            return
        }

        val fileName = getDownloadFileName(response)
        val mimeType = response.headers.entries.firstOrNull {
            it.key.equals("Content-Type", ignoreCase = true)
        }?.value?.substringBefore(';')?.trim()
        val contentLength = response.headers.entries.firstOrNull {
            it.key.equals("Content-Length", ignoreCase = true)
        }?.value?.toLongOrNull() ?: -1L

        Toast.makeText(this, "Скачивание: $fileName", Toast.LENGTH_SHORT).show()
        val downloadBridge = DownloadBridge(this) { _, status, message, _, _ ->
            if (status == "SUCCESS" || status == "ERROR") {
                runOnUiThread {
                    val text = if (status == "SUCCESS") {
                        "Файл сохранён в Downloads"
                    } else {
                        "Ошибка скачивания: ${message ?: "неизвестная ошибка"}"
                    }
                    Toast.makeText(this, text, Toast.LENGTH_LONG).show()
                }
            }
        }
        CoroutineScope(Dispatchers.IO).launch {
            downloadBridge.saveStreamToDownloads(
                id = UUID.randomUUID().toString(),
                input = body,
                fileName = fileName,
                mimeType = mimeType,
                contentLength = contentLength
            )
        }
    }

    private fun getDownloadFileName(response: WebResponse): String {
        val disposition = response.headers.entries.firstOrNull {
            it.key.equals("Content-Disposition", ignoreCase = true)
        }?.value

        val encodedName = disposition
            ?.let { Regex("""filename\*\s*=\s*(?:UTF-8'')?([^;]+)""", RegexOption.IGNORE_CASE).find(it) }
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.trim('"')
        if (!encodedName.isNullOrBlank()) {
            try {
                return URLDecoder.decode(encodedName, StandardCharsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
            }
        }

        val plainName = disposition
            ?.let { Regex("""filename\s*=\s*(?:"([^"]+)"|([^;]+))""", RegexOption.IGNORE_CASE).find(it) }
            ?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }
            ?.trim()
        if (!plainName.isNullOrBlank()) return plainName

        return try {
            Uri.parse(response.uri).lastPathSegment
                ?.takeIf { it.isNotBlank() }
                ?.let { Uri.decode(it) }
                ?: "download_${System.currentTimeMillis()}"
        } catch (_: Exception) {
            "download_${System.currentTimeMillis()}"
        }
    }

    private fun startDownloadWithManager(url: String, fileName: String, mime: String) {
        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription("Скачивание файла...")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                setMimeType(mime)
            }
            val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(this, "Загрузка началась...", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e("KodmePWA", "Download failed", e)
            Toast.makeText(this, "Ошибка скачивания", Toast.LENGTH_SHORT).show()
        }
    }

    // НОВАЯ ФУНКЦИЯ: Обходим ограничение GeckoView, копируя контент во временный file://
    private fun copyContentUriToTempFile(uri: Uri): Uri? {
        try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            var fileName = "upload_${System.currentTimeMillis()}"
            val cursor = contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (nameIndex != -1) {
                        val originalName = it.getString(nameIndex)
                        if (!originalName.isNullOrBlank()) {
                            fileName = originalName
                        }
                    }
                }
            }
            val tempFile = java.io.File(cacheDir, fileName)
            val outputStream = java.io.FileOutputStream(tempFile)
            inputStream.use { input ->
                outputStream.use { output ->
                    input.copyTo(output)
                }
            }
            return Uri.fromFile(tempFile)
        } catch (e: Exception) {
            Log.e("KodmePWA", "Error copying file to cache", e)
            return null
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            val callback = pendingMediaCallback ?: return

            val cameraGranted = ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            val audioGranted = ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

            val videoToGrant = if (cameraGranted) pendingVideoSource else null
            val audioToGrant = if (audioGranted) pendingAudioSource else null

            if (videoToGrant != null || audioToGrant != null) {
                callback.grant(videoToGrant, audioToGrant)
            } else {
                callback.reject()
            }

            pendingMediaCallback = null
            pendingVideoSource = null
            pendingAudioSource = null
        } else if (requestCode == DOWNLOAD_PERMISSION_REQUEST) {
            val response = pendingDownloadResponse
            pendingDownloadResponse = null
            if (response != null) {
                val granted = grantResults.isNotEmpty() &&
                    grantResults[0] == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    saveExternalResponse(response)
                } else {
                    response.body?.close()
                    Toast.makeText(
                        this,
                        "Без доступа к хранилищу файл сохранить нельзя",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    override fun onDestroy() {
        downloadJobs.values.forEach { it.cancel() }
        downloadJobs.clear()
        pendingDownloadResponse?.body?.close()
        pendingDownloadResponse = null
        super.onDestroy()
    }

    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == FILE_PICKER_REQUEST) {
            val prompt = pendingFilePrompt
            val result = pendingFileResult

            if (prompt != null && result != null) {
                if (resultCode == RESULT_OK && data != null) {
                    val uris = mutableListOf<Uri>()

                    if (data.clipData != null) {
                        val clip = data.clipData!!
                        for (i in 0 until clip.itemCount) {
                            uris.add(clip.getItemAt(i).uri)
                        }
                    } else if (data.data != null) {
                        uris.add(data.data!!)
                    }

                    if (uris.isNotEmpty()) {
                        // ОШИБКА GECKOVIEW: Он не принимает content:// URI. 
                        // ИСПОЛЬЗУЕМ ВОРКАРАУНД: Копируем файлы в cacheDir и отдаем file:// URI.
                        CoroutineScope(Dispatchers.IO).launch {
                            val fileUris = uris.mapNotNull { uri ->
                                copyContentUriToTempFile(uri)
                            }.toTypedArray()

                            withContext(Dispatchers.Main) {
                                if (fileUris.isNotEmpty()) {
                                    result.complete(prompt.confirm(this@MainActivity, fileUris))
                                } else {
                                    result.complete(prompt.dismiss())
                                }
                            }
                        }
                    } else {
                        result.complete(confirmCaptureOrDismiss(prompt))
                    }
                } else {
                    result.complete(confirmCaptureOrDismiss(prompt))
                }
            } else {
                // Если данные потеряны (activity была пересоздана), сбрасываем состояние
                pendingFilePrompt = null
                pendingFileResult = null
            }
        }
    }
}
