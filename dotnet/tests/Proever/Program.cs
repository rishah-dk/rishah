// De 14 prøver mod den falske Rishah (proeve/server.py på port 8091). Kræver intet testbibliotek.
// dotnet run --project tests/Proever  — slutkode 0 betyder, at alle prøver bestod.
using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Threading.Tasks;
using Rishah;

const string Adr = "http://127.0.0.1:8091";
var http = new HttpClient();
var fejl = 0;
var i = 0;
using var r = new RishahClient("rsh_test_gyldig", Adr);

async Task Proev(string navn, Func<Task> p)
{
    i++;
    try { await p(); Console.WriteLine("OK   " + navn); }
    catch (Exception e) { fejl++; Console.WriteLine("FEJL " + navn + ": " + e.Message); }
}

void Sand(bool b, string hvad) { if (!b) throw new Exception(hvad); }
void Ens(object? a, object? b, string hvad) { if (!Equals(a, b)) throw new Exception($"{hvad}: ventede {b}, fik {a}"); }

async Task<JsonElement> Sidste() => JsonDocument.Parse(await http.GetStringAsync(Adr + "/_sidste")).RootElement;
async Task<JsonElement> Krop() => (await Sidste()).GetProperty("krop");
async Task<int> Antal() => JsonDocument.Parse(await http.GetStringAsync(Adr + "/_antal")).RootElement.GetProperty("antal").GetInt32();
async Task Nulstil() => await http.GetStringAsync(Adr + "/_nulstil");
string Str(JsonElement e, string navn) => e.GetProperty(navn).ToString();
string Json(JsonElement e) => JsonSerializer.Serialize(e);
string JsonAf(object o) => JsonSerializer.Serialize(o);

async Task<RishahException> Fanger(Func<Task> p)
{
    try { await p(); } catch (RishahException e) { return e; }
    throw new Exception("Der skulle være kastet RishahException.");
}

void Afvises(Action a)
{
    try { a(); } catch (ArgumentException) { return; }
    throw new Exception("Der skulle være kastet ArgumentException.");
}

await Proev("nøglen virker, og kaldet er POST med JSON", async () =>
{
    Ens(Str(await r.TestAsync(), "virksomhed"), "Rishah ApS", "virksomhed");
    var s = await Sidste();
    Ens(Str(s, "sti"), "/platform/api/v1.php", "sti");
    Ens(Json(s.GetProperty("krop")), JsonAf(new { handling = "test" }), "krop");
    Sand(Str(s, "agent").StartsWith("rishah-dotnet/"), "agent");
    Sand(Str(s, "type").StartsWith("application/json"), "type");
    Ens(Str(s, "accept"), "application/json", "accept");
});

await Proev("opslag: EAN-nummer og land sendes rigtigt", async () =>
{
    Ens((await r.OpslagAsync(" 5798009169556 ", "dk")).GetProperty("kan_modtage").GetBoolean(), true, "kan_modtage");
    Ens(Json(await Krop()), JsonAf(new { handling = "opslag", land = "DK", nummer = "5798009169556" }), "krop");
    Ens((await r.OpslagAsync("12345678")).GetProperty("kan_modtage").GetBoolean(), false, "ukendt");
});

await Proev("send: XML og bilag base64-kodet", async () =>
{
    var s = await r.SendAsync("<Invoice><cbc:ID>1001</cbc:ID></Invoice>", new[] { new Bilag("faktura.pdf", Encoding.ASCII.GetBytes("%PDF-1.7 x")) });
    Ens(Str(s, "id"), "s_1001", "id");
    Ens(Json((await Krop()).GetProperty("bilag")), JsonAf(new[] { new { filnavn = "faktura.pdf", fil_base64 = Convert.ToBase64String(Encoding.ASCII.GetBytes("%PDF-1.7 x")) } }), "bilag");
});

await Proev("ulovligt input sendes aldrig", async () =>
{
    var foer = await Antal();
    var x = new byte[] { 1 };
    Afvises(() => r.SendAsync("ikke xml"));
    Afvises(() => r.SendAsync("<Invoice/>", Enumerable.Repeat(new Bilag("a.pdf", x), 21)));
    Afvises(() => r.SendAsync("<Invoice/>", new[] { new Bilag("", x) }));
    Afvises(() => r.SvarAsync("x1", "NEJ"));
    Afvises(() => r.SvarAsync("x1", "RE", "XYZ"));
    Afvises(() => r.SendteAsync(0));
    Afvises(() => r.SendteAsync(10, "1. december"));
    Afvises(() => r.OpslagAsync(""));
    Afvises(() => r.OpslagAsync("123", "Danmark"));
    Afvises(() => r.VirksomhedOpretAsync(new Dictionary<string, object?> { ["land"] = "DK", ["nummer"] = "1", ["farve"] = "blå" }));
    Afvises(() => r.VirksomhedOpretAsync(new Dictionary<string, object?> { ["land"] = "FR", ["nummer"] = "1" }));
    Afvises(() => r.WebhookAsync("http://eksempel.dk/hook"));
    Afvises(() => r.StatusAsync("a b"));
    Afvises(() => r.KaldAsync("Send!", new()));
    Ens(await Antal(), foer, "antal kald");
});

await Proev("forkert nøgle giver ugyldig_noegle, og nøglen står ikke i fejlen", async () =>
{
    using var k = new RishahClient("rsh_forkert_hemmelig", Adr);
    var e = await Fanger(() => k.TestAsync());
    Ens(e.Fejlkode, "ugyldig_noegle", "fejlkode");
    Ens(e.HttpStatus, 401, "status");
    Ens(e.ErMidlertidig, false, "midlertidig");
    Sand(!e.ToString().Contains("rsh_forkert_hemmelig"), "nøgle i fejlen");
});

await Proev("pakke uden API giver ingen_api_adgang", async () =>
{
    using var k = new RishahClient("rsh_test_ingenapi", Adr);
    var e = await Fanger(() => k.TestAsync());
    Ens(e.Fejlkode, "ingen_api_adgang", "fejlkode");
    Ens(e.HttpStatus, 403, "status");
});

await Proev("429: klienten venter og prøver igen", async () =>
{
    await Nulstil();
    var foer = await Antal();
    using var k = new RishahClient("rsh_test_travl", Adr);
    Ens((await k.TestAsync()).GetProperty("ok").GetBoolean(), true, "ok");
    Ens(await Antal(), foer + 2, "to kald");
});

await Proev("429 uden genforsøg giver pause med ventetid", async () =>
{
    await Nulstil();
    using var k = new RishahClient("rsh_test_travl", Adr, forsoegVed429: 0);
    var e = await Fanger(() => k.TestAsync());
    Ens(e.Fejlkode, "pause", "fejlkode");
    Ens(e.RetryAfter, 1, "ventetid");
    Ens(e.ErMidlertidig, true, "midlertidig");
});

await Proev("dublet giver 409 med den førstes id", async () =>
{
    var e = await Fanger(() => r.SendAsync("<Invoice><cbc:ID>DUBLET</cbc:ID></Invoice>"));
    Ens(e.Fejlkode, "dublet", "fejlkode");
    Ens(e.HttpStatus, 409, "status");
    Ens(e.Svar?.GetProperty("id").GetString(), "x1", "id");
});

await Proev("status, hent, modtagne og svar; ikke_fundet og intern_fejl", async () =>
{
    Ens(Str(await r.StatusAsync("x1"), "status"), "leveret", "status");
    Ens(Str(await r.HentAsync("x1", "oioubl"), "xml"), "<Invoice/>", "hent");
    Ens(Json(await Krop()), JsonAf(new { handling = "hent", id = "x1", format = "oioubl" }), "hent-krop");
    Ens((await r.ModtagneAsync(10, "2026-12-01T00:00:00+01:00")).GetProperty("modtagne").GetArrayLength(), 1, "modtagne");
    Ens(Json(await Krop()), JsonAf(new { handling = "modtagne", max = 10, siden = "2026-12-01T00:00:00+01:00" }), "modtagne-krop");
    Ens(Str(await r.SvarAsync("x1", "ap"), "status"), "AP", "svar");
    Ens(Str(await r.ModtagetAsync("x1"), "afsender"), "Leverandør ApS", "modtaget");
    Ens((await r.SendteAsync()).GetProperty("sendte").GetArrayLength(), 1, "sendte");
    var e = await Fanger(() => r.StatusAsync("findes-ikke"));
    Ens((e.Fejlkode, e.HttpStatus), ("ikke_fundet", 404), "ikke_fundet");
    e = await Fanger(() => r.TestAsync("boom"));
    Ens((e.Fejlkode, e.HttpStatus, e.ErMidlertidig), ("intern_fejl", 500, true), "intern_fejl");
});

await Proev("virksomheder: opret, list og send for en virksomhed", async () =>
{
    var v = await r.VirksomhedOpretAsync(new Dictionary<string, object?> { ["land"] = "dk", ["nummer"] = "12345678", ["ekstern_id"] = "kunde-17" });
    Ens(Json(await Krop()), JsonAf(new { handling = "virksomhed_opret", land = "DK", nummer = "12345678", ekstern_id = "kunde-17" }), "opret-krop");
    var id = v.GetProperty("virksomhed").GetProperty("id").GetString()!;
    Ens((await r.VirksomhederAsync(10, 0)).GetProperty("i_alt").GetInt32(), 1, "virksomheder");
    Ens((await r.VirksomhedAsync(id)).GetProperty("virksomhed").GetProperty("status").GetString(), "aktiv", "virksomhed");
    await r.SendAsync("<Invoice><cbc:ID>2002</cbc:ID></Invoice>", null, id);
    Ens(Str(await Krop(), "virksomhed"), id, "virksomhed i send");
    Ens((await r.VirksomhedLukAsync(id, true)).GetProperty("virksomhed").GetProperty("status").GetString(), "lukket", "luk");
    Ens(Json(await Krop()), JsonAf(new { handling = "virksomhed_luk", id, tilladelse_ophoert = true }), "luk-krop");
});

await Proev("adresse uden https og tom nøgle afvises; nøglen vises ikke", () =>
{
    Afvises(() => new RishahClient("rsh_x", "http://rishah.dk"));
    Afvises(() => new RishahClient(" "));
    Afvises(() => new RishahClient("rsh x"));
    using var k = new RishahClient("rsh_hemmelig_noegle", Adr);
    Sand(!k.ToString().Contains("rsh_hemmelig_noegle"), "ToString");
    return Task.CompletedTask;
});

await Proev("ingen server giver forbindelse, og omdirigeringer følges ikke", async () =>
{
    using var k = new RishahClient("rsh_x", "http://127.0.0.1:1", TimeSpan.FromSeconds(3));
    var e = await Fanger(() => k.TestAsync());
    Ens((e.Fejlkode, e.ErMidlertidig), ("forbindelse", true), "forbindelse");
    var foer = await Antal();
    using var o = new RishahClient("rsh_test_omdiriger", Adr);
    e = await Fanger(() => o.TestAsync());
    Ens((e.Fejlkode, e.HttpStatus), ("ugyldigt_svar", 308), "omdirigering");
    Ens(await Antal(), foer + 1, "kun ét kald");
});

await Proev("webhook: sæt adressen og tjek signaturen", async () =>
{
    var hem = Str(await r.WebhookAsync("https://eksempel.dk/rishah"), "hemmelighed");
    var indhold = "{\"haendelse\":\"modtaget\",\"data\":{\"id\":\"x1\"},\"tid\":\"2026-12-26T10:00:00+01:00\"}";
    var sig = "sha256=" + Convert.ToHexString(HMACSHA256.HashData(Encoding.UTF8.GetBytes(hem), Encoding.UTF8.GetBytes(indhold))).ToLowerInvariant();
    Ens(Webhook.TjekSignatur(indhold, sig, hem), true, "rigtig");
    Ens(Webhook.TjekSignatur(Encoding.UTF8.GetBytes(indhold), sig, hem), true, "bytes");
    Ens(Webhook.TjekSignatur(indhold + " ", sig, hem), false, "ændret");
    Ens(Webhook.TjekSignatur(indhold, sig.ToUpperInvariant(), hem), false, "form");
    Ens(Webhook.TjekSignatur(indhold, sig, "forkert"), false, "hemmelighed");
    Ens(Webhook.TjekSignatur(indhold, "", hem), false, "tom");
    Ens((await r.WebhookAsync("")).GetProperty("webhook").ValueKind, JsonValueKind.Null, "slået fra");
});

Console.WriteLine($"\n{i - fejl} af {i} prøver bestået");
return fejl == 0 ? 0 : 1;
