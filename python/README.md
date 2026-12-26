# rishah

Python-klient til [Rishah](https://rishah.dk) — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller fakturasystem.

Slå modtageren op, send fakturaen, følg leveringen, hent modtagne fakturaer, svar leverandøren og få besked med webhooks. Systemer, der sender for mange virksomheder, kan oprette dem gennem API'et.

```bash
pip install rishah
```

Kræver Python 3.9 eller nyere. Ingen andre pakker.

## Kom i gang

Opret en konto på [rishah.dk](https://rishah.dk), og lav en API-nøgle under **Indstillinger → API**. API'et følger med pakkerne 20, 100 og 250 og med Enterprise.

```python
import os
from rishah import Client, RishahFejl

rishah = Client(os.environ["RISHAH_NOEGLE"])

o = rishah.opslag("5798009169556")              # CVR-, EAN-, moms- eller organisationsnummer
if not o["kan_modtage"]:
    raise SystemExit("Modtageren kan ikke modtage e-fakturaer – send den på mail.")

try:
    with open("faktura.pdf", "rb") as f:
        svar = rishah.send(xml, [{"filnavn": "faktura.pdf", "indhold": f.read()}])   # Peppol BIS 3 eller OIOUBL
    print(svar["id"], svar["status"])           # fx «leveret»
except RishahFejl as e:
    if e.fejlkode == "dublet":
        print("Sendt før som", e.data["id"])
    else:
        raise
```

## Alle kald

| Metode | Kald |
|---|---|
| `test()` | Prøv nøglen. Svarer med kontoens navn, nummer og pakke. |
| `opslag(nummer, land="DK")` | Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? |
| `send(xml, bilag=())` | Send en faktura eller kreditnota. Bilag lægges ind i e-fakturaen. |
| `status(id)` | Status for en sendt faktura. |
| `hent(id, format=None)` | En sendt faktura med filen og en PDF. |
| `sendte(max=50, siden=None)` | Sendte fakturaer, nyeste først. |
| `modtagne(max=50, siden=None)` | Modtagne fakturaer, nyeste først. |
| `modtaget(id, format=None)` | Én modtaget faktura med filen og en PDF. |
| `svar(id, kode, grund=None, tekst=None)` | Svar leverandøren (AB, IP, UQ, CA, RE, AP, PD). |
| `virksomhed_opret(**felter)` | Opret en virksomhed, I sender og modtager for (Enterprise). |
| `virksomheder(max=100, fra=0)` | Jeres virksomheder. |
| `virksomhed(id)` | Én af jeres virksomheder. |
| `virksomhed_luk(id, tilladelse_ophoert=False)` | Luk en virksomhed. |
| `webhook(url)` | Adressen, Rishah giver besked til. Tom tekst slår det fra. |
| `kald(handling, felter)` | Ethvert andet kald i [API-vejledningen](https://rishah.dk/platform/api-vejledning.php). |

`format` er `"original"`, `"peppol"` eller `"oioubl"`. `siden` er et tidspunkt som `"2026-12-01T00:00:00+01:00"` og giver kun de nye. Alle kald, der handler om fakturaer, tager også `virksomhed=`.

## Sende for mange virksomheder

Et regnskabssystem opretter hver af sine brugeres virksomheder én gang og giver dens id med på de andre kald:

```python
v = rishah.virksomhed_opret(land="DK", nummer="12345678", ekstern_id="kunde-17")
vid = v["virksomhed"]["id"]

rishah.send(xml, virksomhed=vid)
rishah.modtagne(50, virksomhed=vid)
```

## Webhooks

```python
from rishah import tjek_signatur

h = rishah.webhook("https://jeres-system.dk/rishah")
# gem h["hemmelighed"] sikkert

# i jeres modtager (fx Flask):
indhold = request.get_data()
if not tjek_signatur(indhold, request.headers.get("X-Rishah-Signatur", ""), hemmelighed):
    abort(401)
besked = json.loads(indhold)
```

Beskeden har `haendelse` (modtaget, levering, svar eller ordre), `data` og `tid`. Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen – ellers passer signaturen ikke.

## Fejl

Alle fejl fra Rishah kastes som `RishahFejl` med `fejlkode`, `str(e)` (beskeden), `http_status` (0, hvis Rishah ikke kunne nås), `retry_after` (sekunder ved `pause`), `data` (hele fejlsvaret) og `er_midlertidig`.

Den faste kode er fx `ugyldig_noegle`, `ingen_api_adgang`, `kan_ikke_levere`, `dublet` eller `ikke_fundet`. Det er den, jeres program skal reagere på; beskeden er en forklaring til et menneske. Ved en dublet står den første fakturas `id` i fejlsvaret. `pause`, `intern_fejl`, `cvr_utilgaengelig` og `forbindelse` er midlertidige: prøv igen om lidt.

Klienten laver selv to koder: `forbindelse` (Rishah kunne ikke nås) og `ugyldigt_svar` (svaret kunne ikke læses). Forkerte felter afvises med `ValueError`, før noget sendes.

Beder Rishah om at vente højst 5 sekunder, venter klienten og prøver én gang til. Sæt det fra med `Client(noegle, forsoeg_ved_429=0)`.

## Sikkerhed

- Nøglen sendes kun over https og står aldrig i fejltekster eller udskrifter af klienten.
- Klienten følger aldrig omdirigeringer.
- Nøglen hører hjemme på serveren – send den aldrig ud til en browser eller en app.

## Prøver

```bash
python3 proeve/server.py 8091 &
cd python && PYTHONPATH=src python3 -m unittest -v tests/test_klient.py
```

Kommandoerne køres fra roden af arkivet. `proeve/server.py` er en falsk Rishah bygget efter API-vejledningen. Den samme fil bruges af alle Rishahs klientpakker.

## Licens

MIT. Koden er gratis; brugen af Rishah følger [betingelserne](https://rishah.dk/betingelser.php).
