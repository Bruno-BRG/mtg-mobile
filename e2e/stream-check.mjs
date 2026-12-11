// Holds the match event stream open through the phone's proxy, answers one prompt on the server directly, and reports
// how long the new match event takes to arrive through the proxy. Usage: node stream-check.mjs <table code> <cookie>
const [code, cookie] = process.argv.slice(2);
const proxy = 'http://127.0.0.1:48621';
const server = 'http://127.0.0.1:8080';
const headers = { Cookie: cookie, Accept: 'text/event-stream' };

const res = await fetch(`${proxy}/api/tables/${code}/match/stream`, { headers });
const reader = res.body.getReader();
const decoder = new TextDecoder();
let buffer = '';
const events = [];
const t0 = Date.now();
(async () => {
    for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        let at;
        while ((at = buffer.indexOf('\n\n')) >= 0) {
            const block = buffer.slice(0, at);
            buffer = buffer.slice(at + 2);
            const data = block.split('\n').find((l) => l.startsWith('data:'));
            if (data) {
                const m = JSON.parse(data.slice(5));
                events.push({ ms: Date.now() - t0, revision: m.revision, turn: m.turn, phase: m.phase });
            } else events.push({ ms: Date.now() - t0, comment: block.trim() });
        }
    }
})();
await new Promise((r) => setTimeout(r, 2000));

const xsrf = decodeURIComponent((cookie.match(/XSRF-TOKEN=([^;]+)/) || [])[1] || '');
const m = (await (await fetch(`${server}/api/tables/${code}/match`, { headers: { Cookie: cookie } })).json()).match;
const option = m.prompt.options.find((o) => o.kind === 'play_land') ?? m.prompt.options.find((o) => o.kind === 'pass');
const sentAt = Date.now() - t0;
const answer = await fetch(`${server}/api/tables/${code}/match/choices`, {
    method: 'POST',
    headers: { Cookie: cookie, 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf, Origin: server },
    body: JSON.stringify({ revision: m.prompt.revision, prompt_id: m.prompt.prompt_id, option_id: option.id }),
});
console.log('answered', option.label, 'status', answer.status, 'at', sentAt, 'ms; revision before', m.revision);
await new Promise((r) => setTimeout(r, 12000));
console.log(JSON.stringify(events));
process.exit(0);
