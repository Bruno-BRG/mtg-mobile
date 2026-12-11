// Answers the viewer's pending prompt on the server with the first option of a kind.
// Usage: node choose.mjs <base url> <table code> <cookie> <kind[,kind...]>
const [base, code, cookie, kinds] = process.argv.slice(2);
const xsrf = decodeURIComponent((cookie.match(/XSRF-TOKEN=([^;]+)/) || [])[1] || '');
const m = (await (await fetch(`${base}/api/tables/${code}/match`, { headers: { Cookie: cookie } })).json()).match;
if (!m.prompt || m.prompt.seat !== m.seat) {
    console.log('no prompt for me; turn', m.turn, m.phase, 'revision', m.revision);
    process.exit(0);
}
const option = kinds.split(',').map((k) => m.prompt.options.find((o) => o.kind === k)).find(Boolean);
const res = await fetch(`${base}/api/tables/${code}/match/choices`, {
    method: 'POST',
    headers: { Cookie: cookie, 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf, Origin: base },
    body: JSON.stringify({ revision: m.prompt.revision, prompt_id: m.prompt.prompt_id, option_id: option.id }),
});
const after = (await res.json()).match;
console.log(new Date().toISOString().slice(11, 23), 'chose', option.label, '->', res.status, 'revision', m.revision, '->', after?.revision);
