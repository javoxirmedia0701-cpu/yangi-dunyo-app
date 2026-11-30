// YANGI DUNYO — Telegram xabarnoma serveri (Cloudflare Worker)
// Ilova xodimlarga xabar yuborishni so'raydi; server so'rovchini Telegram imzosi orqali tekshiradi
// va faqat shu ishxonada ro'yxatdan o'tgan xodimlarga xabar yuboradi.
// Sozlamalar (Settings → Variables): BOT_TOKEN (Secret), FIREBASE_URL, APP_URL, SUPER_ADMINS, ALLOWED_ORIGIN

const enc = new TextEncoder();

async function hmac(key, msg) {
  const k = await crypto.subtle.importKey('raw', typeof key === 'string' ? enc.encode(key) : key, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', k, enc.encode(msg)));
}
const hex = (b) => [...b].map((x) => x.toString(16).padStart(2, '0')).join('');

// Telegram Mini App initData imzosini tekshirish
async function verifyInitData(initData, botToken) {
  if (!initData || !botToken) return null;
  const p = new URLSearchParams(initData);
  const hash = p.get('hash');
  if (!hash) return null;
  p.delete('hash');
  const dcs = [...p.entries()].sort(([a], [b]) => (a < b ? -1 : 1)).map(([k, v]) => k + '=' + v).join('\n');
  const secret = await hmac('WebAppData', botToken);
  if (hex(await hmac(secret, dcs)) !== hash) return null;
  const age = Date.now() / 1000 - Number(p.get('auth_date') || 0);
  if (!(age < 7 * 86400)) return null;
  try { return JSON.parse(p.get('user') || 'null'); } catch { return null; }
}

// Ilovaning saqlash formatini o'qish (sync qatlamidagi recon bilan bir xil)
const decS = (s) => String(s).replace(/!([0-9a-f]{4})/g, (_, h) => String.fromCharCode(parseInt(h, 16)));
const encS = (s) => String(s).replace(/[^A-Za-z0-9_-]/g, (c) => '!' + ('000' + c.charCodeAt(0).toString(16)).slice(-4));
function recon(n) {
  if (!n || typeof n !== 'object') return null;
  const t = n.t || (n.i ? 'a' : n.f ? 'o' : null), arr = [];
  const cmp = (a, b) => (a.p - b.p) || (a.k < b.k ? -1 : a.k > b.k ? 1 : 0);
  if (t === 'b') return typeof n.v === 'string' ? n.v : null;
  if (t === 'a') { for (const [k, x] of Object.entries(n.i || {})) if (x && typeof x.v === 'string') arr.push({ k, p: +x.p || 0, v: x.v }); arr.sort(cmp); return '[' + arr.map((y) => y.v).join(',') + ']'; }
  if (t === 'o') { for (const [k, x] of Object.entries(n.f || {})) { if (!x) continue; const s = recon(x.n); if (s === null) continue; arr.push({ k, p: +x.p || 0, v: JSON.stringify(decS(k.slice(1))) + ':' + s }); } arr.sort(cmp); return '{' + arr.map((y) => y.v).join(',') + '}'; }
  return null;
}

const STAFF = 'gy_staff_roles_miniapp_prototype_v1', SAAS = 'gy_saas_companies_proto_v1';
const cache = new Map();
async function members(fb, ws, superAdmins) {
  const hit = cache.get(ws);
  if (hit && Date.now() - hit.at < 60000) return hit.ids;
  const ids = new Set(superAdmins);
  const get = async (key) => { const r = await fetch(`${fb}/w/${ws}/kv/${encS(key)}.json`); if (!r.ok) return null; try { return JSON.parse(recon(await r.json()) || 'null'); } catch { return null; } };
  const saas = await get(SAAS);
  const companies = Array.isArray(saas?.companies) ? saas.companies : [];
  for (const c of companies) if (c?.leaderTelegramId && c.status !== 'blocked') ids.add(String(c.leaderTelegramId));
  const keys = [STAFF, ...companies.filter((c) => c?.id && c.id !== 'main' && c.status !== 'blocked').map((c) => `gy_saas_tenant_${c.id}::${STAFF}`)];
  for (const k of keys) { const rows = await get(k); if (Array.isArray(rows)) for (const m of rows) if (m?.telegramId && m.active !== false) ids.add(String(m.telegramId)); }
  cache.set(ws, { at: Date.now(), ids });
  return ids;
}

export default {
  async fetch(req, env) {
    const origin = env.ALLOWED_ORIGIN || 'https://javoxirmedia0701-cpu.github.io';
    const cors = { 'Access-Control-Allow-Origin': origin, 'Access-Control-Allow-Methods': 'POST, OPTIONS', 'Access-Control-Allow-Headers': 'content-type' };
    const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { ...cors, 'content-type': 'application/json' } });
    if (req.method === 'OPTIONS') return new Response(null, { headers: cors });
    if (req.method !== 'POST') return json({ ok: true, service: 'yangi-dunyo-notify' });
    if (!env.BOT_TOKEN || !env.FIREBASE_URL) return json({ ok: false, error: 'not_configured' }, 500);
    let body; try { body = await req.json(); } catch { return json({ ok: false, error: 'bad_json' }, 400); }
    const user = await verifyInitData(body.initData, env.BOT_TOKEN);
    if (!user?.id) return json({ ok: false, error: 'unauthorized' }, 401);
    const ws = String(body.ws || '');
    if (!/^[A-Z0-9_-]{8,64}$/.test(ws)) return json({ ok: false, error: 'bad_ws' }, 400);
    const supers = String(env.SUPER_ADMINS || '').split(',').map((s) => s.trim()).filter(Boolean);
    const allowed = await members(env.FIREBASE_URL.replace(/\/$/, ''), ws, supers);
    if (!allowed.has(String(user.id))) return json({ ok: false, error: 'forbidden' }, 403);
    const to = [...new Set((Array.isArray(body.to) ? body.to : []).map(String))].filter((id) => allowed.has(id) && id !== String(user.id)).slice(0, 30);
    const text = String(body.text || '').slice(0, 700);
    if (!text || !to.length) return json({ ok: true, sent: 0 });
    let sent = 0;
    await Promise.all(to.map(async (chat_id) => {
      const r = await fetch(`https://api.telegram.org/bot${env.BOT_TOKEN}/sendMessage`, {
        method: 'POST', headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ chat_id, text, disable_web_page_preview: true, reply_markup: env.APP_URL ? { inline_keyboard: [[{ text: '📱 Ilovani ochish', web_app: { url: env.APP_URL } }]] } : undefined }),
      });
      if (r.ok) sent++;
    }));
    return json({ ok: true, sent });
  },
};
