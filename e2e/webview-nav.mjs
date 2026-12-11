// Navigates the app's WebView (DevTools on 127.0.0.1:9222) to a URL, injecting a stylesheet into every new document
// first. Usage: node webview-nav.mjs <url> [css]
const [url, css = ''] = process.argv.slice(2);
const pages = await (await fetch('http://127.0.0.1:9222/json')).json();
const ws = new WebSocket(pages.find((p) => p.type === 'page').webSocketDebuggerUrl);
await new Promise((ok, fail) => {
    ws.onopen = ok;
    ws.onerror = fail;
});
let id = 0;
const pending = new Map();
ws.onmessage = (e) => {
    const msg = JSON.parse(e.data);
    if (msg.id && pending.has(msg.id)) {
        pending.get(msg.id)(msg);
        pending.delete(msg.id);
    }
};
const send = (method, params = {}) =>
    new Promise((ok) => {
        const n = ++id;
        pending.set(n, ok);
        ws.send(JSON.stringify({ id: n, method, params }));
    });
await send('Page.enable');
if (css) {
    const source = `document.addEventListener('DOMContentLoaded', () => { const s = document.createElement('style'); s.textContent = ${JSON.stringify(css)}; document.head.appendChild(s); });`;
    await send('Page.addScriptToEvaluateOnNewDocument', { source });
}
console.log(JSON.stringify((await send('Page.navigate', { url })).result));
ws.close();
