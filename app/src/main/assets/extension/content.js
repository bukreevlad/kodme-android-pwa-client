console.log('[ContentJS] loaded');

window.__KODME_BRIDGE__ = true;

// Подключаемся к фоновому скрипту (background.js)
const bgPort = browser.runtime.connect({ name: 'content_bg_port' });
console.log('[ContentJS] connected to background');

// Получаем сообщения из фона (от Android) и кидаем на страницу
bgPort.onMessage.addListener((message) => {
    window.postMessage({
        direction: 'from-app-to-page',
        payload: message
    }, '*');
});

// Получаем сообщения со страницы и кидаем в фон
window.addEventListener('message', (event) => {
    if (event.source !== window) return;
    const data = event.data;
    if (!data || data.direction !== 'from-page-to-app') return;

    // НОВОЕ: Ждем пинг от сайта, что он готов слушать, и отвечаем BRIDGE_READY
    if (data.payload && data.payload.type === 'PAGE_READY') {
        console.log('[ContentJS] Услышал PAGE_READY от сайта, отправляю BRIDGE_READY');
        window.postMessage({
            direction: 'from-app-to-page',
            payload: { type: 'BRIDGE_READY' }
        }, '*');
        return;
    }

    try {
        bgPort.postMessage(data.payload);
    } catch (e) {
        console.error('[ContentJS] bgPort postMessage error:', e);
    }
});