# Rishah til PHP

PHP-klient til [Rishah](https://rishah.dk) — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller fakturasystem.

Slå modtageren op, send fakturaen, følg leveringen, hent modtagne fakturaer, svar leverandøren og få besked med webhooks. Systemer, der sender for mange virksomheder, kan oprette dem gennem API'et.

```bash
composer require rishah/rishah
```

Kræver PHP 8.1 eller nyere med `curl` og `json`. Ingen andre pakker.

## Kom i gang

Opret en konto på [rishah.dk](https://rishah.dk), og lav en API-nøgle under **Indstillinger → API**. API'et følger med pakkerne 20, 100 og 250 og med Enterprise.

```php
use Rishah\Client;
use Rishah\RishahException;

$rishah = new Client(getenv('RISHAH_NOEGLE'));

$o = $rishah->opslag('5798009169556');          // CVR-, EAN-, moms- eller organisationsnummer
if (!$o['kan_modtage']) {
    exit('Modtageren kan ikke modtage e-fakturaer – send den på mail.');
}

try {
    $svar = $rishah->send($xml, [                 // Peppol BIS 3 eller OIOUBL
        ['filnavn' => 'faktura.pdf', 'indhold' => file_get_contents('faktura.pdf')],
    ]);
    echo $svar['id'], ' ', $svar['status'];       // fx «leveret»
} catch (RishahException $e) {
    if ($e->getFejlkode() === 'dublet') {
        echo 'Sendt før som ', $e->getData()['id'];
    } else {
        echo $e->getFejlkode(), ': ', $e->getMessage();
    }
}
```

## Alle kald

| Metode | Kald |
|---|---|
| `test()` | Prøv nøglen. Svarer med kontoens navn, nummer og pakke. |
| `opslag($nummer, $land = 'DK')` | Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? |
| `send($xml, $bilag = [])` | Send en faktura eller kreditnota. Bilag lægges ind i e-fakturaen. |
| `status($id)` | Status for en sendt faktura. |
| `hent($id, $format = null)` | En sendt faktura med filen og en PDF. |
| `sendte($max = 50, $siden = null)` | Sendte fakturaer, nyeste først. |
| `modtagne($max = 50, $siden = null)` | Modtagne fakturaer, nyeste først. |
| `modtaget($id, $format = null)` | Én modtaget faktura med filen og en PDF. |
| `svar($id, $kode, $grund = null, $tekst = null)` | Svar leverandøren (AB, IP, UQ, CA, RE, AP, PD). |
| `virksomhedOpret($felter)` | Opret en virksomhed, I sender og modtager for (Enterprise). |
| `virksomheder($max = 100, $fra = 0)` | Jeres virksomheder. |
| `virksomhed($id)` | Én af jeres virksomheder. |
| `virksomhedLuk($id, $tilladelseOphoert = false)` | Luk en virksomhed. |
| `webhook($url)` | Adressen, Rishah giver besked til. `''` slår det fra. |
| `kald($handling, $felter)` | Ethvert andet kald i [API-vejledningen](https://rishah.dk/platform/api-vejledning.php). |

`$format` er `'original'`, `'peppol'` eller `'oioubl'`. `$siden` er et tidspunkt som `'2026-12-01T00:00:00+01:00'` og giver kun de nye.

## Sende for mange virksomheder

Et regnskabssystem opretter hver af sine brugeres virksomheder én gang og giver dens id med på de andre kald:

```php
$v = $rishah->virksomhedOpret(['land' => 'DK', 'nummer' => '12345678', 'ekstern_id' => 'kunde-17']);
$id = $v['virksomhed']['id'];

$rishah->send($xml, [], $id);
$rishah->modtagne(50, null, $id);
```

## Webhooks

```php
$h = $rishah->webhook('https://jeres-system.dk/rishah');
// gem $h['hemmelighed'] sikkert

// i jeres modtager:
$indhold = file_get_contents('php://input');
if (!\Rishah\Webhook::tjekSignatur($indhold, $_SERVER['HTTP_X_RISHAH_SIGNATUR'] ?? '', $hemmelighed)) {
    http_response_code(401);
    exit;
}
$besked = json_decode($indhold, true);   // haendelse: modtaget, levering, svar, ordre
```

## Fejl

Alle fejl fra Rishah kastes som `RishahException`:

- `getFejlkode()` – den faste kode, fx `ugyldig_noegle`, `kan_ikke_levere` eller `dublet`. Det er den, jeres program skal reagere på.
- `getMessage()` – en forklaring til et menneske på kontoens sprog.
- `getHttpStatus()` – HTTP-status. 0, hvis Rishah ikke kunne nås.
- `getRetryAfter()` – ved `pause` (429): sekunder, der skal ventes.
- `getData()` – hele fejlsvaret, fx med `id` ved en dublet.
- `erMidlertidig()` – om det kan betale sig at prøve igen om lidt.

Klienten laver selv to koder: `forbindelse` (Rishah kunne ikke nås) og `ugyldigt_svar` (svaret kunne ikke læses). Forkerte felter afvises med `InvalidArgumentException`, før noget sendes.

Beder Rishah om at vente højst 5 sekunder, venter klienten og prøver én gang til. Sæt det fra med `new Client($noegle, forsoegVed429: 0)`.

## Sikkerhed

- Nøglen sendes kun over https og står aldrig i fejltekster eller udskrifter af klienten.
- Klienten følger aldrig omdirigeringer.
- Nøglen hører hjemme på serveren – send den aldrig ud til en browser eller en app.

## Prøver

```bash
python3 proeve/server.py 8091 &
php php/tests/proever.php
```

Kommandoerne køres fra roden af arkivet. `proeve/server.py` er en falsk Rishah bygget efter API-vejledningen. Den samme fil bruges af alle Rishahs klientpakker.

## Licens

MIT. Koden er gratis; brugen af Rishah følger [betingelserne](https://rishah.dk/betingelser.php).
