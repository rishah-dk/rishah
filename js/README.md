# rishah

JavaScript/TypeScript-klient til [Rishah](https://rishah.dk) — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller fakturasystem.

Slå modtageren op, send fakturaen, følg leveringen, hent modtagne fakturaer, svar leverandøren og få besked med webhooks. Systemer, der sender for mange virksomheder, kan oprette dem gennem API'et.

```bash
npm install rishah
```

Kræver Node.js 18 eller nyere (eller Deno, Bun og andre med `fetch` og WebCrypto). Typer følger med. Ingen andre pakker.

## Kom i gang

Opret en konto på [rishah.dk](https://rishah.dk), og lav en API-nøgle under **Indstillinger → API**. API'et følger med pakkerne 20, 100 og 250 og med Enterprise.

```js
import { readFileSync } from 'node:fs';
import { Rishah, RishahFejl } from 'rishah';

const rishah = new Rishah({ noegle: process.env.RISHAH_NOEGLE });

const o = await rishah.opslag('5798009169556');          // CVR-, EAN-, moms- eller organisationsnummer
if (!o.kan_modtage) throw new Error('Modtageren kan ikke modtage e-fakturaer – send den på mail.');

try {
  const svar = await rishah.send(xml, [                  // Peppol BIS 3 eller OIOUBL
    { filnavn: 'faktura.pdf', indhold: readFileSync('faktura.pdf') },
  ]);
  console.log(svar.id, svar.status);                     // fx «leveret»
} catch (e) {
  if (e instanceof RishahFejl && e.fejlkode === 'dublet') console.log('Sendt før som', e.data.id);
  else throw e;
}
```

## Alle kald

| Metode | Kald |
|---|---|
| `test()` | Prøv nøglen. Svarer med kontoens navn, nummer og pakke. |
| `opslag(nummer, land = 'DK')` | Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? |
| `send(xml, bilag = [])` | Send en faktura eller kreditnota. Bilag lægges ind i e-fakturaen. |
| `status(id)` | Status for en sendt faktura. |
| `hent(id, format?)` | En sendt faktura med filen og en PDF. |
| `sendte(max = 50, siden?)` | Sendte fakturaer, nyeste først. |
| `modtagne(max = 50, siden?)` | Modtagne fakturaer, nyeste først. |
| `modtaget(id, format?)` | Én modtaget faktura med filen og en PDF. |
| `svar(id, kode, { grund, tekst })` | Svar leverandøren (AB, IP, UQ, CA, RE, AP, PD). |
| `virksomhedOpret(felter)` | Opret en virksomhed, I sender og modtager for (Enterprise). |
| `virksomheder(max = 100, fra = 0)` | Jeres virksomheder. |
| `virksomhed(id)` | Én af jeres virksomheder. |
| `virksomhedLuk(id, tilladelseOphoert = false)` | Luk en virksomhed. |
| `webhook(url)` | Adressen, Rishah giver besked til. Tom tekst slår det fra. |
| `kald(handling, felter)` | Ethvert andet kald i [API-vejledningen](https://rishah.dk/platform/api-vejledning.php). |

Alle metoder returnerer et `Promise`. `format` er `'original'`, `'peppol'` eller `'oioubl'`. `siden` er et tidspunkt som `'2026-12-01T00:00:00+01:00'` og giver kun de nye.

## Sende for mange virksomheder

Et regnskabssystem opretter hver af sine brugeres virksomheder én gang og giver dens id med på de andre kald:

```js
const v = await rishah.virksomhedOpret({ land: 'DK', nummer: '12345678', ekstern_id: 'kunde-17' });
const id = v.virksomhed.id;

await rishah.send(xml, [], id);
await rishah.modtagne(50, undefined, id);
```

## Webhooks

```js
import { tjekSignatur } from 'rishah';

const h = await rishah.webhook('https://jeres-system.dk/rishah');
// gem h.hemmelighed sikkert

// i jeres modtager (fx Express med express.raw()):
if (!(await tjekSignatur(req.body, req.get('X-Rishah-Signatur') ?? '', hemmelighed))) {
  return res.sendStatus(401);
}
const besked = JSON.parse(req.body.toString('utf8'));
```

Beskeden har `haendelse` (modtaget, levering, svar eller ordre), `data` og `tid`. Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen – ellers passer signaturen ikke.

## Fejl

Alle fejl fra Rishah kastes som `RishahFejl` med `fejlkode`, `message`, `httpStatus` (0, hvis Rishah ikke kunne nås), `retryAfter` (sekunder ved `pause`), `data` (hele fejlsvaret) og `erMidlertidig`.

Den faste kode er fx `ugyldig_noegle`, `ingen_api_adgang`, `kan_ikke_levere`, `dublet` eller `ikke_fundet`. Det er den, jeres program skal reagere på; beskeden er en forklaring til et menneske. Ved en dublet står den første fakturas `id` i fejlsvaret. `pause`, `intern_fejl`, `cvr_utilgaengelig` og `forbindelse` er midlertidige: prøv igen om lidt.

Klienten laver selv to koder: `forbindelse` (Rishah kunne ikke nås) og `ugyldigt_svar` (svaret kunne ikke læses). Forkerte felter afvises med `TypeError`, før noget sendes.

Beder Rishah om at vente højst 5 sekunder, venter klienten og prøver én gang til. Sæt det fra med `new Rishah({ noegle, forsoegVed429: 0 })`.

## Sikkerhed

- Nøglen sendes kun over https og står aldrig i fejltekster eller udskrifter af klienten.
- Klienten følger aldrig omdirigeringer.
- Nøglen hører hjemme på serveren – send den aldrig ud til en browser eller en app.

## Prøver

```bash
python3 proeve/server.py 8091 &
cd js && npm ci && npm test
```

Kommandoerne køres fra roden af arkivet. `proeve/server.py` er en falsk Rishah bygget efter API-vejledningen. Den samme fil bruges af alle Rishahs klientpakker.

## Licens

MIT. Koden er gratis; brugen af Rishah følger [betingelserne](https://rishah.dk/betingelser.php).
