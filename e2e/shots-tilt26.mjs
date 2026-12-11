// Drives the local match over HTTP until both seats have permanents, then screenshots the table
// at web size and at phone landscape sizes. Usage: node shots-tilt26.mjs [table code]
import { chromium } from 'playwright';
import { mkdirSync } from 'node:fs';

const base = 'http://127.0.0.1:48620';
const code = process.argv[2] ?? 'LUHWL7';
const out = 'C:/dev/pessoal/mtg-mobile/build/shots-tilt26';
mkdirSync(out, { recursive: true });

const api = async (path, init) => {
    const res = await fetch(base + path, { headers: { 'Content-Type': 'application/json' }, ...init });
    return { status: res.status, body: await res.json().catch(() => null) };
};
const getMatch = async () => (await api(`/api/tables/${code}/match`)).body?.match;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

let m = await getMatch();
if (!m) {
    const started = await api(`/api/tables/${code}/start`, { method: 'POST' });
    console.log('start', started.status);
    m = await getMatch();
}
console.log('match', m?.status, 'bf', m?.players?.map((p) => p.battlefield.length));

const used = new Set();
const deadline = Date.now() + 150000;
let steps = 0;
while (Date.now() < deadline && steps < 600) {
    m = await getMatch();
    if (!m || m.finished) break;
    const bf = m.players.map((p) => p.battlefield.length);
    if (bf[0] >= 2 && bf[1] >= 2) break;
    const p = m.prompt;
    if (!p || p.seat !== 0) {
        await sleep(250);
        continue;
    }
    const key = `${m.turn}|${m.phase}|${p.prompt_id}`;
    const opts = p.options.filter((o) => o.kind !== 'full_control');
    const opt =
        opts.find((o) => o.kind === 'keep') ??
        opts.find((o) => !used.has(`${key}|${o.label}`)) ??
        opts[opts.length - 1] ??
        p.options[0];
    if (!opt) {
        await sleep(250);
        continue;
    }
    used.add(`${key}|${opt.label}`);
    steps++;
    const res = await api(`/api/tables/${code}/match/choices`, {
        method: 'POST',
        body: JSON.stringify({ revision: p.revision, prompt_id: p.prompt_id, option_id: opt.id }),
    });
    if (res.status >= 400) await sleep(400);
}
m = await getMatch();
console.log(
    'after drive',
    m?.status,
    'turn',
    m?.turn,
    JSON.stringify(m?.players?.map((p) => ({ seat: p.seat, bf: p.battlefield.length, hand: p.hand.length }))),
    'steps',
    steps,
);

const browser = await chromium.launch();

async function shot(name, opts) {
    const ctx = await browser.newContext(opts);
    const page = await ctx.newPage();
    await page.goto(`${base}/tables/${code}`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.stage-plane .table-card', { timeout: 60000 }).catch(() => {});
    await page.waitForTimeout(3000);
    await page.screenshot({ path: `${out}/${name}.png` });
    console.log('shot', name);
    await ctx.close();
}

await shot('web-1440x900', { viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
await shot('phone-844x390', {
    viewport: { width: 844, height: 390 },
    deviceScaleFactor: 1,
    isMobile: true,
    hasTouch: true,
});
await shot('phone-640x360', {
    viewport: { width: 640, height: 360 },
    deviceScaleFactor: 1,
    isMobile: true,
    hasTouch: true,
});
await browser.close();
console.log('done');
