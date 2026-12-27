// Fails when the server still runs a web app older than the one the APK carries: the app's pages would call routes the
// server does not have. Run by the release workflow:
//   node tools/check-server.mjs [server] [text the server's web app must hold]
const server = (process.argv[2] ?? 'https://manaforge.brunorocha.dev.br').replace(/\/+$/, '');
// The newest route the pages use. Change it when a release needs a newer server.
const needed = process.argv[3] ?? '/api/mobile/apk';

async function text(path) {
    const response = await fetch(new URL(path, `${server}/`), { signal: AbortSignal.timeout(60_000) });
    if (!response.ok) throw new Error(`${path}: the server answered ${response.status}`);
    return response.text();
}

const files = (source) => source.match(/assets\/[\w.-]+\.js/g) ?? [];
const seen = new Set();
const waiting = files(await text('/'));
let found = false;
while (waiting.length > 0 && !found) {
    const file = waiting.shift();
    if (seen.has(file)) continue;
    seen.add(file);
    const source = await text(`/${file}`);
    found = source.includes(needed);
    waiting.push(...files(source), ...(source.match(/(?<=["'`]\.\/)[\w.-]+\.js/g) ?? []).map((name) => `assets/${name}`));
}
if (!found) {
    console.error(`::error::O servidor ainda não tem a versão nova do site (${needed}). Faça o Redeploy no Coolify antes.`);
    process.exit(1);
}
console.log(`The server's web app uses ${needed}.`);
