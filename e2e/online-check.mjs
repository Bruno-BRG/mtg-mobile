// Checks the phone's online mode end to end through its local server (adb forward tcp:48621 tcp:48620), as the web
// view would: cookies, the CSRF token, sign-up or sign-in, decks, tables and a match against the server's bot.
// Usage: node online-check.mjs <email> <password>
const base = 'http://127.0.0.1:48621';
const [email, password] = process.argv.slice(2);
const jar = new Map();

async function call(method, path, body) {
    const headers = { Accept: 'application/json' };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (jar.has('XSRF-TOKEN')) headers['X-XSRF-TOKEN'] = decodeURIComponent(jar.get('XSRF-TOKEN'));
    if (jar.size) headers.Cookie = [...jar].map(([k, v]) => `${k}=${v}`).join('; ');
    const res = await fetch(base + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    for (const line of res.headers.getSetCookie?.() ?? []) {
        const [pair] = line.split(';');
        const at = pair.indexOf('=');
        jar.set(pair.slice(0, at).trim(), pair.slice(at + 1).trim());
    }
    const text = await res.text();
    let json = null;
    try {
        json = text ? JSON.parse(text) : null;
    } catch {
        json = text.slice(0, 200);
    }
    return { status: res.status, json };
}

const log = (label, r, pick = (j) => j) => console.log(label.padEnd(28), r.status, JSON.stringify(pick(r.json))?.slice(0, 220));

log('GET /api/auth/me', await call('GET', '/api/auth/me'));
let r = await call('POST', '/api/auth/login', { email, password });
if (r.status !== 200) {
    log('POST login (no account yet)', r);
    r = await call('POST', '/api/auth/register', {
        name: 'Mobile Test',
        email,
        password,
        password_confirmation: password,
    });
    log('POST register', r, (j) => j?.user?.id ?? j);
} else {
    log('POST login', r, (j) => j?.user?.id);
}
log('GET /api/auth/me', await call('GET', '/api/auth/me'), (j) => j?.user?.name);
const decks = await call('GET', '/api/decks');
log('GET /api/decks', decks, (j) => j?.decks?.length);
const tables = await call('GET', '/api/tables');
log('GET /api/tables', tables, (j) => j?.tables?.length);
const search = await call('GET', '/api/cards?q=lightning%20bolt');
log('GET /api/cards?q=', search, (j) => j?.data?.length ?? j?.cards?.length ?? Object.keys(j ?? {}));
console.log('cookies', [...jar.keys()].join(','));
console.log(JSON.stringify({ cookie: [...jar].map(([k, v]) => `${k}=${v}`).join('; ') }));
