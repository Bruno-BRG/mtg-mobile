// Measures, at web and phone sizes, whether the top-left chips (log, effects) cover the opponent's piles.
// Usage: node overlap-check.mjs <base url> <table code>
import { chromium } from 'playwright';

const [base, code] = process.argv.slice(2);
const sizes = [
    { name: 'web-1440x900', viewport: { width: 1440, height: 900 } },
    { name: 'web-1920x1080', viewport: { width: 1920, height: 1080 } },
    { name: 'phone-915x412', viewport: { width: 915, height: 412 }, isMobile: true, hasTouch: true, deviceScaleFactor: 2.625 },
    { name: 'phone-844x390', viewport: { width: 844, height: 390 }, isMobile: true, hasTouch: true, deviceScaleFactor: 3 },
];
const browser = await chromium.launch();
for (const size of sizes) {
    const context = await browser.newContext(size);
    const page = await context.newPage();
    await page.goto(`${base}/tables/${code}`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('.stage-plane .stage-zone', { timeout: 60000 });
    await page.waitForTimeout(2000);
    const result = await page.evaluate(() => {
        const box = (el) => el.getBoundingClientRect();
        const chips = [...document.querySelectorAll('.stage-logchip, .stage-effects, [class*="stage-chip"]')]
            .filter((el) => box(el).top < 120 && box(el).width > 0)
            .map((el) => ({ cls: el.className.toString().split(' ')[0], r: box(el) }));
        const piles = [...document.querySelectorAll('.stage-far-side .stage-zone')].map((el) => ({ title: el.title, r: box(el) }));
        const hits = [];
        for (const c of chips)
            for (const p of piles) {
                const x = Math.min(c.r.right, p.r.right) - Math.max(c.r.left, p.r.left);
                const y = Math.min(c.r.bottom, p.r.bottom) - Math.max(c.r.top, p.r.top);
                if (x > 0 && y > 0) hits.push(`${c.cls} over ${p.title}: ${Math.round(x)}x${Math.round(y)} px`);
            }
        return { chips: chips.map((c) => `${c.cls} ${Math.round(c.r.left)}-${Math.round(c.r.right)} x ${Math.round(c.r.top)}-${Math.round(c.r.bottom)}`), piles: piles.map((p) => `${p.title} ${Math.round(p.r.left)}-${Math.round(p.r.right)} x ${Math.round(p.r.top)}-${Math.round(p.r.bottom)}`), hits };
    });
    console.log(size.name, JSON.stringify(result, null, 1));
    await context.close();
}
await browser.close();
