#!/usr/bin/env bash
# Taps an element of the app's WebView by CSS selector, with a real touch through adb.
# Usage: tap.sh '<css selector>' [y offset in CSS px from the element's top; default its middle]
set -e
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
here="$(cd "$(dirname "$0")" && pwd)"
sel="$1"
dy="${2:-}"
# "text:Resolve" picks the last visible button whose text is exactly that.
find="document.querySelector($(node -e 'console.log(JSON.stringify(process.argv[1]))' "$sel"))"
case "$sel" in text:*) find="[...document.querySelectorAll('button')].filter(b => b.textContent.trim() === $(node -e 'console.log(JSON.stringify(process.argv[1].slice(5)))' "$sel") && b.getBoundingClientRect().width > 0).pop()";; esac
point=$(node "$here/webview-probe.mjs" "(() => { const el = $find; if (!el) return 'missing'; const r = el.getBoundingClientRect(); const y = ${dy:-null} === null ? r.top + r.height / 2 : r.top + ${dy:-0}; return [Math.round((r.left + r.width / 2) * devicePixelRatio), Math.round(Math.min(y, innerHeight - 4) * devicePixelRatio)].join(' '); })()" | tr -d '"')
if [ "$point" = "missing" ]; then echo "no element for $sel" >&2; exit 1; fi
MSYS_NO_PATHCONV=1 "$ADB" shell input tap $point
echo "tapped $sel at $point"
