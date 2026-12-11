// A close crop of the live table at double density: node zoom.mjs <code> <x> <y> <w> <h> <out.png> [vw] [vh]
import { chromium } from 'playwright';
const [code, x, y, w, h, out, vw = '1440', vh = '900'] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: Number(vw), height: Number(vh) }, deviceScaleFactor: 2 });
await page.goto(`http://127.0.0.1:48620/tables/${code}`);
await page.waitForSelector('.stage-plane .table-card', { timeout: 60000 });
await page.waitForTimeout(2500);
await page.screenshot({ path: out, clip: { x: +x, y: +y, width: +w, height: +h } });
await browser.close();
