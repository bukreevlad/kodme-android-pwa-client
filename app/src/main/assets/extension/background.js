console.log('[BackgroundJS] loaded');

// Открываем порт напрямую к Android приложению (MainActivity)
const nativePort = browser.runtime.connectNative("kodme_bridge");

// Список активных вкладок (content.js), которые подключились
let contentPorts = [];

// Слушаем сообщения от Kotlin и рассылаем их по всем вкладкам
nativePort.onMessage.addListener((message) => {
    console.log('[BackgroundJS] from android', message);
    contentPorts.forEach(port => {
        try {
            port.postMessage(message);
        } catch (e) {
            console.error('[BackgroundJS] error sending to content', e);
        }
    });
});

nativePort.onDisconnect.addListener(() => {
    console.error('[BackgroundJS] Native port disconnected', browser.runtime.lastError);
});

// Слушаем подключения от контент-скриптов (content.js)
browser.runtime.onConnect.addListener((port) => {
    if (port.name === "content_bg_port") {
        contentPorts.push(port);

        // Пересылаем сообщения от сайта -> в Kotlin
        port.onMessage.addListener((message) => {
            console.log('[BackgroundJS] to android', message);
            nativePort.postMessage(message);
        });

        // Удаляем порт при закрытии вкладки
        port.onDisconnect.addListener(() => {
            contentPorts = contentPorts.filter(p => p !== port);
        });
    }
});

// Загрузки обрабатывает GeckoSession.ContentDelegate в MainActivity.
// Повторный запрос через DownloadManager здесь терял cookies/авторизацию,
// не поддерживал blob: URL и мог создавать дубликаты.
