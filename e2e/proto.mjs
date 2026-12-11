// Screenshots a prototype board file: node proto.mjs <html file> <png>
import { chromium } from 'playwright';
import { pathToFileURL } from 'node:url';
const [file, out] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
await page.goto(pathToFileURL(file).href);
await page.waitForTimeout(2500);
await page.screenshot({ path: out });
await browser.close();
