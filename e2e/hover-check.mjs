// Desktop: hovers a playable land in the hand (its zoom opens), clicks it to play it, and checks the zoom closes once
// the card has left the hand. Usage: node hover-check.mjs <base url> <table code>
import { chromium } from 'playwright';

const [base, code] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
// Optional sign-in, for a server that needs one: HOVER_EMAIL and HOVER_PASSWORD.
if (process.env.HOVER_EMAIL) {
    await page.goto(`${base}/`, { waitUntil: 'domcontentloaded' });
    const status = await page.evaluate(async ([email, password]) => {
        await fetch('/api/auth/me', { credentials: 'same-origin' });
        const xsrf = decodeURIComponent((document.cookie.match(/XSRF-TOKEN=([^;]+)/) || [])[1] || '');
        const r = await fetch('/api/auth/login', {
            method: 'POST',
            credentials: 'same-origin',
            headers: { 'Content-Type': 'application/json', Accept: 'application/json', 'X-XSRF-TOKEN': xsrf },
            body: JSON.stringify({ email, password }),
        });
        return r.status;
    }, [process.env.HOVER_EMAIL, process.env.HOVER_PASSWORD]);
    console.log('sign-in', status);
}
await page.goto(`${base}/tables/${code}`, { waitUntil: 'domcontentloaded' });
await page.waitForSelector('.stage-hand-card', { timeout: 60000 });
await page.waitForTimeout(2000);
const m = await page.evaluate(async (c) => (await (await fetch(`/api/tables/${c}/match`)).json()).match, code);
const handIds = new Set(m.players.find((p) => p.seat === m.seat).hand.map((c) => c.id));
const byCard = new Map();
for (const o of m.prompt?.options ?? []) if (handIds.has(o.card_id)) byCard.set(o.card_id, [...(byCard.get(o.card_id) ?? []), o]);
// A hand card with exactly one play leaves the hand on a single click.
const land = [...byCard.values()].find((options) => options.length === 1 && /play_land|cast/.test(options[0].kind))?.[0];
console.log('playing', land?.label);
if (!land) {
    console.log('no land to play now; prompt', m.prompt?.kind, m.prompt?.title);
    await browser.close();
    process.exit(0);
}
const card = page.locator(`[data-hand-card="${land.card_id}"] .table-card`);
await card.hover();
await page.waitForTimeout(400);
console.log('zoom open while hovering:', await page.locator('.hover-grow').count());
page.on('request', (r) => r.method() === 'POST' && console.log('POST', r.url().replace(base, '')));
page.on('response', (r) => r.request().method() === 'POST' && console.log('  ->', r.status()));
const at = await card.boundingBox();
console.log('element at the card centre:', await page.evaluate(([x, y]) => {
    const el = document.elementFromPoint(x, y);
    return el ? `${el.tagName}.${el.className.toString().slice(0, 60)} in hand card ${el.closest('[data-hand-card]')?.dataset.handCard}` : null;
}, [at.x + at.width / 2, at.y + at.height / 2]));
await card.click();
await page.waitForTimeout(10000);
const inHand = await page.locator(`[data-hand-card="${land.card_id}"]`).count();
console.log('card still in hand:', inHand, '| zoom left on screen:', await page.locator('.hover-grow').count());
await page.screenshot({ path: process.argv[4] ?? 'hover-check.png' });
await browser.close();
