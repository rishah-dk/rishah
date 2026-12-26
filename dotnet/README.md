# Rishah

.NET-klient til [Rishah](https://rishah.dk) — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller fakturasystem.

Slå modtageren op, send fakturaen, følg leveringen, hent modtagne fakturaer, svar leverandøren og få besked med webhooks. Systemer, der sender for mange virksomheder, kan oprette dem gennem API'et.

```bash
dotnet add package Rishah
```

Kræver .NET 8 eller nyere. Ingen andre pakker.

## Kom i gang

Opret en konto på [rishah.dk](https://rishah.dk), og lav en API-nøgle under **Indstillinger → API**. API'et følger med pakkerne 20, 100 og 250 og med Enterprise.

```csharp
using Rishah;

using var rishah = new RishahClient(Environment.GetEnvironmentVariable("RISHAH_NOEGLE")!);

var o = await rishah.OpslagAsync("5798009169556");            // CVR-, EAN-, moms- eller organisationsnummer
if (!o.GetProperty("kan_modtage").GetBoolean())
    throw new Exception("Modtageren kan ikke modtage e-fakturaer – send den på mail.");

try
{
    var svar = await rishah.SendAsync(xml, new[] {            // Peppol BIS 3 eller OIOUBL
        new Bilag("faktura.pdf", File.ReadAllBytes("faktura.pdf")),
    });
    Console.WriteLine($"{svar.GetProperty("id")} {svar.GetProperty("status")}");   // fx «leveret»
}
catch (RishahException e) when (e.Fejlkode == "dublet")
{
    Console.WriteLine($"Sendt før som {e.Svar?.GetProperty("id")}");
}
```

## Alle kald

| Metode | Kald |
|---|---|
| `TestAsync()` | Prøv nøglen. Svarer med kontoens navn, nummer og pakke. |
| `OpslagAsync(nummer, land = "DK")` | Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? |
| `SendAsync(xml, bilag = null)` | Send en faktura eller kreditnota. Bilag lægges ind i e-fakturaen. |
| `StatusAsync(id)` | Status for en sendt faktura. |
| `HentAsync(id, format = null)` | En sendt faktura med filen og en PDF. |
| `SendteAsync(max = 50, siden = null)` | Sendte fakturaer, nyeste først. |
| `ModtagneAsync(max = 50, siden = null)` | Modtagne fakturaer, nyeste først. |
| `ModtagetAsync(id, format = null)` | Én modtaget faktura med filen og en PDF. |
| `SvarAsync(id, kode, grund = null, tekst = null)` | Svar leverandøren (AB, IP, UQ, CA, RE, AP, PD). |
| `VirksomhedOpretAsync(felter)` | Opret en virksomhed, I sender og modtager for (Enterprise). |
| `VirksomhederAsync(max = 100, fra = 0)` | Jeres virksomheder. |
| `VirksomhedAsync(id)` | Én af jeres virksomheder. |
| `VirksomhedLukAsync(id, tilladelseOphoert = false)` | Luk en virksomhed. |
| `WebhookAsync(url)` | Adressen, Rishah giver besked til. Tom tekst slår det fra. |
| `KaldAsync(handling, felter)` | Ethvert andet kald i [API-vejledningen](https://rishah.dk/platform/api-vejledning.php). |

Svarene er `JsonElement`. `format` er `"original"`, `"peppol"` eller `"oioubl"`. `siden` er et tidspunkt som `"2026-12-01T00:00:00+01:00"` og giver kun de nye. Alle kald, der handler om fakturaer, tager også `virksomhed:`, og alle tager en `CancellationToken`.

## Sende for mange virksomheder

Et regnskabssystem opretter hver af sine brugeres virksomheder én gang og giver dens id med på de andre kald:

```csharp
var v = await rishah.VirksomhedOpretAsync(new Dictionary<string, object?> {
    ["land"] = "DK", ["nummer"] = "12345678", ["ekstern_id"] = "kunde-17",
});
var id = v.GetProperty("virksomhed").GetProperty("id").GetString();

await rishah.SendAsync(xml, virksomhed: id);
await rishah.ModtagneAsync(50, virksomhed: id);
```

## Webhooks

```csharp
var h = await rishah.WebhookAsync("https://jeres-system.dk/rishah");
// gem h.GetProperty("hemmelighed") sikkert

// i jeres modtager (ASP.NET Core):
using var ms = new MemoryStream();
await Request.Body.CopyToAsync(ms);
var indhold = ms.ToArray();
if (!Webhook.TjekSignatur(indhold, Request.Headers["X-Rishah-Signatur"].ToString(), hemmelighed))
    return Unauthorized();
```

Beskeden har `haendelse` (modtaget, levering, svar eller ordre), `data` og `tid`. Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen – ellers passer signaturen ikke.

## Fejl

Alle fejl fra Rishah kastes som `RishahException` med `Fejlkode`, `Message`, `HttpStatus` (0, hvis Rishah ikke kunne nås), `RetryAfter` (sekunder ved `pause`), `Svar` (hele fejlsvaret) og `ErMidlertidig`.

Den faste kode er fx `ugyldig_noegle`, `ingen_api_adgang`, `kan_ikke_levere`, `dublet` eller `ikke_fundet`. Det er den, jeres program skal reagere på; beskeden er en forklaring til et menneske. Ved en dublet står den første fakturas `id` i fejlsvaret. `pause`, `intern_fejl`, `cvr_utilgaengelig` og `forbindelse` er midlertidige: prøv igen om lidt.

Klienten laver selv to koder: `forbindelse` (Rishah kunne ikke nås) og `ugyldigt_svar` (svaret kunne ikke læses). Forkerte felter afvises med `ArgumentException`, før noget sendes.

Beder Rishah om at vente højst 5 sekunder, venter klienten og prøver én gang til. Sæt det fra med `new RishahClient(noegle, forsoegVed429: 0)`.

## Sikkerhed

- Nøglen sendes kun over https og står aldrig i fejltekster eller udskrifter af klienten.
- Klienten følger aldrig omdirigeringer.
- Nøglen hører hjemme på serveren – send den aldrig ud til en browser eller en app.

## Prøver

```bash
python3 proeve/server.py 8091 &
dotnet run --project dotnet/tests/Proever
```

Kommandoerne køres fra roden af arkivet. `proeve/server.py` er en falsk Rishah bygget efter API-vejledningen. Den samme fil bruges af alle Rishahs klientpakker.

## Licens

MIT. Koden er gratis; brugen af Rishah følger [betingelserne](https://rishah.dk/betingelser.php).
