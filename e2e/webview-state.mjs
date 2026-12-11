// Waits in the app's WebView until the viewer owes a decision on the table, then prints the prompt and the board.
// Usage: node webview-state.mjs <table code> [timeout seconds]
const [code, timeout = '90'] = process.argv.slice(2);
const pages = await (await fetch('http://127.0.0.1:9222/json')).json();
const ws = new WebSocket(pages.find((p) => p.type === 'page').webSocketDebuggerUrl);
await new Promise((ok, fail) => {
    ws.onopen = ok;
    ws.onerror = fail;
});
let id = 0;
const pending = new Map();
ws.onmessage = (e) => {
    const msg = JSON.parse(e.data);
    if (msg.id && pending.has(msg.id)) {
        pending.get(msg.id)(msg);
        pending.delete(msg.id);
    }
};
const evaluate = async (expression) =>
    (await new Promise((ok) => {
        const n = ++id;
        pending.set(n, ok);
        ws.send(JSON.stringify({ id: n, method: 'Runtime.evaluate', params: { expression, returnByValue: true, awaitPromise: true } }));
    })).result?.result?.value;

const read = `(async () => {
  const m = (await (await fetch('/api/tables/${code}/match', { credentials: 'same-origin' })).json()).match;
  if (!m) return null;
  const me = m.players.find(p => p.seat === m.seat);
  const opp = m.players.find(p => p.seat !== m.seat);
  return {
    turn: m.turn, phase: m.phase, active: m.active_seat, mine: m.seat, finished: m.finished,
    life: [me.life, opp.life], hand: me.hand.map(c => c.id + ':' + c.name),
    myField: me.battlefield.map(c => c.name + (c.tapped ? '(T)' : '')), oppField: opp.battlefield.map(c => c.name + (c.tapped ? '(T)' : '')),
    prompt: m.prompt && m.prompt.seat === m.seat ? { kind: m.prompt.kind, title: m.prompt.title, options: m.prompt.options.map(o => o.kind + ':' + o.label + (o.card_id ? '#' + o.card_id : '')).slice(0, 14) } : null,
    errors: window.__errs || [],
  };
})()`;
const deadline = Date.now() + Number(timeout) * 1000;
let state = await evaluate(read);
while ((!state || (!state.prompt && !state.finished)) && Date.now() < deadline) {
    await new Promise((r) => setTimeout(r, 1500));
    state = await evaluate(read);
}
console.log(JSON.stringify(state, null, 1));
ws.close();
