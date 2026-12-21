// Completes ../mtg/import/database.sqlite, the catalog the APK carries, with the server's printings, and marks the last
// server id it holds (Catalog.bundledServerAfter). Run it before building a release:
//   node tools/fill-catalog.mjs [database.sqlite] [server]
// Rows already there are kept. It can be run again: it always compares with the server's whole catalog.
import { DatabaseSync } from 'node:sqlite';

const file = process.argv[2] ?? '../mtg/import/database.sqlite';
const server = (process.argv[3] ?? 'https://manaforge.brunorocha.dev.br').replace(/\/+$/, '');

const columns = ['scryfall_id', 'name', 'mana_cost', 'cmc', 'type_line', 'oracle_text', 'flavor_text', 'colors',
    'color_identity', 'power', 'toughness', 'loyalty', 'rarity', 'set_code', 'set_name', 'collector_number', 'artist',
    'keywords'];
// Null on the server when unknown; the phone's catalog keeps the rest as empty text (Catalog.addPrintings).
const nullable = new Set(['flavor_text', 'power', 'toughness', 'loyalty']);

function value(card, column) {
    if (column === 'cmc') return card.cmc ?? 0;
    if (column === 'rarity') return card.rarity?.trim() || 'common';
    return card[column] ?? (nullable.has(column) ? null : '');
}

async function page(after) {
    for (let attempt = 1; ; attempt++) {
        try {
            const response = await fetch(`${server}/api/mobile/catalog?after=${after}&limit=2000`,
                { signal: AbortSignal.timeout(60_000) });
            if (!response.ok) throw new Error(`the server answered ${response.status}`);
            return await response.json();
        } catch (error) {
            if (attempt === 4) throw error;
            await new Promise((resolve) => setTimeout(resolve, 1500));
        }
    }
}

const db = new DatabaseSync(file);
const insert = db.prepare(`INSERT OR IGNORE INTO cards (${columns.join(', ')}) VALUES (${columns.map(() => '?').join(', ')})`);
let after = 0;
let added = 0;
for (;;) {
    const { cards, next_after: next } = await page(after);
    db.exec('BEGIN');
    for (const card of cards) added += Number(insert.run(...columns.map((column) => value(card, column))).changes);
    db.exec('COMMIT');
    if (next === null) break;
    after = next;
}
db.exec('CREATE TABLE IF NOT EXISTS catalog_meta (name TEXT PRIMARY KEY, value TEXT NOT NULL)');
db.prepare("INSERT OR REPLACE INTO catalog_meta VALUES ('server_after', ?)").run(String(after));
db.exec('VACUUM');
console.log(`${added} printings added, ${db.prepare('SELECT COUNT(*) AS n FROM cards').get().n} in all, server id ${after}`);
db.close();
