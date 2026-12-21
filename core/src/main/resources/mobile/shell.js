// ManaForge Mobile shell: the phone's controls over the ManaForge web UI.
// A status chip, and a panel for connection, sync, card images and app updates. Plain DOM, no framework, so the web
// UI it sits on never depends on it. Talks only to /api/mobile on the phone's own server.
(() => {
    'use strict';
    if (window.__manaforgeShell) return;
    window.__manaforgeShell = true;

    const POLL_MS = 4000;
    const FAST_POLL_MS = 700;
    const DISMISS_KEY = 'mf-mobile-dismissed';
    const MODE_KEY = 'mf-mobile-mode';
    const NOTICE_KEY = 'mf-mobile-mode-notice';

    const css = `
    .mfm-chip{position:fixed;z-index:2147483000;left:calc(env(safe-area-inset-left,0px) + 8px);bottom:calc(env(safe-area-inset-bottom,0px) + 8px);
      display:flex;align-items:center;gap:6px;padding:6px 10px;border-radius:999px;border:1px solid #3a3a41;background:rgba(14,14,16,.88);
      color:#ededef;font:600 11px/1 'Plus Jakarta Sans',system-ui,sans-serif;letter-spacing:.02em;backdrop-filter:blur(6px);-webkit-tap-highlight-color:transparent;cursor:pointer}
    .mfm-chip[data-compact="1"]{opacity:.55;padding:5px 8px}
    .mfm-dot{width:8px;height:8px;border-radius:50%;background:#8a8a92;flex:none}
    .mfm-dot[data-s="online"]{background:#5fbf7a}.mfm-dot[data-s="offline"]{background:#d9b26a}.mfm-dot[data-s="busy"]{background:#6aa6d9;animation:mfm-pulse 1s infinite}
    @keyframes mfm-pulse{50%{opacity:.35}}
    .mfm-bar{position:fixed;z-index:2147483001;left:0;right:0;top:0;height:3px;background:transparent;pointer-events:none}
    .mfm-bar>i{display:block;height:100%;width:0;background:linear-gradient(90deg,#a98543,#ecd19c);transition:width .4s}
    .mfm-scrim{position:fixed;inset:0;z-index:2147483002;background:rgba(0,0,0,.55);display:flex;align-items:center;justify-content:center;
      padding:calc(env(safe-area-inset-top,0px) + 12px) calc(env(safe-area-inset-right,0px) + 12px) calc(env(safe-area-inset-bottom,0px) + 12px) calc(env(safe-area-inset-left,0px) + 12px)}
    .mfm-panel{width:min(560px,100%);max-height:100%;overflow:auto;background:#141417;border:1px solid #3a3a41;border-radius:14px;color:#ededef;
      font:14px/1.45 'Plus Jakarta Sans',system-ui,sans-serif;box-shadow:0 20px 60px rgba(0,0,0,.6)}
    .mfm-panel{scrollbar-width:none}.mfm-panel::-webkit-scrollbar{display:none}
    .mfm-head{display:flex;align-items:center;justify-content:space-between;padding:14px 16px;border-bottom:1px solid #2a2a2f;position:sticky;top:0;background:#141417}
    .mfm-head h2{margin:0;font:600 16px/1.2 'Cinzel',Georgia,serif;color:#ecd19c;letter-spacing:.04em}
    .mfm-x{background:none;border:0;color:#a1a1a8;font-size:22px;line-height:1;padding:4px 8px;cursor:pointer}
    .mfm-sec{padding:12px 16px;border-bottom:1px solid #2a2a2f}.mfm-sec:last-child{border-bottom:0}
    .mfm-sec h3{margin:0 0 6px;font:600 11px/1 'Plus Jakarta Sans',system-ui,sans-serif;text-transform:uppercase;letter-spacing:.12em;color:#8a8a92}
    .mfm-row{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}
    .mfm-muted{color:#a1a1a8;font-size:12.5px}
    .mfm-btn{appearance:none;border:1px solid #a98543;background:#d9b26a;color:#17120a;font:700 13px/1 'Plus Jakarta Sans',system-ui,sans-serif;
      padding:10px 14px;border-radius:9px;cursor:pointer;min-height:40px}
    .mfm-btn.ghost{background:transparent;color:#ecd19c;border-color:#3a3a41}
    .mfm-btn:disabled{opacity:.45;cursor:default}
    .mfm-seg{display:inline-flex;border:1px solid #3a3a41;border-radius:9px;overflow:hidden}
    .mfm-seg button{appearance:none;border:0;background:transparent;color:#a1a1a8;padding:9px 12px;font:600 12.5px/1 'Plus Jakarta Sans',system-ui,sans-serif;min-height:38px;cursor:pointer}
    .mfm-seg button[aria-pressed="true"]{background:#221d14;color:#ecd19c}
    .mfm-progress{height:8px;border-radius:99px;background:#2a2a2f;overflow:hidden;margin:8px 0 4px}
    .mfm-progress>i{display:block;height:100%;background:linear-gradient(90deg,#a98543,#ecd19c);width:0;transition:width .4s}
    .mfm-input{width:100%;box-sizing:border-box;background:#0e0e10;border:1px solid #3a3a41;color:#ededef;border-radius:8px;padding:9px 10px;font:13px/1.2 ui-monospace,monospace;margin-top:6px}
    .mfm-banner{position:fixed;z-index:2147483001;left:50%;transform:translateX(-50%);top:calc(env(safe-area-inset-top,0px) + 8px);
      width:min(620px,calc(100% - 24px));display:flex;gap:10px;align-items:center;justify-content:space-between;flex-wrap:wrap;
      background:#1b1812;border:1px solid #a98543;border-radius:12px;padding:10px 12px;color:#ededef;font:13px/1.35 'Plus Jakarta Sans',system-ui,sans-serif;box-shadow:0 10px 30px rgba(0,0,0,.5)}
    /* Off the table the top belongs to the page's navigation, so the banner sits at the bottom, beside the chip, and
       the page gets that much more room to scroll. On a table the bottom is the player's hand: there it stays on top. */
    .mfm-banner[data-place="bottom"]{top:auto;bottom:calc(env(safe-area-inset-bottom,0px) + 8px);left:auto;transform:none;
      right:calc(env(safe-area-inset-right,0px) + 12px);width:min(620px,calc(100% - 172px - env(safe-area-inset-left,0px) - env(safe-area-inset-right,0px)))}
    .mfm-banner b{color:#ecd19c}
    @media (orientation:landscape) and (max-height:560px){
      .mfm-panel{width:min(920px,100%)}
      .mfm-banner[data-place="bottom"]{flex-wrap:nowrap;padding:6px 8px 6px 12px}
      .mfm-banner[data-place="bottom"] .mfm-row{flex-wrap:nowrap;flex:none}
      .mfm-head{padding:8px 16px}
      .mfm-cols{display:grid;grid-template-columns:repeat(2,minmax(0,1fr))}
      .mfm-cols>.mfm-sec{border-bottom:0;border-top:1px solid #2a2a2f}
      .mfm-cols>.mfm-sec:nth-child(odd){border-right:1px solid #2a2a2f}
      .mfm-cols>.mfm-wide{grid-column:1/-1}
    }
    `;

    const el = (tag, attrs = {}, ...children) => {
        const node = document.createElement(tag);
        for (const [key, value] of Object.entries(attrs)) {
            if (key === 'class') node.className = value;
            else if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
            else if (value !== undefined && value !== null && value !== false) node.setAttribute(key, value === true ? '' : value);
        }
        for (const child of children.flat()) {
            if (child !== null && child !== undefined && child !== false) node.append(child instanceof Node ? child : String(child));
        }
        return node;
    };

    const api = async (method, path, body) => {
        const response = await fetch('/api/mobile/' + path, {
            method,
            headers: body ? { 'Content-Type': 'application/json', Accept: 'application/json' } : { Accept: 'application/json' },
            body: body ? JSON.stringify(body) : undefined,
            cache: 'no-store',
        });
        const text = await response.text();
        const data = text ? JSON.parse(text) : {};
        if (!response.ok) throw new Error(data.message || response.statusText);
        return data;
    };

    const mb = (bytes) => (bytes / (1024 * 1024)).toFixed(bytes < 10 * 1024 * 1024 ? 1 : 0) + ' MB';
    const when = (iso) => (iso ? new Date(iso).toLocaleString() : "never");
    const dismissed = () => JSON.parse(localStorage.getItem(DISMISS_KEY) || '{}');
    const dismiss = (key) => localStorage.setItem(DISMISS_KEY, JSON.stringify({ ...dismissed(), [key]: Date.now() }));

    let status = null;
    let panel = null;
    let banner = null;
    let pollTimer = 0;
    let noticeTimer = 0;
    let everyCard = false;

    const style = el('style', {}, css);
    const bar = el('div', { class: 'mfm-bar', 'aria-hidden': 'true' }, el('i'));
    const dot = el('span', { class: 'mfm-dot' });
    const label = el('span', {}, '…');
    const chip = el('button', { class: 'mfm-chip', type: 'button', 'aria-label': 'Connection, images and updates', onclick: () => openPanel() }, dot, label);

    function mount() {
        document.head.append(style);
        document.body.append(bar, chip);
        refresh();
    }

    function onTable() {
        return /^\/tables\/[^/]+/.test(location.pathname);
    }

    async function refresh() {
        clearTimeout(pollTimer);
        try {
            status = await api('GET', 'status');
        } catch {
            status = null;
        }
        if (status && followMode(status)) return;
        render();
        const busy = status && (status.images.progress.state === 'running' || status.sync.running);
        pollTimer = setTimeout(refresh, busy ? FAST_POLL_MS : POLL_MS);
    }

    // The page holds what the last mode answered (the server's decks, or the phone's). When the mode flips, it is
    // loaded again from whoever answers now. A table made on the phone is answered here in both modes, so it stays.
    function followMode(next) {
        const before = sessionStorage.getItem(MODE_KEY);
        sessionStorage.setItem(MODE_KEY, next.mode);
        if (!before || before === next.mode) return false;
        const table = location.pathname.match(/^\/tables\/([^/]+)/);
        if (table && next.local_tables.includes(table[1])) return false;
        sessionStorage.setItem(NOTICE_KEY, next.mode);
        if (table) location.assign('/');
        else location.reload();
        return true;
    }

    function render() {
        if (!status) return;
        const imgs = status.images.progress;
        const busy = imgs.state === 'running' || status.sync.running;
        dot.dataset.s = busy ? 'busy' : status.mode;
        label.textContent = busy
            ? imgs.state === 'running' ? `Images ${imgs.done}/${imgs.total}` : "Syncing…"
            : status.mode === 'online' ? "Online" : "Offline";
        chip.dataset.compact = onTable() && !busy ? '1' : '0';
        bar.firstChild.style.width = imgs.state === 'running' && imgs.total ? `${(100 * imgs.done) / imgs.total}%` : '0';
        renderBanner();
        if (panel) fillPanel();
    }

    function renderBanner() {
        const update = status.update;
        const seen = dismissed();
        let next = null;
        const notice = sessionStorage.getItem(NOTICE_KEY);
        if (notice) {
            const clear = () => { clearTimeout(noticeTimer); noticeTimer = 0; sessionStorage.removeItem(NOTICE_KEY); renderBanner(); };
            next = el('div', { class: 'mfm-banner', role: 'status' },
                el('span', {}, notice === 'offline'
                    ? "No connection: playing offline. Your decks, the card search and the bots work on this device."
                    : "Back online: tables, decks and cards come from the server again."),
                el('span', { class: 'mfm-row' }, el('button', { class: 'mfm-btn', type: 'button', onclick: clear }, "OK")));
            if (!noticeTimer) noticeTimer = setTimeout(clear, 8000);
        } else if (update && update.available && !seen['update-' + update.version]) {
            next = el('div', { class: 'mfm-banner', role: 'status' },
                el('span', {}, `${status.player}'s device: version `, el("b", {}, update.version), " is available. Update now?"),
                el('span', { class: 'mfm-row' },
                    el('button', { class: 'mfm-btn ghost', type: 'button', onclick: () => { dismiss('update-' + update.version); renderBanner(); } }, "Later"),
                    el('button', { class: 'mfm-btn', type: 'button', onclick: applyUpdate }, "Update")));
        } else if (status.images.missing_decks > 0 && status.images.progress.state !== 'running' && !seen['images-first'] && !onTable()) {
            next = el('div', { class: 'mfm-banner', role: 'status' },
                el('span', {}, "Your decks have ", el("b", {}, status.images.missing_decks), ` cards without images (about ${mb(status.images.missing_decks * status.images.average_bytes)}). Download them now?`),
                el('span', { class: 'mfm-row' },
                    el('button', { class: 'mfm-btn ghost', type: 'button', onclick: () => { dismiss('images-first'); renderBanner(); } }, "Later"),
                    el('button', { class: 'mfm-btn', type: 'button', onclick: () => { dismiss('images-first'); downloadImages('decks'); } }, "Download")));
        }
        if (banner) banner.remove();
        banner = next;
        if (banner) {
            banner.dataset.place = onTable() ? 'top' : 'bottom';
            document.body.append(banner);
        }
        document.body.style.paddingBottom = banner && !onTable() ? `${banner.offsetHeight + 16}px` : '';
    }

    function openPanel() {
        if (panel) return;
        panel = el('div', { class: 'mfm-scrim', onclick: (event) => { if (event.target === panel) closePanel(); } });
        fillPanel();
        document.body.append(panel);
    }

    function closePanel() {
        if (panel) panel.remove();
        panel = null;
    }

    function fillPanel() {
        if (!status || !panel) return;
        const s = status;
        const imgs = s.images.progress;
        const running = imgs.state === 'running';
        const percent = imgs.total ? Math.round((100 * imgs.done) / imgs.total) : 0;
        const body = el('div', { class: 'mfm-panel', role: 'dialog', 'aria-modal': 'true', 'aria-label': "ManaForge on this device" },
            el('div', { class: 'mfm-head' }, el('h2', {}, 'ManaForge'), el('button', { class: 'mfm-x', type: 'button', 'aria-label': "Close", onclick: closePanel }, '×')),
            el('div', { class: 'mfm-cols' },
            el('div', { class: 'mfm-sec' },
                el('h3', {}, "Connection"),
                el('div', { class: 'mfm-row' },
                    el('span', {}, s.mode === 'online' ? "Playing online" : "Playing offline, against the bots on this device"),
                    el('span', { class: 'mfm-seg', role: 'group', 'aria-label': "Mode" },
                        el('button', { type: 'button', 'aria-pressed': String(s.preferred === 'auto'), onclick: () => setMode('auto') }, "Automatic"),
                        el('button', { type: 'button', 'aria-pressed': String(s.preferred === 'offline'), onclick: () => setMode('offline') }, "Always offline"))),
                el('div', { class: 'mfm-muted' }, s.server_reachable ? `Server reachable: ${s.server_url}` : `Server not reachable (${s.server_url})`),
                el('details', {}, el('summary', { class: 'mfm-muted' }, "Change server"),
                    el('input', { class: 'mfm-input', id: 'mfm-server', value: s.server_url, inputmode: 'url', autocomplete: 'off' }),
                    el('div', { class: 'mfm-row', style: 'margin-top:8px' }, el('button', { class: 'mfm-btn ghost', type: 'button', onclick: saveServer }, "Save")))),
            offlineSection(s),
            el('div', { class: 'mfm-sec' },
                el('h3', {}, "Sync"),
                el('div', { class: 'mfm-row' },
                    el('span', { class: 'mfm-muted' }, `Last: ${when(s.sync.last_at)}${s.sync.last_summary ? ' · ' + s.sync.last_summary : ''}`),
                    el('button', { class: 'mfm-btn ghost', type: 'button', disabled: s.sync.running || !s.server_reachable, onclick: syncNow }, s.sync.running ? "Syncing…" : "Sync now")),
                s.sync.last_error ? el('div', { class: 'mfm-muted', style: 'color:#e58a7a' }, s.sync.last_error) : null),
            el('div', { class: 'mfm-sec' },
                el('h3', {}, "Card images"),
                el('div', { class: 'mfm-muted' }, `${s.images.missing_decks} missing from your decks · ${s.images.missing_tokens} tokens missing · ${mb(s.images.cached_bytes)} on this device`),
                running || imgs.state === 'paused' || imgs.state === 'done' && imgs.total > 0
                    ? el('div', {}, el('div', { class: 'mfm-progress', role: 'progressbar', 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': String(percent) }, el('i', { style: `width:${percent}%` })),
                        el('div', { class: 'mfm-muted' }, `${imgs.done} of ${imgs.total} (${percent}%) · ${mb(imgs.bytes)} downloaded${imgs.failed ? ` · ${imgs.failed} failed` : ""}`))
                    : null,
                el('div', { class: 'mfm-row', style: 'margin-top:8px' },
                    running
                        ? el('button', { class: 'mfm-btn ghost', type: 'button', onclick: pauseImages }, "Pause")
                        : el('button', { class: 'mfm-btn', type: 'button', disabled: s.images.missing_decks === 0, onclick: () => downloadImages('decks') }, imgs.state === 'paused' ? "Resume" : "Download for my decks"),
                    el('button', { class: 'mfm-btn ghost', type: 'button', disabled: running || s.images.missing_tokens === 0, onclick: () => downloadImages('tokens') }, `Tokens (~${mb(s.images.missing_tokens * s.images.average_bytes)})`),
                    el('button', { class: 'mfm-btn ghost', type: 'button', disabled: running, onclick: () => downloadImages('all') }, `Download all (~${mb(s.images.missing_all * s.images.average_bytes)})`))),
            el('div', { class: 'mfm-sec' },
                el('h3', {}, "Version"),
                el('div', { class: 'mfm-row' },
                    el('span', { class: 'mfm-muted' }, `App ${s.app_version} · Forge ${s.forge_revision} · ${s.catalog_printings} printings · engine ${s.engine === "ready" ? `ready (${Math.round(s.engine_load_ms / 100) / 10} s)` : "loading…"}`),
                    s.update && s.update.available
                        ? el('button', { class: 'mfm-btn', type: 'button', onclick: applyUpdate }, `Update to ${s.update.version}`)
                        : el('button', { class: 'mfm-btn ghost', type: 'button', disabled: !s.server_reachable, onclick: checkUpdate }, "Check for updates")),
                s.update && s.update.message ? el('div', { class: 'mfm-muted' }, s.update.message) : null),
            el('div', { class: 'mfm-sec mfm-muted mfm-wide' },
                "ManaForge is free software (GPL-3.0) built on Forge. Card images come from Scryfall. Magic: The Gathering is a trademark of Wizards of the Coast.")));
        // The panel is drawn again on every status poll (about once a second while images download). Keep what the
        // person was doing in it: where they had scrolled to, the open server field and what they were typing there.
        const before = panel.firstChild;
        const kept = before && {
            scroll: before.scrollTop,
            open: before.querySelector('details')?.open,
            server: document.getElementById('mfm-server')?.value,
            typing: document.activeElement?.id === 'mfm-server',
        };
        panel.replaceChildren(body);
        if (kept) {
            const details = body.querySelector('details');
            if (details && kept.open) details.open = true;
            const input = document.getElementById('mfm-server');
            if (input && kept.server !== undefined) input.value = kept.server;
            if (input && kept.typing) input.focus({ preventScroll: true });
            body.scrollTop = kept.scroll;
        }
    }

    // Everything the device needs to play with no connection, and one button that gets it: a sync (the account's decks
    // and the community decks the bots play), then the images of those decks and the tokens, then, when chosen, every
    // other card.
    function offlineSection(s) {
        const o = s.offline;
        const imgs = s.images.progress;
        const mine = imgs.scope === 'offline' || imgs.scope === 'offline-all';
        const running = o.preparing || imgs.state === 'running';
        const paused = mine && imgs.state === 'paused';
        const percent = imgs.total ? Math.round((100 * imgs.done) / imgs.total) : 0;
        const missing = everyCard ? o.missing_every_card : o.missing;
        let state;
        if (s.decks === 0) state = "No decks on this device yet.";
        else if (missing === 0) state = everyCard ? "Ready: every card has its image." : "Ready: every deck and token has its images.";
        else state = `${missing} images missing for ${everyCard ? "every card" : "the decks and tokens"} (about ${mb(missing * s.images.average_bytes)}).`;
        return el('div', { class: 'mfm-sec' },
            el('h3', {}, "Offline play"),
            el('div', { class: 'mfm-muted' }, `On this device: ${s.decks} of your decks · ${s.community_decks} community decks for the bots · ${s.catalog_printings} cards to search`),
            el('div', { class: 'mfm-muted' }, state),
            o.signed_in ? null : el('div', { class: 'mfm-muted' }, "Sign in once while online to bring your decks and the community decks to this device."),
            o.preparing
                ? el('div', { class: 'mfm-muted' }, "Syncing your decks and the community decks…")
                : (mine && imgs.state !== 'idle' && imgs.total > 0)
                    ? el('div', {}, el('div', { class: 'mfm-progress', role: 'progressbar', 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': String(percent) }, el('i', { style: `width:${percent}%` })),
                        el('div', { class: 'mfm-muted' }, `${imgs.done} of ${imgs.total} images (${percent}%) · ${mb(imgs.bytes)} downloaded${imgs.failed ? ` · ${imgs.failed} failed` : ""}`))
                    : null,
            el('div', { class: 'mfm-row', style: 'margin-top:8px' },
                el('span', { class: 'mfm-seg', role: 'group', 'aria-label': "What to download" },
                    el('button', { type: 'button', disabled: running, 'aria-pressed': String(!everyCard), onclick: () => { everyCard = false; fillPanel(); } }, "Decks and tokens"),
                    el('button', { type: 'button', disabled: running, 'aria-pressed': String(everyCard), onclick: () => { everyCard = true; fillPanel(); } }, `Every card (~${mb(o.missing_every_card * s.images.average_bytes)})`)),
                running && !o.preparing
                    ? el('button', { class: 'mfm-btn ghost', type: 'button', onclick: pauseImages }, "Pause")
                    : el('button', { class: 'mfm-btn', type: 'button', disabled: running || !s.server_reachable, onclick: prepareOffline }, running ? "Getting ready…" : paused ? "Resume" : "Get ready to play offline")),
            s.server_reachable ? null : el('div', { class: 'mfm-muted' }, "Needs a connection."));
    }

    async function act(work) {
        try {
            await work();
        } catch (failure) {
            alert(failure.message);
        }
        refresh();
    }

    const setMode = (mode) => act(async () => {
        const next = await api('POST', 'mode', { mode });
        sessionStorage.setItem(MODE_KEY, next.mode);
        location.reload();
    });
    const saveServer = () => act(() => api('POST', 'server', { url: document.getElementById('mfm-server').value.trim() }));
    const syncNow = () => act(() => api('POST', 'sync'));
    const downloadImages = (scope) => act(() => api('POST', 'images/download', { scope }));
    const pauseImages = () => act(() => api('POST', 'images/pause'));
    const prepareOffline = () => act(() => api('POST', 'offline/prepare', { every_card: everyCard }));
    const checkUpdate = () => act(() => api('POST', 'update/check'));
    const applyUpdate = () => act(() => api('POST', 'update/apply'));

    window.addEventListener('popstate', render);
    const pushState = history.pushState;
    history.pushState = function (...args) {
        const result = pushState.apply(this, args);
        setTimeout(render);
        return result;
    };

    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', mount);
    else mount();
})();
