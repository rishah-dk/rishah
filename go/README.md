# Rishah til Go

Go-klient til [Rishah](https://rishah.dk) — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller fakturasystem.

Slå modtageren op, send fakturaen, følg leveringen, hent modtagne fakturaer, svar leverandøren og få besked med webhooks. Systemer, der sender for mange virksomheder, kan oprette dem gennem API'et.

```bash
go get github.com/rishah-dk/rishah/go
```

Kræver Go 1.21 eller nyere. Ingen andre pakker.

## Kom i gang

Opret en konto på [rishah.dk](https://rishah.dk), og lav en API-nøgle under **Indstillinger → API**. API'et følger med pakkerne 20, 100 og 250 og med Enterprise.

```go
import (
	"context"
	"errors"
	"fmt"
	"os"

	"github.com/rishah-dk/rishah/go"
)

ctx := context.Background()
r, err := rishah.New(os.Getenv("RISHAH_NOEGLE"))
if err != nil { /* nøglen er tom */ }

o, err := r.Opslag(ctx, "5798009169556", "DK", "")   // CVR-, EAN-, moms- eller organisationsnummer
if err == nil && o["kan_modtage"] != true {
	// modtageren kan ikke modtage e-fakturaer – send den på mail
}

pdf, _ := os.ReadFile("faktura.pdf")
s, err := r.Send(ctx, xml, []rishah.Bilag{{Filnavn: "faktura.pdf", Indhold: pdf}}, "")   // Peppol BIS 3 eller OIOUBL
var f *rishah.Fejl
switch {
case errors.As(err, &f) && f.Fejlkode == "dublet":
	fmt.Println("Sendt før som", f.Data["id"])
case err != nil:
	return err
default:
	fmt.Println(s["id"], s["status"])               // fx «leveret»
}
```

## Alle kald

| Metode | Kald |
|---|---|
| `Test(ctx, virksomhed)` | Prøv nøglen. Svarer med kontoens navn, nummer og pakke. |
| `Opslag(ctx, nummer, land, virksomhed)` | Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? |
| `Send(ctx, xml, bilag, virksomhed)` | Send en faktura eller kreditnota. Bilag lægges ind i e-fakturaen. |
| `Status(ctx, id, virksomhed)` | Status for en sendt faktura. |
| `Hent(ctx, id, format, virksomhed)` | En sendt faktura med filen og en PDF. |
| `Sendte(ctx, max, siden, virksomhed)` | Sendte fakturaer, nyeste først. |
| `Modtagne(ctx, max, siden, virksomhed)` | Modtagne fakturaer, nyeste først. |
| `Modtaget(ctx, id, format, virksomhed)` | Én modtaget faktura med filen og en PDF. |
| `Svar(ctx, id, kode, grund, tekst, virksomhed)` | Svar leverandøren (AB, IP, UQ, CA, RE, AP, PD). |
| `VirksomhedOpret(ctx, felter)` | Opret en virksomhed, I sender og modtager for (Enterprise). |
| `Virksomheder(ctx, max, fra)` | Jeres virksomheder. |
| `Virksomhed(ctx, id)` | Én af jeres virksomheder. |
| `VirksomhedLuk(ctx, id, tilladelseOphoert)` | Luk en virksomhed. |
| `Webhook(ctx, url)` | Adressen, Rishah giver besked til. Tom tekst slår det fra. |
| `Kald(ctx, handling, felter, virksomhed)` | Ethvert andet kald i [API-vejledningen](https://rishah.dk/platform/api-vejledning.php). |

Svarene er `map[string]any`. Tom tekst betyder «ikke givet»: `virksomhed` `""` er jeres egen konto, og `format` `""` er jeres standard (ellers `"original"`, `"peppol"` eller `"oioubl"`). `siden` er et tidspunkt som `"2026-12-01T00:00:00+01:00"` og giver kun de nye. Klienten må deles mellem goroutiner.

## Sende for mange virksomheder

Et regnskabssystem opretter hver af sine brugeres virksomheder én gang og giver dens id med på de andre kald:

```go
v, err := r.VirksomhedOpret(ctx, map[string]any{"land": "DK", "nummer": "12345678", "ekstern_id": "kunde-17"})
id := v["virksomhed"].(map[string]any)["id"].(string)

r.Send(ctx, xml, nil, id)
r.Modtagne(ctx, 50, "", id)
```

## Webhooks

```go
h, err := r.Webhook(ctx, "https://jeres-system.dk/rishah")
// gem h["hemmelighed"] sikkert

// i jeres modtager:
indhold, _ := io.ReadAll(req.Body)
if !rishah.TjekSignatur(indhold, req.Header.Get("X-Rishah-Signatur"), hemmelighed) {
	w.WriteHeader(http.StatusUnauthorized)
	return
}
```

Beskeden har `haendelse` (modtaget, levering, svar eller ordre), `data` og `tid`. Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen – ellers passer signaturen ikke.

## Fejl

Alle fejl fra Rishah er `*rishah.Fejl` med `Fejlkode`, `Besked`, `HTTPStatus` (0, hvis Rishah ikke kunne nås), `RetryAfter` (sekunder ved `pause`), `Data` (hele fejlsvaret) og `Midlertidig()`. Find den med `errors.As`.

Den faste kode er fx `ugyldig_noegle`, `ingen_api_adgang`, `kan_ikke_levere`, `dublet` eller `ikke_fundet`. Det er den, jeres program skal reagere på; beskeden er en forklaring til et menneske. Ved en dublet står den første fakturas `id` i fejlsvaret. `pause`, `intern_fejl`, `cvr_utilgaengelig` og `forbindelse` er midlertidige: prøv igen om lidt.

Klienten laver selv to koder: `forbindelse` (Rishah kunne ikke nås) og `ugyldigt_svar` (svaret kunne ikke læses). Forkerte felter giver en fejl, der pakker `rishah.ErrUgyldigtInput` ind (`errors.Is`), før noget sendes.

Beder Rishah om at vente højst 5 sekunder, venter klienten og prøver én gang til. Sæt det fra med `rishah.New(noegle, rishah.MedForsoegVed429(0))`.

## Sikkerhed

- Nøglen sendes kun over https og står aldrig i fejltekster eller udskrifter af klienten.
- Klienten følger aldrig omdirigeringer.
- Nøglen hører hjemme på serveren – send den aldrig ud til en browser eller en app.

## Prøver

```bash
python3 proeve/server.py 8091 &
cd go && go test -v ./...
```

Kommandoerne køres fra roden af arkivet. `proeve/server.py` er en falsk Rishah bygget efter API-vejledningen. Den samme fil bruges af alle Rishahs klientpakker.

## Licens

MIT. Koden er gratis; brugen af Rishah følger [betingelserne](https://rishah.dk/betingelser.php).
