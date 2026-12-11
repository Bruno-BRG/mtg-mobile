// Opens a table at a phone's landscape size with touch, taps a card on the battlefield that has no action, and
// screenshots the card inspector it opens. Usage: node inspector-check.mjs <base url> <table code> <out.png>
import { chromium } from 'playwright';

const [base, code, out] = process.argv.slice(2);
const browser = await chromium.launch();
const context = await browser.newContext({
    viewport: { width: 915, height: 412 },
    deviceScaleFactor: 2.625,
    isMobile: true,
    hasTouch: true,
});
const page = await context.newPage();
await page.goto(`${base}/tables/${code}`, { waitUntil: 'domcontentloaded' });
await page.waitForSelector('.stage-plane .table-card[data-side="far"]', { timeout: 60000 });
await page.waitForTimeout(2500);
const card = page.locator('.stage-plane .table-card[data-side="far"]').first();
const box = await card.boundingBox();
await page.touchscreen.tap(box.x + box.width / 2, box.y + box.height / 2);
await page.waitForTimeout(1500);
const shown = await page.evaluate(() => {
    const el = document.querySelector('.card-inspector-card');
    return el ? el.getBoundingClientRect().toJSON() : null;
});
console.log('inspector card', JSON.stringify(shown));
await page.screenshot({ path: out });
await browser.close();
