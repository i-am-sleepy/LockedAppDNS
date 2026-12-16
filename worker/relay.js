// AppDNS relay (Cloudflare Worker). It only wakes the other phone with a content-free FCM push.
// It never decides anything: approvals are signed by the partner's phone and verified on the locked phone.
// The only secret is the Firebase service-account JSON, stored as the Worker secret FCM_SERVICE_ACCOUNT.

const PROJECT = 'appdns-lock';
const FS = `https://firestore.googleapis.com/v1/projects/${PROJECT}/databases/(default)/documents`;
const JWKS_URL = 'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com';
const TYPES = ['request', 'grant', 'tamper'];
// Alerts the locked phone itself may report (the sweep adds 'silent', 'app_removed' and 'back_online').
const CLIENT_TAMPER = ['accessibility_off', 'accessibility_restored', 'permission_revoked', 'private_dns_changed', 'adb_on', 'bad_codes', 'invalid_answer'];
const PING_AFTER_MS = 45 * 60 * 1000;      // quiet this long: wake the phone with a push first
const SILENT_AFTER_MS = 2 * 60 * 60 * 1000; // still quiet after this long: tell the partner

let cachedAccess = null; // { value, exp }
let cachedJwks = null;   // { keys, exp }

const enc = new TextEncoder();
const dec = new TextDecoder();

function b64uToBytes(s) {
  s = s.replace(/-/g, '+').replace(/_/g, '/');
  while (s.length % 4) s += '=';
  const bin = atob(s);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function bytesToB64u(buf) {
  let s = '';
  for (const x of new Uint8Array(buf)) s += String.fromCharCode(x);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), { status, headers: { 'content-type': 'application/json' } });

async function jwks() {
  if (cachedJwks && cachedJwks.exp > Date.now()) return cachedJwks.keys;
  const r = await fetch(JWKS_URL);
  const j = await r.json();
  cachedJwks = { keys: j.keys, exp: Date.now() + 3600e3 };
  return j.keys;
}

// Verifies a Firebase Auth ID token (RS256) and returns its claims.
async function verifyFirebaseToken(idToken) {
  const parts = idToken.split('.');
  if (parts.length !== 3) throw new Error('bad token');
  const header = JSON.parse(dec.decode(b64uToBytes(parts[0])));
  const claims = JSON.parse(dec.decode(b64uToBytes(parts[1])));
  if (header.alg !== 'RS256') throw new Error('bad alg');
  const jwk = (await jwks()).find((k) => k.kid === header.kid);
  if (!jwk) throw new Error('unknown key');
  const key = await crypto.subtle.importKey('jwk', jwk, { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['verify']);
  const ok = await crypto.subtle.verify('RSASSA-PKCS1-v1_5', key, b64uToBytes(parts[2]), enc.encode(parts[0] + '.' + parts[1]));
  if (!ok) throw new Error('bad signature');
  const now = Math.floor(Date.now() / 1000);
  if (claims.aud !== PROJECT || claims.iss !== 'https://securetoken.google.com/' + PROJECT) throw new Error('wrong project');
  if (!claims.sub || claims.exp < now || claims.iat > now + 300) throw new Error('expired');
  return claims;
}

// OAuth access token for Google APIs from the service account (cached ~1 hour).
async function accessToken(sa) {
  if (cachedAccess && cachedAccess.exp > Date.now() + 60e3) return cachedAccess.value;
  const now = Math.floor(Date.now() / 1000);
  const header = bytesToB64u(enc.encode(JSON.stringify({ alg: 'RS256', typ: 'JWT' })));
  const claim = bytesToB64u(enc.encode(JSON.stringify({
    iss: sa.client_email,
    scope: 'https://www.googleapis.com/auth/datastore https://www.googleapis.com/auth/firebase.messaging',
    aud: 'https://oauth2.googleapis.com/token',
    iat: now,
    exp: now + 3600,
  })));
  const pem = sa.private_key.replace(/-----[A-Z ]+-----/g, '').replace(/\s+/g, '');
  const key = await crypto.subtle.importKey('pkcs8', b64uToBytes(pem), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign']);
  const sig = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, enc.encode(header + '.' + claim));
  const jwt = header + '.' + claim + '.' + bytesToB64u(sig);
  const r = await fetch('https://oauth2.googleapis.com/token', {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: 'grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=' + jwt,
  });
  const j = await r.json();
  if (!j.access_token) throw new Error('oauth failed');
  cachedAccess = { value: j.access_token, exp: Date.now() + (j.expires_in || 3600) * 1000 };
  return j.access_token;
}

async function sendPush(token, target, data) {
  return fetch(`https://fcm.googleapis.com/v1/projects/${PROJECT}/messages:send`, {
    method: 'POST',
    headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    body: JSON.stringify({ message: { token: target, data, android: { priority: 'HIGH', ttl: '900s' } } }),
  });
}

async function setAlertState(token, pairId, value) {
  await fetch(`${FS}/pairs/${pairId}?updateMask.fieldPaths=silentAlertFor`, {
    method: 'PATCH',
    headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    body: JSON.stringify({ fields: { silentAlertFor: { stringValue: value } } }),
  });
}

// Dead-man's switch: runs on a cron trigger. A phone that stops checking in is first pinged by push
// (a healthy phone answers even in Doze). No answer for long enough, or a push that bounces because the
// app was uninstalled or its data cleared, alerts the partner. One alert per quiet period.
async function sweep(env) {
  const token = await accessToken(JSON.parse(env.FCM_SERVICE_ACCOUNT));
  const q = await fetch(`${FS}:runQuery`, {
    method: 'POST',
    headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    body: JSON.stringify({
      structuredQuery: {
        from: [{ collectionId: 'pairs' }],
        where: { fieldFilter: { field: { fieldPath: 'state' }, op: 'EQUAL', value: { stringValue: 'paired' } } },
        limit: 500,
      },
    }),
  });
  const rows = await q.json();
  const now = Date.now();
  for (const row of Array.isArray(rows) ? rows : []) {
    const doc = row.document;
    if (!doc) continue;
    const f = doc.fields || {};
    const pairId = doc.name.split('/').pop();
    const str = (k) => (f[k] && f[k].stringValue) || '';
    const ts = (k) => (f[k] && f[k].timestampValue) || '';
    const lastIso = ts('lastSeenAt') || ts('createdAt');
    const approver = str('approverFcm');
    if (!lastIso || !approver) continue;
    const quiet = now - Date.parse(lastIso);
    const alerted = str('silentAlertFor');
    const alert = (kind) => sendPush(token, approver, { type: 'tamper', pairId, ref: kind });

    if (quiet > PING_AFTER_MS) {
      const lock = str('lockFcm');
      if (lock) {
        const ping = await sendPush(token, lock, { type: 'ping', pairId, ref: '' });
        if (ping.status === 404 && alerted !== 'removed:' + lastIso) {          // token gone: app removed or data cleared
          if ((await alert('app_removed')).ok) await setAlertState(token, pairId, 'removed:' + lastIso);
          continue;
        }
      }
      if (quiet > SILENT_AFTER_MS && alerted !== 'silent:' + lastIso && alerted !== 'removed:' + lastIso) {
        if ((await alert('silent')).ok) await setAlertState(token, pairId, 'silent:' + lastIso);
      }
    } else if (alerted) {
      if ((await alert('back_online')).ok) await setAlertState(token, pairId, '');
    }
  }
}

export default {
  async scheduled(controller, env, ctx) {
    ctx.waitUntil(sweep(env));
  },

  async fetch(request, env) {
    if (request.method !== 'POST') return json({ ok: true, service: 'appdns-relay' });

    let claims;
    try {
      const idToken = (request.headers.get('authorization') || '').replace(/^Bearer /i, '');
      claims = await verifyFirebaseToken(idToken);
    } catch (e) {
      return json({ error: 'unauthorized' }, 401);
    }

    try {
      const { pairId, to, type, ref } = await request.json();
      if (!/^[0-9a-f]{32}$/.test(pairId || '') || !['approver', 'lock'].includes(to) ||
          !TYPES.includes(type) || !/^[0-9A-Za-z_-]{0,64}$/.test(ref || '')) {
        return json({ error: 'bad request' }, 400);
      }

      if (type === 'tamper' && (to !== 'approver' || !CLIENT_TAMPER.includes(ref))) return json({ error: 'bad request' }, 400);

      const token = await accessToken(JSON.parse(env.FCM_SERVICE_ACCOUNT));
      const r = await fetch(`${FS}/pairs/${pairId}`, { headers: { authorization: 'Bearer ' + token } });
      const f = (await r.json()).fields;
      if (!f) return json({ error: 'unknown pair' }, 404);
      const str = (k) => f[k] && f[k].stringValue;
      if (str('state') !== 'paired') return json({ error: 'not paired' }, 409);

      // The caller must be the OTHER party of this pairing.
      const caller = to === 'approver' ? str('lockUid') : str('approverUid');
      if (caller !== claims.sub) return json({ error: 'forbidden' }, 403);

      const target = to === 'approver' ? str('approverFcm') : str('lockFcm');
      if (!target) return json({ error: 'no push token yet' }, 409);

      const res = await sendPush(token, target, { type, pairId, ref: ref || '' });
      return json({ ok: res.ok, status: res.status }, res.ok ? 200 : 502);
    } catch (e) {
      return json({ error: 'server error' }, 500);
    }
  },
};
