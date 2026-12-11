// Opens the app's local server at the screen shapes phones and tablets have, and checks the table fits each one:
// no page scroll, the board inside the screen, the phone's status chip inside the safe area.
// Usage: node screens.mjs <base url> <table code> [out dir]
import { chromium } from 'playwright';
import { mkdirSync, writeFileSync } from 'node:fs';

const base = process.argv[2] ?? 'http://127.0.0.1:48620';
const code = process.argv[3];
const out = process.argv[4] ?? 'screens';
mkdirSync(out, { recursive: true });

// CSS pixels, landscape first: phones are always played sideways (tablets may turn).
const SHAPES = [
    { name: 'phone-16x9', width: 640, height: 360, mobile: true },
    { name: 'phone-19.5x9', width: 844, height: 390, mobile: true },
    { name: 'phone-20x9', width: 915, height: 412, mobile: true },
    { name: 'phone-21x9', width: 960, height: 411, mobile: true },
    { name: 'fold-cover-23x9', width: 904, height: 352, mobile: true },
    { name: 'fold-open', width: 1104, height: 884, mobile: true },
    { name: 'tablet-4x3', width: 1024, height: 768, mobile: true },
    { name: 'tablet-16x10', width: 1280, height: 800, mobile: true },
    { name: 'tablet-portrait', width: 800, height: 1280, mobile: true },
];

const browser = await chromium.launch();
const report = [];
for (const shape of SHAPES) {
    const context = await browser.newContext({
        viewport: { width: shape.width, height: shape.height },
        deviceScaleFactor: 1,
        isMobile: shape.mobile,
        hasTouch: true,
    });
    const page = await context.newPage();
    const errors = [];
    page.on('pageerror', (error) => errors.push(String(error)));

    await page.goto(base + '/', { waitUntil: 'networkidle' });
    await page.screenshot({ path: `${out}/${shape.name}-lobby.png` });

    const row = { shape: shape.name, size: `${shape.width}x${shape.height}` };
    if (code) {
        await page.goto(`${base}/tables/${code}`, { waitUntil: 'domcontentloaded' });
        await page.waitForTimeout(3500);
        await page.screenshot({ path: `${out}/${shape.name}-table.png` });
        Object.assign(row, await page.evaluate(() => {
            const doc = document.scrollingElement;
            const chip = document.querySelector('.mfm-chip')?.getBoundingClientRect();
            const offscreen = [...document.querySelectorAll('button, [role="button"]')]
                .filter((node) => node.offsetParent !== null)
                .map((node) => node.getBoundingClientRect())
                .filter((r) => r.width > 0 && (r.right > innerWidth + 1 || r.bottom > innerHeight + 1 || r.left < -1 || r.top < -1)).length;
            return {
                scrollX: doc.scrollWidth - innerWidth,
                scrollY: doc.scrollHeight - innerHeight,
                chipInside: !!chip && chip.left >= 0 && chip.bottom <= innerHeight && chip.right <= innerWidth,
                buttonsOffscreen: offscreen,
                images: document.querySelectorAll('img[src*="/api/cards/"]').length,
            };
        }));
    }
    row.errors = errors.length;
    report.push(row);
    await context.close();
}
await browser.close();
writeFileSync(`${out}/report.json`, JSON.stringify(report, null, 2));
console.table(report);
