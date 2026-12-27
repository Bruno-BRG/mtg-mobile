// Plays one match against the bot on a device or emulator while the app shows the table, and times each answer.
// The app's page follows the match by itself (server-sent events); this script only answers the person's prompts
// over HTTP and takes screenshots with adb. Driving the web view over the DevTools protocol crashed the emulator.
//
// Usage: adb forward tcp:48621 tcp:48621; ADB=<adb path> node device.mjs <table code> [out dir]
// The table must have a deck in seat 0 and a bot in seat 1; a match is started if none is open.
import { mkdirSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';

const [code, out = '../build/device'] = process.argv.slice(2);
const base = 'http://127.0.0.1:48621';
const adb = process.env.ADB ?? 'adb';
mkdirSync(out, { recursive: true });

const shot = (name) =>
  writeFileSync(`${out}/${name}.png`, execFileSync(adb, ['exec-out', 'screencap', '-p'], { maxBuffer: 64 << 20 }));
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const api = async (path, init) => {
  const res = await fetch(base + path, { headers: { 'Content-Type': 'application/json' }, ...init });
  return { status: res.status, body: await res.json().catch(() => null) };
};
const match = async () => (await api(`/api/tables/${code}/match`)).body.match;

if (!(await match())) {
  await api(`/api/tables/${code}/start`, { method: 'POST' });
}
execFileSync(adb, ['shell', 'am', 'start', '-n', 'com.manaforge.app/com.manaforge.mobile.app.MainActivity', '--es', 'path',
  `/tables/${code}`]);
await sleep(5000);
shot('02-table-start');

const used = new Set();
const waits = [];
let choices = 0;
let refused = 0;
let last = null;
const started = Date.now();
while (choices < 3000) {
  const m = await match();
  if (!m || m.finished) {
    last = m;
    break;
  }
  const p = m.prompt;
  if (!p || p.seat !== 0) {
    await sleep(150);
    continue;
  }
  // Never repeat an answer within the same turn, phase and prompt kind, so the match moves on.
  const key = `${m.turn}|${m.phase}|${p.kind}`;
  const options = p.options.filter((o) => o.kind !== 'full_control');
  const option = options.find((o) => o.kind === 'keep')
    ?? options.find((o) => !used.has(`${key}|${o.label}`))
    ?? options[options.length - 1] ?? p.options[0];
  used.add(`${key}|${option.label}`);
  const t0 = Date.now();
  const res = await api(`/api/tables/${code}/match/choices`, {
    method: 'POST',
    body: JSON.stringify({ revision: p.revision, prompt_id: p.prompt_id, option_id: option.id }),
  });
  if (res.status >= 400) {
    refused++;
    continue;
  }
  // The time until the person is asked again: the engine's step plus the bot's whole turn when it plays.
  for (;;) {
    const next = await match();
    if (!next || next.finished || (next.prompt?.seat === 0 && next.prompt.prompt_id !== p.prompt_id)) break;
    await sleep(20);
  }
  waits.push(Date.now() - t0);
  choices++;
  if (choices % 60 === 0 && choices <= 240) shot(`03-table-${choices / 60}`);
}
await sleep(3000);
shot('04-table-end');
const table = (await api(`/api/tables/${code}`)).body;

waits.sort((a, b) => a - b);
const q = (f) => waits[Math.min(waits.length - 1, Math.floor(f * waits.length))];
const report = {
  choices, refused, seconds: Math.round((Date.now() - started) / 1000),
  last_match: table.last_match,
  wait_ms: { p50: q(0.5), p90: q(0.9), p99: q(0.99), max: waits[waits.length - 1] },
};
console.log(JSON.stringify(report, null, 1));
writeFileSync(`${out}/device-match.json`, JSON.stringify(report, null, 1));
