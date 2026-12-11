// Same table in desktop Chromium (phone size and desktop size) for comparison with the device's web view.
import { chromium } from 'playwright';
const [code, out] = process.argv.slice(2);
const browser = await chromium.launch();
for (const [name, viewport, scale] of [['phone', { width: 914, height: 411 }, 2.625], ['desktop', { width: 1440, height: 900 }, 1]]) {
  const page = await browser.newPage({ viewport, deviceScaleFactor: scale, hasTouch: name === 'phone' });
  await page.goto(`http://127.0.0.1:48620/tables/${code}`);
  await page.waitForTimeout(6000);
  await page.screenshot({ path: `${out}/cmp-${name}.png` });
  await page.close();
}
await browser.close();
