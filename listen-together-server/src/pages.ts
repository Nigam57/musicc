// Neuma Listen Together server.
// Port of MetrolistGroup/metroserver (https://github.com/MetrolistGroup/metroserver),
// licensed under GPL-3.0. See LICENSE in this directory.
//
// Static responses: invite page, Android App Links statement, health.

import { ANDROID_CERT_SHA256, ANDROID_PACKAGE, RELEASES_URL, SERVER_VERSION } from "./constants";

const ASSET_LINKS = JSON.stringify([
  {
    relation: ["delegate_permission/common.handle_all_urls"],
    target: {
      namespace: "android_app",
      package_name: ANDROID_PACKAGE,
      sha256_cert_fingerprints: [ANDROID_CERT_SHA256],
    },
  },
]);

export function assetLinksResponse(): Response {
  return new Response(ASSET_LINKS, {
    headers: { "Content-Type": "application/json", "Cache-Control": "public, max-age=3600" },
  });
}

export function healthResponse(): Response {
  return new Response(JSON.stringify({ ok: true, version: SERVER_VERSION }), {
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });
}

/** Vinyl record mark used as the Neuma logo. */
const LOGO_SVG = `<svg class="logo" viewBox="0 0 64 64" width="72" height="72" role="img" aria-label="Neuma logo">
<circle cx="32" cy="32" r="30" fill="#2E2F22"/>
<circle cx="32" cy="32" r="23" fill="none" stroke="#4A4B39" stroke-width="1.5"/>
<circle cx="32" cy="32" r="17" fill="none" stroke="#4A4B39" stroke-width="1.5"/>
<circle cx="32" cy="32" r="11" fill="#7C7D5B"/>
<circle cx="32" cy="32" r="2.5" fill="#F2EDE3"/>
</svg>`;

const STYLE = `
:root{--bg:#F2EDE3;--surface:#FFFBF3;--text:#2B2C21;--muted:#5E5F4A;--accent:#7C7D5B;--primary:#5F6045;--on-primary:#F2EDE3;--line:#DAD4C6}
@media (prefers-color-scheme:dark){:root{--bg:#1D1E17;--surface:#2A2B21;--text:#F2EDE3;--muted:#C9C5B5;--accent:#A9AA82;--primary:#A9AA82;--on-primary:#1D1E17;--line:#3D3E31}}
*{box-sizing:border-box}
html,body{margin:0}
body{background:var(--bg);color:var(--text);font:16px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px 16px}
main{width:100%;max-width:420px;background:var(--surface);border:1px solid var(--line);border-radius:28px;padding:32px 24px;text-align:center}
.logo{display:block;margin:0 auto 12px}
h1{font-size:28px;line-height:1.2;margin:0 0 4px;letter-spacing:.5px}
p{margin:0 0 20px;color:var(--muted)}
.code{display:flex;align-items:center;justify-content:center;gap:12px;margin:0 0 24px}
.code output{font:600 32px/1.2 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;letter-spacing:6px;padding:10px 16px;border-radius:16px;background:var(--bg);border:1px solid var(--line)}
.btn{display:block;width:100%;min-height:48px;padding:12px 20px;border-radius:24px;font-family:inherit;font-size:16px;font-weight:500;line-height:24px;text-decoration:none;margin:0 0 12px;border:1px solid var(--accent);cursor:pointer}
.btn:focus-visible{outline:3px solid var(--accent);outline-offset:2px}
.primary{background:var(--primary);border-color:var(--primary);color:var(--on-primary)}
.secondary{background:transparent;color:var(--text)}
.copy{width:auto;display:inline-block;margin:0;min-height:44px;padding:8px 16px;font-size:14px}
small{display:block;color:var(--muted);margin-top:8px}
`;

const SCRIPT = `
var b=document.getElementById("copy");
if(b&&navigator.clipboard){b.hidden=false;b.addEventListener("click",function(){
navigator.clipboard.writeText(b.dataset.code).then(function(){b.textContent="Copied";setTimeout(function(){b.textContent="Copy"},1500)});});}
`;

const PAGE_HEADERS = {
  "Content-Type": "text/html; charset=utf-8",
  "Cache-Control": "public, max-age=300",
  "X-Robots-Tag": "noindex",
  "Referrer-Policy": "no-referrer",
  "X-Content-Type-Options": "nosniff",
  "Content-Security-Policy":
    "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
};

/** Invite page for `code`, which must already be validated against the room-code alphabet (or be null). */
export function invitePage(code: string | null): Response {
  const body = code
    ? `<h1>Neuma</h1>
<p>You're invited to listen together. Open the room in Neuma — you'll be asked before joining.</p>
<div class="code"><output aria-label="Room code">${code}</output>
<button id="copy" class="btn secondary copy" type="button" data-code="${code}" hidden>Copy</button></div>
<a class="btn primary" href="neuma://listen?code=${code}">Open in Neuma</a>
<a class="btn secondary" href="${RELEASES_URL}" rel="noopener">Get Neuma</a>
<small>Room codes expire when everyone leaves.</small>`
    : `<h1>Neuma</h1>
<p>This invite link is missing a valid room code. Ask your friend to share it again.</p>
<a class="btn secondary" href="${RELEASES_URL}" rel="noopener">Get Neuma</a>`;
  const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex">
<meta name="color-scheme" content="light dark">
<title>${code ? `Join ${code} · Neuma` : "Neuma"}</title>
<style>${STYLE}</style>
</head>
<body>
<main>
${LOGO_SVG}
${body}
</main>
${code ? `<script>${SCRIPT}</script>` : ""}
</body>
</html>`;
  return new Response(html, { headers: PAGE_HEADERS });
}
