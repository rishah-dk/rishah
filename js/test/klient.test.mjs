// De 14 prøver mod den falske Rishah (proeve/server.py på port 8091).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { Rishah, RishahFejl, tjekSignatur } from '../dist/index.js';

const ADR = 'http://127.0.0.1:8091';
const r = new Rishah({ noegle: 'rsh_test_gyldig', adresse: ADR });
const sidste = async () => (await fetch(ADR + '/_sidste')).json();
const antal = async () => (await (await fetch(ADR + '/_antal')).json()).antal;
const fejl = async (p) => {
  try { await p; } catch (e) { if (e instanceof RishahFejl) return e; throw e; }
  assert.fail('Der skulle være kastet en RishahFejl.');
};

test('nøglen virker, og kaldet er POST med JSON', async () => {
  assert.equal((await r.test()).virksomhed, 'Rishah ApS');
  const s = await sidste();
  assert.equal(s.sti, '/platform/api/v1.php');
  assert.deepEqual(s.krop, { handling: 'test' });
  assert.match(s.agent, /^rishah-js\//);
  assert.match(s.type, /^application\/json/);
  assert.equal(s.accept, 'application/json');
});

test('opslag: EAN-nummer og land sendes rigtigt', async () => {
  assert.equal((await r.opslag(' 5798009169556 ', 'dk')).kan_modtage, true);
  assert.deepEqual((await sidste()).krop, { handling: 'opslag', land: 'DK', nummer: '5798009169556' });
  assert.equal((await r.opslag('12345678')).kan_modtage, false);
});

test('send: XML og bilag base64-kodet', async () => {
  const s = await r.send('<Invoice><cbc:ID>1001</cbc:ID></Invoice>', [{ filnavn: 'faktura.pdf', indhold: new TextEncoder().encode('%PDF-1.7 x') }]);
  assert.equal(s.id, 's_1001');
  assert.deepEqual((await sidste()).krop.bilag, [{ filnavn: 'faktura.pdf', fil_base64: Buffer.from('%PDF-1.7 x').toString('base64') }]);
});

test('ulovligt input sendes aldrig', async () => {
  const før = await antal();
  const x = new Uint8Array([1]);
  assert.throws(() => r.send('ikke xml'), TypeError);
  assert.throws(() => r.send('<Invoice/>', Array(21).fill({ filnavn: 'a.pdf', indhold: x })), TypeError);
  assert.throws(() => r.send('<Invoice/>', [{ filnavn: '', indhold: x }]), TypeError);
  assert.throws(() => r.svar('x1', 'NEJ'), TypeError);
  assert.throws(() => r.svar('x1', 'RE', { grund: 'XYZ' }), TypeError);
  assert.throws(() => r.sendte(0), TypeError);
  assert.throws(() => r.sendte(10, '1. december'), TypeError);
  assert.throws(() => r.opslag(''), TypeError);
  assert.throws(() => r.opslag('123', 'Danmark'), TypeError);
  assert.throws(() => r.virksomhedOpret({ land: 'DK', nummer: '1', farve: 'blå' }), TypeError);
  assert.throws(() => r.virksomhedOpret({ land: 'FR', nummer: '1' }), TypeError);
  assert.throws(() => r.webhook('http://eksempel.dk/hook'), TypeError);
  assert.throws(() => r.status('a b'), TypeError);
  assert.throws(() => r.kald('Send!'), TypeError);
  assert.equal(await antal(), før);
});

test('forkert nøgle giver ugyldig_noegle, og nøglen står ikke i fejlen', async () => {
  const e = await fejl(new Rishah({ noegle: 'rsh_forkert_hemmelig', adresse: ADR }).test());
  assert.equal(e.fejlkode, 'ugyldig_noegle');
  assert.equal(e.httpStatus, 401);
  assert.equal(e.erMidlertidig, false);
  assert.ok(!String(e).includes('rsh_forkert_hemmelig') && !e.stack.includes('rsh_forkert_hemmelig'));
});

test('pakke uden API giver ingen_api_adgang', async () => {
  const e = await fejl(new Rishah({ noegle: 'rsh_test_ingenapi', adresse: ADR }).test());
  assert.equal(e.fejlkode, 'ingen_api_adgang');
  assert.equal(e.httpStatus, 403);
});

test('429: klienten venter og prøver igen', async () => {
  await fetch(ADR + '/_nulstil');
  const før = await antal();
  assert.equal((await new Rishah({ noegle: 'rsh_test_travl', adresse: ADR }).test()).ok, true);
  assert.equal(await antal(), før + 2);
});

test('429 uden genforsøg giver pause med ventetid', async () => {
  await fetch(ADR + '/_nulstil');
  const e = await fejl(new Rishah({ noegle: 'rsh_test_travl', adresse: ADR, forsoegVed429: 0 }).test());
  assert.equal(e.fejlkode, 'pause');
  assert.equal(e.retryAfter, 1);
  assert.equal(e.erMidlertidig, true);
});

test('dublet giver 409 med den førstes id', async () => {
  const e = await fejl(r.send('<Invoice><cbc:ID>DUBLET</cbc:ID></Invoice>'));
  assert.equal(e.fejlkode, 'dublet');
  assert.equal(e.httpStatus, 409);
  assert.equal(e.data.id, 'x1');
});

test('status, hent, modtagne og svar; ikke_fundet og intern_fejl', async () => {
  assert.equal((await r.status('x1')).status, 'leveret');
  assert.equal((await r.hent('x1', 'oioubl')).xml, '<Invoice/>');
  assert.deepEqual((await sidste()).krop, { handling: 'hent', id: 'x1', format: 'oioubl' });
  assert.equal((await r.modtagne(10, '2026-12-01T00:00:00+01:00')).modtagne.length, 1);
  assert.deepEqual((await sidste()).krop, { handling: 'modtagne', max: 10, siden: '2026-12-01T00:00:00+01:00' });
  assert.equal((await r.svar('x1', 'ap')).status, 'AP');
  assert.equal((await r.modtaget('x1')).afsender, 'Leverandør ApS');
  assert.equal((await r.sendte()).sendte.length, 1);
  let e = await fejl(r.status('findes-ikke'));
  assert.deepEqual([e.fejlkode, e.httpStatus], ['ikke_fundet', 404]);
  e = await fejl(r.test('boom'));
  assert.deepEqual([e.fejlkode, e.httpStatus, e.erMidlertidig], ['intern_fejl', 500, true]);
});

test('virksomheder: opret, list og send for en virksomhed', async () => {
  const v = await r.virksomhedOpret({ land: 'dk', nummer: '12345678', ekstern_id: 'kunde-17' });
  assert.deepEqual((await sidste()).krop, { handling: 'virksomhed_opret', land: 'DK', nummer: '12345678', ekstern_id: 'kunde-17' });
  const id = v.virksomhed.id;
  assert.equal((await r.virksomheder(10, 0)).i_alt, 1);
  assert.equal((await r.virksomhed(id)).virksomhed.status, 'aktiv');
  await r.send('<Invoice><cbc:ID>2002</cbc:ID></Invoice>', [], id);
  assert.equal((await sidste()).krop.virksomhed, id);
  assert.equal((await r.virksomhedLuk(id, true)).virksomhed.status, 'lukket');
  assert.deepEqual((await sidste()).krop, { handling: 'virksomhed_luk', id, tilladelse_ophoert: true });
});

test('adresse uden https og tom nøgle afvises; nøglen vises ikke', async () => {
  assert.throws(() => new Rishah({ noegle: 'rsh_x', adresse: 'http://rishah.dk' }), TypeError);
  assert.throws(() => new Rishah({ noegle: ' ' }), TypeError);
  assert.throws(() => new Rishah({ noegle: 'rsh x' }), TypeError);
  const k = new Rishah({ noegle: 'rsh_hemmelig_noegle', adresse: ADR });
  const { inspect } = await import('node:util');
  assert.ok(!JSON.stringify(k).includes('rsh_hemmelig_noegle'));
  assert.ok(!inspect(k, { showHidden: true, depth: 5 }).includes('rsh_hemmelig_noegle'));
});

test('ingen server giver forbindelse, og omdirigeringer følges ikke', async () => {
  let e = await fejl(new Rishah({ noegle: 'rsh_x', adresse: 'http://127.0.0.1:1', sekunder: 3 }).test());
  assert.deepEqual([e.fejlkode, e.erMidlertidig], ['forbindelse', true]);
  const før = await antal();
  e = await fejl(new Rishah({ noegle: 'rsh_test_omdiriger', adresse: ADR }).test());
  assert.deepEqual([e.fejlkode, e.httpStatus], ['ugyldigt_svar', 308]);
  assert.equal(await antal(), før + 1);
});

test('webhook: sæt adressen og tjek signaturen', async () => {
  const hem = (await r.webhook('https://eksempel.dk/rishah')).hemmelighed;
  const indhold = '{"haendelse":"modtaget","data":{"id":"x1"},"tid":"2026-12-26T10:00:00+01:00"}';
  const sig = 'sha256=' + createHmac('sha256', hem).update(indhold).digest('hex');
  assert.equal(await tjekSignatur(indhold, sig, hem), true);
  assert.equal(await tjekSignatur(new TextEncoder().encode(indhold), sig, hem), true);
  assert.equal(await tjekSignatur(indhold + ' ', sig, hem), false);
  assert.equal(await tjekSignatur(indhold, sig.toUpperCase(), hem), false);
  assert.equal(await tjekSignatur(indhold, sig, 'forkert'), false);
  assert.equal(await tjekSignatur(indhold, '', hem), false);
  assert.equal((await r.webhook('')).webhook, null);
});
