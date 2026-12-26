# Rishah til Java

Java-klient til [Rishah](https://rishah.dk) — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller fakturasystem.

Slå modtageren op, send fakturaen, følg leveringen, hent modtagne fakturaer, svar leverandøren og få besked med webhooks. Systemer, der sender for mange virksomheder, kan oprette dem gennem API'et.

```xml
<!-- i <repositories> -->
<repository>
  <id>jitpack.io</id>
  <url>https://jitpack.io</url>
</repository>

<!-- i <dependencies> -->
<dependency>
  <groupId>com.github.rishah-dk</groupId>
  <artifactId>rishah</artifactId>
  <version>v1.0.0</version>
</dependency>
```

Kræver Java 11 eller nyere. Med Gradle: `implementation("com.github.rishah-dk:rishah:v1.0.0")` og `maven("https://jitpack.io")`. Ingen andre pakker.

## Kom i gang

Opret en konto på [rishah.dk](https://rishah.dk), og lav en API-nøgle under **Indstillinger → API**. API'et følger med pakkerne 20, 100 og 250 og med Enterprise.

```java
import dk.rishah.Bilag;
import dk.rishah.Rishah;
import dk.rishah.RishahException;

Rishah rishah = new Rishah(System.getenv("RISHAH_NOEGLE"));

Map<String, Object> o = rishah.opslag("5798009169556");      // CVR-, EAN-, moms- eller organisationsnummer
if (!Boolean.TRUE.equals(o.get("kan_modtage"))) {
    throw new IllegalStateException("Modtageren kan ikke modtage e-fakturaer – send den på mail.");
}

try {
    Map<String, Object> svar = rishah.send(xml, List.of(      // Peppol BIS 3 eller OIOUBL
            new Bilag("faktura.pdf", Files.readAllBytes(Path.of("faktura.pdf")))));
    System.out.println(svar.get("id") + " " + svar.get("status"));   // fx «leveret»
} catch (RishahException e) {
    if (e.getFejlkode().equals("dublet")) {
        System.out.println("Sendt før som " + e.getData().get("id"));
    } else {
        throw e;
    }
}
```

## Alle kald

| Metode | Kald |
|---|---|
| `test()` | Prøv nøglen. Svarer med kontoens navn, nummer og pakke. |
| `opslag(nummer, land)` | Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? |
| `send(xml, bilag)` | Send en faktura eller kreditnota. Bilag lægges ind i e-fakturaen. |
| `status(id)` | Status for en sendt faktura. |
| `hent(id, format)` | En sendt faktura med filen og en PDF. |
| `sendte(max, siden)` | Sendte fakturaer, nyeste først. |
| `modtagne(max, siden)` | Modtagne fakturaer, nyeste først. |
| `modtaget(id, format)` | Én modtaget faktura med filen og en PDF. |
| `svar(id, kode, grund, tekst)` | Svar leverandøren (AB, IP, UQ, CA, RE, AP, PD). |
| `virksomhedOpret(felter)` | Opret en virksomhed, I sender og modtager for (Enterprise). |
| `virksomheder(max, fra)` | Jeres virksomheder. |
| `virksomhed(id)` | Én af jeres virksomheder. |
| `virksomhedLuk(id, tilladelseOphoert)` | Luk en virksomhed. |
| `webhook(url)` | Adressen, Rishah giver besked til. Tom tekst slår det fra. |
| `kald(handling, felter)` | Ethvert andet kald i [API-vejledningen](https://rishah.dk/platform/api-vejledning.php). |

Svarene er `Map<String, Object>` (tal som `Long`, lister som `List`). De fleste metoder har også en kort udgave uden de sidste argumenter. `format` er `"original"`, `"peppol"` eller `"oioubl"`. `siden` er et tidspunkt som `"2026-12-01T00:00:00+01:00"` og giver kun de nye. Klienten må deles mellem tråde.

## Sende for mange virksomheder

Et regnskabssystem opretter hver af sine brugeres virksomheder én gang og giver dens id med på de andre kald:

```java
Map<String, Object> v = rishah.virksomhedOpret(Map.of("land", "DK", "nummer", "12345678", "ekstern_id", "kunde-17"));
String id = (String) ((Map<?, ?>) v.get("virksomhed")).get("id");

Rishah kunde = rishah.forVirksomhed(id);   // alle kald for den virksomhed
kunde.send(xml);
kunde.modtagne();
```

## Webhooks

```java
Map<String, Object> h = rishah.webhook("https://jeres-system.dk/rishah");
// gem h.get("hemmelighed") sikkert

// i jeres modtager:
byte[] indhold = request.getInputStream().readAllBytes();
if (!dk.rishah.Webhook.tjekSignatur(indhold, request.getHeader("X-Rishah-Signatur"), hemmelighed)) {
    response.setStatus(401);
    return;
}
```

Beskeden har `haendelse` (modtaget, levering, svar eller ordre), `data` og `tid`. Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen – ellers passer signaturen ikke.

## Fejl

Alle fejl fra Rishah kastes som `RishahException` med `getFejlkode()`, `getMessage()`, `getHttpStatus()` (0, hvis Rishah ikke kunne nås), `getRetryAfter()` (sekunder ved `pause`), `getData()` (hele fejlsvaret) og `erMidlertidig()`.

Den faste kode er fx `ugyldig_noegle`, `ingen_api_adgang`, `kan_ikke_levere`, `dublet` eller `ikke_fundet`. Det er den, jeres program skal reagere på; beskeden er en forklaring til et menneske. Ved en dublet står den første fakturas `id` i fejlsvaret. `pause`, `intern_fejl`, `cvr_utilgaengelig` og `forbindelse` er midlertidige: prøv igen om lidt.

Klienten laver selv to koder: `forbindelse` (Rishah kunne ikke nås) og `ugyldigt_svar` (svaret kunne ikke læses). Forkerte felter afvises med `IllegalArgumentException`, før noget sendes.

Beder Rishah om at vente højst 5 sekunder, venter klienten og prøver én gang til. Sæt det fra med `new Rishah(noegle, Rishah.STANDARD_ADRESSE, Duration.ofSeconds(60), 0)`.

## Sikkerhed

- Nøglen sendes kun over https og står aldrig i fejltekster eller udskrifter af klienten.
- Klienten følger aldrig omdirigeringer.
- Nøglen hører hjemme på serveren – send den aldrig ud til en browser eller en app.

## Prøver

```bash
python3 proeve/server.py 8091 &
cd java && mvn -q package && javac -d /tmp/p -cp target/classes src/test/java/dk/rishah/Proever.java && java -cp target/classes:/tmp/p dk.rishah.Proever
```

Kommandoerne køres fra roden af arkivet. `proeve/server.py` er en falsk Rishah bygget efter API-vejledningen. Den samme fil bruges af alle Rishahs klientpakker.

## Licens

MIT. Koden er gratis; brugen af Rishah følger [betingelserne](https://rishah.dk/betingelser.php).
