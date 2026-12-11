// Opens an event stream with a raw socket and prints when each piece of bytes arrives.
// Usage: node raw-stream.mjs <port> <path> <cookie> [seconds]
import net from 'node:net';

const [port, path, cookie, seconds = '10'] = process.argv.slice(2);
const t0 = Date.now();
const socket = net.connect(Number(port), '127.0.0.1', () => {
    socket.write(`GET ${path} HTTP/1.1\r\nHost: 127.0.0.1:${port}\r\nAccept: text/event-stream\r\nCookie: ${cookie}\r\n\r\n`);
});
let total = 0;
socket.on('data', (chunk) => {
    total += chunk.length;
    const text = chunk.toString('utf8');
    console.log(`${String(Date.now() - t0).padStart(6)} ms  +${chunk.length} B (total ${total})  ${JSON.stringify(text.slice(0, 60))}`);
});
setTimeout(() => {
    socket.destroy();
    process.exit(0);
}, Number(seconds) * 1000);
