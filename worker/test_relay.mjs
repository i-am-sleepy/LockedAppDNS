// Offline test of relay.js: all network calls are stubbed. Run: node test_relay.mjs
import { readFileSync } from 'node:fs';
import { webcrypto as crypto, generateKeyPairSync } from 'node:crypto';
import assert from 'node:assert/strict';

const src = readFileSync(new URL('./relay.js', import.meta.url), 'utf8').replace('export default {', 'globalThis.__worker = {');
(0, eval)(src);
const worker = globalThis.__worker;

const enc = new TextEncoder();
const b64u = (b) => Buffer.from(b).toString('base64url');
const PROJECT = 'appdns-lock';

// "Google" signing key for Firebase ID tokens + a service-account key
const goog = await crypto.subtle.generateKey({ name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-256' }, true, ['sign', 'verify']);
const gjwk = { ...(await crypto.subtle.exportKey('jwk', goog.publicKey)), kid: 'k1', alg: 'RS256', use: 'sig' };
const sa = generateKeyPairSync('rsa', { modulusLength: 2048, privateKeyEncoding: { type: 'pkcs8', format: 'pem' }, publicKeyEncoding: { type: 'spki', format: 'pem' } });
const env = { FCM_SERVICE_ACCOUNT: JSON.stringify({ client_email: 'relay@appdns-lock.iam.gserviceaccount.com', private_key: sa.privateKey }) };

async function idToken({ sub = 'lockUid1', aud = PROJECT, iss = 'https://securetoken.google.com/' + PROJECT, exp = Math.floor(Date.now() / 1000) + 3600, key = goog.privateKey, kid = 'k1' } = {}) {
  const h = b64u(enc.encode(JSON.stringify({ alg: 'RS256', kid, typ: 'JWT' })));
  const c = b64u(enc.encode(JSON.stringify({ sub, aud, iss, exp, iat: Math.floor(Date.now() / 1000) - 5 })));
  const sig = await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, enc.encode(h + '.' + c));
  return h + '.' + c + '.' + b64u(sig);
}

let pairFields, sent, oauthCalls = 0;
globalThis.fetch = async (url, init = {}) => {
  const u = String(url);
  if (u.includes('securetoken@system')) return Response.json({ keys: [gjwk] });
  if (u === 'https://oauth2.googleapis.com/token') {
    oauthCalls++;
    // verify the service-account JWT really is signed by the service-account key
    const jwt = new URLSearchParams(init.body).get('assertion').split('.');
    const ok = await crypto.subtle.verify('RSASSA-PKCS1-v1_5', await crypto.subtle.importKey('spki', Buffer.from(sa.publicKey.replace(/-----[A-Z ]+-----/g, '').replace(/\s+/g, ''), 'base64'), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['verify']), Buffer.from(jwt[2], 'base64url'), enc.encode(jwt[0] + '.' + jwt[1]));
    assert.ok(ok, 'service account JWT signature');
    return Response.json({ access_token: 'ya29.test', expires_in: 3600 });
  }
  if (u.includes('/documents/pairs/')) return Response.json(pairFields ? { fields: pairFields } : {});
  if (u.includes('messages:send')) { sent = JSON.parse(init.body); return Response.json({ name: 'ok' }); }
  throw new Error('unexpected fetch ' + u);
};

const S = (v) => ({ stringValue: v });
const PID = '0123456789abcdef0123456789abcdef';
const call = async (body, token) => worker.fetch(new Request('https://x/notify', { method: 'POST', headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' }, body: JSON.stringify(body) }), env);
const base = { pairId: PID, to: 'approver', type: 'request', ref: 'abc123' };
const reset = () => { sent = null; pairFields = { state: S('paired'), lockUid: S('lockUid1'), approverUid: S('apprUid1'), lockFcm: S('LOCKTOKEN'), approverFcm: S('APPRTOKEN') }; };

reset(); let r = await call(base, await idToken());
assert.equal(r.status, 200); assert.equal(sent.message.token, 'APPRTOKEN');
assert.deepEqual(sent.message.data, { type: 'request', pairId: PID, ref: 'abc123' }); assert.equal(sent.message.android.priority, 'HIGH');

reset(); r = await call({ ...base, to: 'lock', type: 'grant' }, await idToken({ sub: 'apprUid1' }));
assert.equal(r.status, 200); assert.equal(sent.message.token, 'LOCKTOKEN');

reset(); r = await call(base, await idToken({ sub: 'apprUid1' }));                 // approver pretending to be the lock
assert.equal(r.status, 403); assert.equal(sent, null);
reset(); r = await call({ ...base, to: 'lock' }, await idToken({ sub: 'lockUid1' })); // lock notifying itself
assert.equal(r.status, 403);
reset(); r = await call(base, await idToken({ sub: 'stranger' }));
assert.equal(r.status, 403);

reset(); r = await call(base, 'not.a.jwt'); assert.equal(r.status, 401);
reset(); r = await call(base, ''); assert.equal(r.status, 401);
reset(); r = await call(base, await idToken({ aud: 'other-project' })); assert.equal(r.status, 401);
reset(); r = await call(base, await idToken({ iss: 'https://securetoken.google.com/other' })); assert.equal(r.status, 401);
reset(); r = await call(base, await idToken({ exp: Math.floor(Date.now() / 1000) - 10 })); assert.equal(r.status, 401);
const evil = await crypto.subtle.generateKey({ name: 'RSASSA-PKCS1-v1_5', modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-256' }, true, ['sign', 'verify']);
reset(); r = await call(base, await idToken({ key: evil.privateKey })); assert.equal(r.status, 401);   // forged signature
reset(); r = await call(base, await idToken({ kid: 'nope' })); assert.equal(r.status, 401);

reset(); r = await call({ ...base, pairId: 'xyz' }, await idToken()); assert.equal(r.status, 400);
reset(); r = await call({ ...base, to: 'both' }, await idToken()); assert.equal(r.status, 400);
reset(); r = await call({ ...base, type: 'format-disk' }, await idToken()); assert.equal(r.status, 400);
reset(); r = await call({ ...base, ref: 'a b;c' }, await idToken()); assert.equal(r.status, 400);

reset(); pairFields = null; r = await call(base, await idToken()); assert.equal(r.status, 404);
reset(); pairFields.state = S('claimed'); r = await call(base, await idToken()); assert.equal(r.status, 409);
reset(); delete pairFields.approverFcm; r = await call(base, await idToken()); assert.equal(r.status, 409);

assert.equal(oauthCalls, 1, 'access token is cached across requests');
console.log('relay.js: all checks passed');
