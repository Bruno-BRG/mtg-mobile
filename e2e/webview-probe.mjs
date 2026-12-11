// Runs a snippet in the app's WebView over raw DevTools protocol
// (adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>).
// Usage: node webview-probe.mjs "<js expression>"   |   node webview-probe.mjs reload
const expr = process.argv[2] ?? 'location.href';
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

if (expr === 'reload') {
    await send('Page.reload', { ignoreCache: true });
    await new Promise((r) => setTimeout(r, 15000));
    console.log('reloaded');
} else {
    const res = await send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true });
    console.log(JSON.stringify(res.result?.result?.value ?? res.result ?? res, null, 1));
}
ws.close();
