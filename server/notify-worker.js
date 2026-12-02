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


// ---------- Bot orqali kirish (APK) va ishxona kodini xavfsiz topish ----------
// Ma'lumotlar Firebase'da bot tokenidan hosil qilingan, taxmin qilib bo'lmaydigan manzillarda saqlanadi.
async function kpath(env, label) { return 'k' + hex(await hmac(env.BOT_TOKEN, 'gy-path:' + label)).slice(0, 40); }
async function fbGet(env, path) { const r = await fetch(`${env.FIREBASE_URL.replace(/\/$/, '')}/w/${path}.json`); if (!r.ok) return null; try { return await r.json(); } catch { return null; } }
async function fbPut(env, path, data) { await fetch(`${env.FIREBASE_URL.replace(/\/$/, '')}/w/${path}.json`, { method: 'PUT', headers: { 'content-type': 'application/json' }, body: JSON.stringify(data) }); }
async function fbDel(env, path) { await fetch(`${env.FIREBASE_URL.replace(/\/$/, '')}/w/${path}.json`, { method: 'DELETE' }); }
async function apkSig(env, id, at) { return hex(await hmac(env.BOT_TOKEN, 'apk:' + id + ':' + at)); }
async function verifyApk(env, a) {
  if (!a || !/^\d{1,20}$/.test(String(a.id || '')) || !Number.isFinite(Number(a.at))) return null;
  if (!(Date.now() - Number(a.at) < 180 * 86400000)) return null;
  return (await apkSig(env, a.id, a.at)) === String(a.sig || '') ? { id: Number(a.id) } : null;
}
async function authUser(env, body) {
  if (body?.initData) return await verifyInitData(body.initData, env.BOT_TOKEN);
  if (body?.apk) return await verifyApk(env, body.apk);
  return null;
}
async function remember(env, uid, ws, isSuper) {
  const at = Date.now();
  await fbPut(env, await kpath(env, 'u:' + uid), { ws, at });
  if (isSuper) await fbPut(env, await kpath(env, 'default'), { ws, at });
}
async function wsFor(env, uid) {
  const m = await fbGet(env, await kpath(env, 'u:' + uid));
  if (m?.ws) return String(m.ws);
  const d = await fbGet(env, await kpath(env, 'default'));
  return d?.ws ? String(d.ws) : '';
}
const last9 = (v) => String(v || '').replace(/\D/g, '').slice(-9);
// Telefon raqami ro'yxatda (rahbar yoki xodim sifatida, hali ulanmagan) bormi?
async function phoneListed(env, ws, phone) {
  const p = last9(phone); if (p.length !== 9) return false;
  const fb = env.FIREBASE_URL.replace(/\/$/, '');
  const get = async (key) => { const r = await fetch(`${fb}/w/${ws}/kv/${encS(key)}.json`); if (!r.ok) return null; try { return JSON.parse(recon(await r.json()) || 'null'); } catch { return null; } };
  const saas = await get(SAAS), companies = Array.isArray(saas?.companies) ? saas.companies : [];
  if (companies.some((c) => c && c.id !== 'main' && c.status !== 'blocked' && last9(c.phone) === p)) return true;
  const keys = [STAFF, ...companies.filter((c) => c?.id && c.id !== 'main' && c.status !== 'blocked').map((c) => `gy_saas_tenant_${c.id}::${STAFF}`)];
  for (const k of keys) { const rows = await get(k); if (Array.isArray(rows) && rows.some((m) => m && m.active !== false && last9(m.phone) === p)) return true; }
  return false;
}
async function tgApi(env, method, payload) {
  const r = await fetch(`https://api.telegram.org/bot${env.BOT_TOKEN}/${method}`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(payload) });
  try { return await r.json(); } catch { return { ok: false }; }
}
function appUrl(env, extra) { const u = new URL(env.APP_URL || 'https://javoxirmedia0701-cpu.github.io/yangi-dunyo-app/'); for (const [k, v] of Object.entries(extra || {})) if (v) u.searchParams.set(k, v); return u.toString(); }
const RETURN_URL = 'https://javoxirmedia0701-cpu.github.io/yangi-dunyo-app/apk.html';
async function finishLogin(env, t, from, ws, phone) {
  const at = Date.now(), id = String(from.id);
  await fbPut(env, await kpath(env, 'login:' + t), { at, ws, phone: phone || '', user: { id: from.id, first_name: from.first_name || '', last_name: from.last_name || '', username: from.username || '' }, apk: { id, at, sig: await apkSig(env, id, at) } });
  await tgApi(env, 'sendMessage', { chat_id: from.id, text: '✅ Kirish tasdiqlandi. YANGI DUNYO ilovasiga qayting — u o‘zi ochiladi.', reply_markup: { inline_keyboard: [[{ text: '📲 Ilovaga qaytish', url: RETURN_URL }]] } });
}
const askPhone = (env, chat_id, text) => tgApi(env, 'sendMessage', { chat_id, text, reply_markup: { keyboard: [[{ text: '📱 Raqamni ulashish', request_contact: true }]], resize_keyboard: true, one_time_keyboard: true } });
async function onUpdate(env, upd, supers) {
  const msg = upd?.message; if (!msg?.from || msg.from.is_bot || msg.chat?.type !== 'private') return;
  const from = msg.from, uid = String(from.id), ws = await wsFor(env, uid);
  const member = ws ? (await members(env.FIREBASE_URL.replace(/\/$/, ''), ws, supers)).has(uid) : false;
  const pendKey = await kpath(env, 'pend:' + uid);
  if (msg.contact) {
    if (String(msg.contact.user_id || '') !== uid) return tgApi(env, 'sendMessage', { chat_id: from.id, text: 'Iltimos, faqat o‘zingizning raqamingizni «📱 Raqamni ulashish» tugmasi orqali yuboring.' });
    const phone = String(msg.contact.phone_number || '');
    if (!ws || !(member || await phoneListed(env, ws, phone))) return tgApi(env, 'sendMessage', { chat_id: from.id, text: 'Bu raqam (' + phone + ') hali ro‘yxatda yo‘q. Rahbaringiz sizni aynan shu raqam bilan qo‘shsin, so‘ng qayta urinib ko‘ring.', reply_markup: { remove_keyboard: true } });
    await fbPut(env, await kpath(env, 'u:' + uid), { ws, at: Date.now() });
    const pend = await fbGet(env, pendKey);
    if (pend?.t && Date.now() - Number(pend.at || 0) < 15 * 60000) { await fbDel(env, pendKey); await tgApi(env, 'sendMessage', { chat_id: from.id, text: 'Raqam tasdiqlandi.', reply_markup: { remove_keyboard: true } }); return finishLogin(env, pend.t, from, ws, phone); }
    return tgApi(env, 'sendMessage', { chat_id: from.id, text: '✅ Raqam tasdiqlandi. Ilovani oching:', reply_markup: { inline_keyboard: [[{ text: '📱 Ilovani ochish', web_app: { url: appUrl(env, { ws, ph: last9(phone) ? '998' + last9(phone) : '' }) } }]] } });
  }
  const text = String(msg.text || '');
  const m = text.match(/^\/start(?:\s+(\S+))?/); if (!m) return;
  const arg = m[1] || '';
  const lm = arg.match(/^login_([A-Za-z0-9]{16,48})$/);
  if (lm) {
    if (member) return finishLogin(env, lm[1], from, ws, '');
    await fbPut(env, pendKey, { t: lm[1], at: Date.now() });
    return askPhone(env, from.id, 'Ilovaga kirish uchun telefon raqamingizni tasdiqlang. Rahbaringiz sizni qo‘shgan raqam bo‘lishi kerak.');
  }
  if (member) return tgApi(env, 'sendMessage', { chat_id: from.id, text: 'YANGI DUNYO ilovasi:', reply_markup: { inline_keyboard: [[{ text: '📱 Ilovani ochish', web_app: { url: appUrl(env, { ws }) } }]] } });
  return askPhone(env, from.id, 'Assalomu alaykum! Ilovaga kirish uchun telefon raqamingizni tasdiqlang. Rahbaringiz sizni qo‘shgan raqam bo‘lishi kerak.');
}

export default {
  async fetch(req, env, ctx) {
    const origin = env.ALLOWED_ORIGIN || 'https://javoxirmedia0701-cpu.github.io';
    const cors = { 'Access-Control-Allow-Origin': origin, 'Access-Control-Allow-Methods': 'GET, POST, OPTIONS', 'Access-Control-Allow-Headers': 'content-type' };
    const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { ...cors, 'content-type': 'application/json' } });
    if (req.method === 'OPTIONS') return new Response(null, { headers: cors });
    if (!env.BOT_TOKEN || !env.FIREBASE_URL) return json({ ok: false, error: 'not_configured' }, 500);
    const url = new URL(req.url), path = url.pathname.replace(/\/+$/, '') || '/';
    const supers = String(env.SUPER_ADMINS || '').split(',').map((s) => s.trim()).filter(Boolean);
    const whSecret = hex(await hmac(env.BOT_TOKEN, 'gy-webhook')).slice(0, 48);
    // Telegram webhook
    if (path === '/tg' && req.method === 'POST') {
      if (req.headers.get('X-Telegram-Bot-Api-Secret-Token') !== whSecret) return new Response('forbidden', { status: 403 });
      let upd; try { upd = await req.json(); } catch { return new Response('ok'); }
      ctx.waitUntil(onUpdate(env, upd, supers).catch((e) => console.log('upd', e && e.message)));
      return new Response('ok');
    }
    // Webhookni o'rnatish (bir martalik; takror chaqirilsa ham zararsiz)
    if (path === '/setup') {
      const r = await tgApi(env, 'setWebhook', { url: `${url.origin}/tg`, secret_token: whSecret, allowed_updates: ['message'], drop_pending_updates: true });
      return json({ ok: !!r.ok, description: r.description || '' });
    }
    // APK: kirish natijasini so'rash
    if (path === '/login' && req.method === 'GET') {
      const t = String(url.searchParams.get('t') || '');
      if (!/^[A-Za-z0-9]{16,48}$/.test(t)) return json({ ok: false, error: 'bad_token' }, 400);
      const p = await kpath(env, 'login:' + t), rec = await fbGet(env, p);
      if (!rec || !(Date.now() - Number(rec.at || 0) < 15 * 60000)) return json({ ok: false, pending: true });
      await fbDel(env, p);
      return json({ ok: true, user: rec.user, ws: rec.ws || '', phone: rec.phone || '', apk: rec.apk });
    }
    if (req.method !== 'POST') return json({ ok: true, service: 'yangi-dunyo-notify' });
    let body; try { body = await req.json(); } catch { return json({ ok: false, error: 'bad_json' }, 400); }
    const user = await authUser(env, body);
    if (!user?.id) return json({ ok: false, error: 'unauthorized' }, 401);
    const ws = String(body.ws || '');
    if (!/^[A-Z0-9_-]{8,64}$/.test(ws)) return json({ ok: false, error: 'bad_ws' }, 400);
    const allowed = await members(env.FIREBASE_URL.replace(/\/$/, ''), ws, supers);
    if (!allowed.has(String(user.id))) return json({ ok: false, error: 'forbidden' }, 403);
    // A'zo ishxona kodini eslab qolamiz (bot orqali kirishda kerak)
    if (path === '/hello') { await remember(env, String(user.id), ws, supers.includes(String(user.id))); return json({ ok: true }); }
    ctx.waitUntil(remember(env, String(user.id), ws, supers.includes(String(user.id))).catch(() => {}));
    const to = [...new Set((Array.isArray(body.to) ? body.to : []).map(String))].filter((id) => allowed.has(id) && id !== String(user.id)).slice(0, 30);
    const text = String(body.text || '').slice(0, 700);
    if (!text || !to.length) return json({ ok: true, sent: 0 });
    let sent = 0;
    await Promise.all(to.map(async (chat_id) => {
      const r = await fetch(`https://api.telegram.org/bot${env.BOT_TOKEN}/sendMessage`, {
        method: 'POST', headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ chat_id, text, disable_web_page_preview: true, reply_markup: env.APP_URL ? { inline_keyboard: [[{ text: '📱 Ilovani ochish', web_app: { url: appUrl(env, { ws }) } }]] } : undefined }),
      });
      if (r.ok) sent++;
    }));
    return json({ ok: true, sent });
  },
};
