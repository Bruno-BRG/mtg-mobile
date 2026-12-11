// Reloads the app's WebView with DevTools network tracing on and reports the event streams it opens, their answers
// and every server-sent event, then (optionally) answers a prompt on the server to see whether the page hears it.
// Usage: node webview-network.mjs <seconds> [table code] [cookie]
const [seconds = '20', code, cookie] = process.argv.slice(2);
const pages = await (await fetch('http://127.0.0.1:9222/json')).json();
const ws = new WebSocket(pages.find((p) => p.type === 'page').webSocketDebuggerUrl);
await new Promise((ok, fail) => {
    ws.onopen = ok;
    ws.onerror = fail;
});
let id = 0;
const t0 = Date.now();
const at = () => String(Date.now() - t0).padStart(6) + ' ms';
const urls = new Map();
ws.onmessage = (e) => {
    const msg = JSON.parse(e.data);
    const p = msg.params;
    switch (msg.method) {
        case 'Network.requestWillBeSent':
            urls.set(p.requestId, p.request.url);
            if (/stream/.test(p.request.url)) console.log(at(), 'open   ', p.request.url.replace('http://127.0.0.1:48620', ''));
            break;
        case 'Network.responseReceived':
            if (/stream/.test(p.response.url)) console.log(at(), 'answer ', p.response.status, p.response.url.replace('http://127.0.0.1:48620', ''), JSON.stringify(p.response.headers));
            break;
        case 'Network.requestWillBeSentExtraInfo':
            if (/stream/.test(urls.get(p.requestId) ?? '')) console.log(at(), 'reqhdr ', JSON.stringify(p.headers));
            break;
        case 'Network.dataReceived':
            if (/stream/.test(urls.get(p.requestId) ?? '')) console.log(at(), 'bytes  ', p.dataLength, p.encodedDataLength, (urls.get(p.requestId) ?? '').replace('http://127.0.0.1:48620', ''));
            break;
        case 'Network.eventSourceMessageReceived':
            console.log(at(), 'event  ', p.eventName, (urls.get(p.requestId) ?? '').replace('http://127.0.0.1:48620', ''), p.data.length, 'B');
            break;
        case 'Network.loadingFailed':
            if (/stream/.test(urls.get(p.requestId) ?? '')) console.log(at(), 'failed ', urls.get(p.requestId), p.errorText);
            break;
        case 'Runtime.consoleAPICalled':
            if (p.type === 'error' || p.type === 'warning') console.log(at(), 'console', p.type, p.args.map((a) => a.value ?? a.description).join(' ').slice(0, 200));
            break;
        case 'Runtime.exceptionThrown':
            console.log(at(), 'exception', p.exceptionDetails.exception?.description?.slice(0, 200));
            break;
    }
};
const send = (method, params = {}) => ws.send(JSON.stringify({ id: ++id, method, params }));
send('Network.enable');
send('Runtime.enable');
send('Page.reload', { ignoreCache: false });
if (code && cookie) {
    setTimeout(async () => {
        const { execFileSync } = await import('node:child_process');
        console.log(at(), 'answering a prompt on the server');
        console.log(execFileSync('node', ['choose.mjs', 'http://127.0.0.1:8080', code, cookie, 'pass,no_attack,no_block,keep'], { encoding: 'utf8' }).trim());
    }, 9000);
}
setTimeout(() => {
    ws.close();
    process.exit(0);
}, Number(seconds) * 1000);
