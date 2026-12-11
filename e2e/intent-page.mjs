// Serves the page the server shows in the phone's browser after a Google sign-in begun by the app (the markup of
// GoogleOAuthSuccessHandler.backToApp), so the browser-to-app hand-off can be tried without a Google account.
// Usage: node intent-page.mjs [port]   then: adb reverse tcp:<port> tcp:<port>, and open http://127.0.0.1:<port>/ in Chrome.
import http from 'node:http';

const port = Number(process.argv[2] ?? 8099);
const link = 'intent://auth?code=test-code#Intent;scheme=manaforge;package=com.manaforge.mobile;end';
const page = `<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>ManaForge</title>
<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#0e0e10;color:#ededef;font:16px/1.5 system-ui,sans-serif;text-align:center}
a{display:inline-block;margin-top:16px;padding:12px 20px;border-radius:10px;background:#d9b26a;color:#17120a;font-weight:700;text-decoration:none}</style></head>
<body><main><p>Signed in with Google.</p><a href="${link}">Back to ManaForge</a></main>
<script>location.replace("${link}")</script></body></html>`;

http.createServer((request, response) => {
    response.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    response.end(page);
}).listen(port, '127.0.0.1', () => console.log(`serving on ${port}`));
