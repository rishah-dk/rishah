# Rishah

Klienter til [Rishah](https://rishah.dk) – send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller fakturasystem.

Slå modtageren op, send fakturaen, følg leveringen, hent modtagne fakturaer, svar leverandøren og få besked med webhooks. Systemer, der sender for mange virksomheder, kan oprette dem gennem API'et.

| Sprog | Hent | Mappe |
|---|---|---|
| PHP | `composer require rishah/rishah` | [php](php) |
| JavaScript / TypeScript | `npm install rishah` | [js](js) |
| Python | `pip install rishah` | [python](python) |
| C# / .NET | `dotnet add package Rishah` | [dotnet](dotnet) |
| Go | `go get github.com/rishah-dk/rishah/go` | [go](go) |
| Java | `com.github.rishah-dk:rishah` (JitPack) | [java](java) |

Beskrivelsen af hele API'et i OpenAPI 3.1 ligger i [openapi](openapi). Vejledningen står på [rishah.dk/platform/api-vejledning.php](https://rishah.dk/platform/api-vejledning.php).

Alle pakker har ingen afhængigheder, sender kun nøglen over https, følger aldrig omdirigeringer og viser aldrig nøglen i fejltekster. De kører de samme 14 prøver mod den samme falske Rishah i [proeve/server.py](proeve/server.py).

## Licens

MIT. Koden er gratis; brugen af Rishah følger [betingelserne](https://rishah.dk/betingelser.php).
