// Measures, in desktop Chromium, whether every card on the battlefield lies on the board's plane: the projected corners
// of each card (CDP DOM.getContentQuads) against the vanishing point of the playmat's side edges.
// Usage: node angles.mjs <table code> [width] [height] [out.png]
import { chromium } from 'playwright';

const [code, w = '1440', h = '900', shot] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: Number(w), height: Number(h) }, deviceScaleFactor: 1 });
await page.goto(`http://127.0.0.1:48620/tables/${code}`);
await page.waitForSelector('.stage-plane .table-card', { timeout: 60000 });
await page.waitForTimeout(2500);
if (shot) await page.screenshot({ path: shot });

const cdp = await page.context().newCDPSession(page);
const { root } = await cdp.send('DOM.getDocument', { depth: -1 });
const quadsOf = async (selector) => {
    const { nodeIds } = await cdp.send('DOM.querySelectorAll', { nodeId: root.nodeId, selector });
    const out = [];
    for (const nodeId of nodeIds) {
        try {
            const { quads } = await cdp.send('DOM.getContentQuads', { nodeId });
            const { node } = await cdp.send('DOM.describeNode', { nodeId });
            const attrs = Object.fromEntries((node.attributes ?? []).reduce((acc, v, i, a) => (i % 2 ? acc : [...acc, [v, a[i + 1]]]), []));
            if (quads[0]) out.push({ q: quads[0], attrs });
        } catch {
            /* not rendered */
        }
    }
    return out;
};
// A quad is [x1,y1, x2,y2, x3,y3, x4,y4]: top left, top right, bottom right, bottom left.
const pts = (q) => [0, 1, 2, 3].map((i) => ({ x: q[2 * i], y: q[2 * i + 1] }));
const meet = (a, b, c, d) => {
    const den = (a.x - b.x) * (c.y - d.y) - (a.y - b.y) * (c.x - d.x);
    if (Math.abs(den) < 1e-9) return null;
    const t = ((a.x - c.x) * (c.y - d.y) - (a.y - c.y) * (c.x - d.x)) / den;
    return { x: a.x + t * (b.x - a.x), y: a.y + t * (b.y - a.y) };
};
const describe = (q) => {
    const [tl, tr, br, bl] = pts(q);
    const vp = meet(tl, bl, tr, br);
    return {
        top: Math.round(tl.y),
        bottom: Math.round(bl.y),
        left: Math.round(Math.min(tl.x, bl.x)),
        topW: +(tr.x - tl.x).toFixed(1),
        botW: +(br.x - bl.x).toFixed(1),
        h: +(((bl.y + br.y) - (tl.y + tr.y)) / 2).toFixed(1),
        vp: vp ? { x: Math.round(vp.x), y: Math.round(vp.y) } : null,
        // The top edge's slope: a card lying on the plane keeps its top edge level.
        skew: +(((tr.y - tl.y) / (tr.x - tl.x)) * 1000).toFixed(2),
    };
};

const mats = await quadsOf('.stage-mat');
console.log('mat', mats.map((m) => describe(m.q)));
const cards = await quadsOf('.stage-plane .table-card[data-look="stage"]');
for (const c of cards) {
    const d = describe(c.q);
    console.log(
        (c.attrs['data-side'] ?? '-').padEnd(5),
        (c.attrs['data-zone'] ?? '').padEnd(18),
        (c.attrs.title ?? '').slice(0, 26).padEnd(26),
        JSON.stringify(d),
    );
}
const bodies = await quadsOf('.stage-plane .table-card[data-look="stage"] .table-card-body');
console.log('bodies', bodies.length, bodies.slice(0, 3).map((b) => describe(b.q)));
const slots = await quadsOf('.stage-plane .stage-slot');
console.log('slots', slots.length, slots.slice(0, 4).map((s) => describe(s.q)));
const piles = await quadsOf('.stage-plane .stage-zone > :first-child');
console.log('piles', piles.map((p) => describe(p.q)));
await browser.close();
