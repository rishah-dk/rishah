using System;
using System.Collections.Generic;
using System.Linq;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Rishah;

/// <summary>Et bilag til en e-faktura, fx fakturaen som PDF.</summary>
public sealed record Bilag(string Filnavn, byte[] Indhold);

/// <summary>
/// Klient til Rishah — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget system.
/// <code>
/// using var rishah = new RishahClient(Environment.GetEnvironmentVariable("RISHAH_NOEGLE")!);
/// var o = await rishah.OpslagAsync("5798009169556");
/// if (o.GetProperty("kan_modtage").ValueKind == JsonValueKind.True)
/// {
///     var s = await rishah.SendAsync(xml);   // Peppol BIS 3 eller OIOUBL
///     Console.WriteLine(s.GetProperty("id").GetString());
/// }
/// </code>
/// Alle kald er POST med JSON til samme adresse og nøglen i «Authorization: Bearer». Systemer, der sender
/// for mange virksomheder, giver virksomhedens id med i <c>virksomhed</c>. Nøglen hører hjemme på serveren.
/// </summary>
public sealed class RishahClient : IDisposable
{
    public const string Version = "1.0.0";
    public const string StandardAdresse = "https://rishah.dk";
    public const string Sti = "/platform/api/v1.php";

    /// <summary>Koderne til svar på en modtaget faktura (Peppol Invoice Response).</summary>
    public static readonly IReadOnlyList<string> Svarkoder = new[] { "AB", "IP", "UQ", "CA", "RE", "AP", "PD" };
    /// <summary>Grundene, der kan gives med et svar.</summary>
    public static readonly IReadOnlyList<string> Svargrunde = new[] { "REF", "LEG", "REC", "QUA", "DEL", "PRI", "QTY", "ITM", "PAY", "UNR", "FIN", "OTH" };
    /// <summary>Felterne, en virksomhed kan oprettes med.</summary>
    public static readonly IReadOnlyList<string> OpretFelter = new[] { "land", "nummer", "navn", "adresse", "postnr", "by", "email", "telefon", "ean", "ekstern_id", "fuldmagt_givet_af" };

    private const int MaksBilag = 20;
    private const int MaksBilagBytes = 5 * 1024 * 1024;
    private const int MaksBilagIAlt = 10 * 1024 * 1024;
    private static readonly Regex Tid = new(@"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?(Z|[+-]\d\d:\d\d)$", RegexOptions.Compiled);
    private static readonly Regex HandlingForm = new("^[a-z_]{2,40}$", RegexOptions.Compiled);

    private readonly string _noegle;
    private readonly string _adresse;
    private readonly int _forsoegVed429;
    private readonly HttpClient _http;

    /// <param name="noegle">API-nøglen (rsh_…) fra Indstillinger → API på rishah.dk.</param>
    /// <param name="adresse">Kun til prøver: en anden adresse end https://rishah.dk.</param>
    /// <param name="timeout">Hvor længe der højst ventes på et svar. Standard 60 sekunder.</param>
    /// <param name="forsoegVed429">Så mange gange prøves et kald igen, når Rishah beder om at vente højst 5 sekunder (429). 0 slår det fra.</param>
    public RishahClient(string noegle, string adresse = StandardAdresse, TimeSpan? timeout = null, int forsoegVed429 = 1)
    {
        if (string.IsNullOrWhiteSpace(noegle) || noegle.Any(char.IsWhiteSpace))
            throw new ArgumentException("API-nøglen er tom eller indeholder mellemrum.", nameof(noegle));
        if (!Uri.TryCreate(adresse, UriKind.Absolute, out var u))
            throw new ArgumentException("Adressen skal begynde med https://.", nameof(adresse));
        var lokal = u.Host is "127.0.0.1" or "localhost" or "[::1]" or "::1";
        if (u.Scheme != "https" && !(u.Scheme == "http" && lokal))
            throw new ArgumentException("Adressen skal begynde med https://.", nameof(adresse)); // nøglen sendes aldrig ukrypteret

        _noegle = noegle;
        _adresse = adresse.TrimEnd('/');
        _forsoegVed429 = forsoegVed429;
        // Følger aldrig en omdirigering: nøglen må ikke sendes videre til en anden adresse.
        _http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false })
        {
            Timeout = timeout ?? TimeSpan.FromSeconds(60),
        };
    }

    public void Dispose() => _http.Dispose();

    /// <summary>Nøglen står aldrig i en log.</summary>
    public override string ToString() => $"RishahClient[{_adresse}]";

    /// <summary>Prøv nøglen. Svarer med kontoens navn, nummer og pakke.</summary>
    public Task<JsonElement> TestAsync(string? virksomhed = null, CancellationToken ct = default) =>
        KaldAsync("test", new Dictionary<string, object?>(), virksomhed, ct);

    /// <summary>Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? Nummeret er CVR-, EAN-, moms- eller organisationsnummer.</summary>
    public Task<JsonElement> OpslagAsync(string nummer, string land = "DK", string? virksomhed = null, CancellationToken ct = default)
    {
        var n = (nummer ?? "").Trim();
        if (n.Length == 0 || n.Length > 50) throw new ArgumentException("Modtagerens nummer skal være 1–50 tegn.", nameof(nummer));
        return KaldAsync("opslag", new() { ["land"] = Land(land), ["nummer"] = n }, virksomhed, ct);
    }

    /// <summary>Send en faktura eller kreditnota (Peppol BIS 3 eller OIOUBL). Bilag lægges ind i e-fakturaen: højst 20 filer, 5 MB pr. fil, 10 MB i alt.</summary>
    public Task<JsonElement> SendAsync(string xml, IEnumerable<Bilag>? bilag = null, string? virksomhed = null, CancellationToken ct = default)
    {
        if (xml is null || !xml.TrimStart('\uFEFF', ' ', '\t', '\r', '\n').StartsWith('<'))
            throw new ArgumentException("E-fakturaen skal være XML (Peppol BIS 3 eller OIOUBL).", nameof(xml));
        var felter = new Dictionary<string, object?> { ["xml"] = xml };
        var liste = (bilag ?? Array.Empty<Bilag>()).ToList();
        if (liste.Count > 0) felter["bilag"] = TjekBilag(liste);
        return KaldAsync("send", felter, virksomhed, ct);
    }

    /// <summary>Status for en sendt faktura.</summary>
    public Task<JsonElement> StatusAsync(string id, string? virksomhed = null, CancellationToken ct = default) =>
        KaldAsync("status", new() { ["id"] = Id(id) }, virksomhed, ct);

    /// <summary>En sendt faktura med filen og en PDF. Format: «original», «peppol» eller «oioubl».</summary>
    public Task<JsonElement> HentAsync(string id, string? format = null, string? virksomhed = null, CancellationToken ct = default) =>
        KaldAsync("hent", MedFormat(new() { ["id"] = Id(id) }, format), virksomhed, ct);

    /// <summary>Sendte fakturaer, nyeste først. «siden» (fx 2026-12-01T00:00:00+01:00) giver kun de nye.</summary>
    public Task<JsonElement> SendteAsync(int max = 50, string? siden = null, string? virksomhed = null, CancellationToken ct = default) =>
        KaldAsync("sendte", MedSiden(new() { ["max"] = Max(max, 200) }, siden), virksomhed, ct);

    /// <summary>Modtagne fakturaer, nyeste først.</summary>
    public Task<JsonElement> ModtagneAsync(int max = 50, string? siden = null, string? virksomhed = null, CancellationToken ct = default) =>
        KaldAsync("modtagne", MedSiden(new() { ["max"] = Max(max, 200) }, siden), virksomhed, ct);

    /// <summary>Én modtaget faktura med filen og en PDF.</summary>
    public Task<JsonElement> ModtagetAsync(string id, string? format = null, string? virksomhed = null, CancellationToken ct = default) =>
        KaldAsync("modtaget", MedFormat(new() { ["id"] = Id(id) }, format), virksomhed, ct);

    /// <summary>
    /// Svar leverandøren på en modtaget faktura. Kode: AB modtaget, IP under behandling, UQ spørgsmål,
    /// CA godkendt med forbehold, RE afvist, AP godkendt, PD betalt.
    /// </summary>
    public Task<JsonElement> SvarAsync(string id, string kode, string? grund = null, string? tekst = null, string? virksomhed = null, CancellationToken ct = default)
    {
        var k = (kode ?? "").Trim().ToUpperInvariant();
        if (!Svarkoder.Contains(k)) throw new ArgumentException("Koden skal være en af " + string.Join(", ", Svarkoder) + ".", nameof(kode));
        var felter = new Dictionary<string, object?> { ["id"] = Id(id), ["kode"] = k };
        if (grund is not null)
        {
            var g = grund.Trim().ToUpperInvariant();
            if (!Svargrunde.Contains(g)) throw new ArgumentException("Grunden skal være en af " + string.Join(", ", Svargrunde) + ".", nameof(grund));
            felter["grund"] = g;
        }
        if (tekst is not null)
        {
            if (tekst.Length > 1000) throw new ArgumentException("Teksten må højst være 1000 tegn.", nameof(tekst));
            felter["tekst"] = tekst;
        }
        return KaldAsync("svar", felter, virksomhed, ct);
    }

    /// <summary>
    /// Opret en virksomhed, I sender og modtager for (Enterprise med partneraftalen godkendt). Fx
    /// <c>new() { ["land"] = "DK", ["nummer"] = "12345678", ["ekstern_id"] = "kunde-17" }</c>. Id'et står i virksomhed.id.
    /// </summary>
    public Task<JsonElement> VirksomhedOpretAsync(IDictionary<string, object?> felter, CancellationToken ct = default)
    {
        var f = new Dictionary<string, object?>(felter ?? throw new ArgumentNullException(nameof(felter)));
        foreach (var navn in f.Keys)
            if (!OpretFelter.Contains(navn)) throw new ArgumentException("Ukendt felt: " + navn, nameof(felter));
        if (string.IsNullOrWhiteSpace(f.TryGetValue("nummer", out var nr) ? nr?.ToString() : null))
            throw new ArgumentException("Virksomhedens nummer mangler.", nameof(felter));
        var land = Land(f.TryGetValue("land", out var l) ? l?.ToString() ?? "" : "");
        if (land is not ("DK" or "SE" or "NO" or "DE" or "BE" or "CH")) throw new ArgumentException("Landet skal være DK, SE, NO, DE, BE eller CH.", nameof(felter));
        f["land"] = land;
        return KaldAsync("virksomhed_opret", f, null, ct);
    }

    /// <summary>Jeres virksomheder, nyeste først.</summary>
    public Task<JsonElement> VirksomhederAsync(int max = 100, int fra = 0, CancellationToken ct = default)
    {
        if (fra < 0) throw new ArgumentException("«fra» må ikke være negativ.", nameof(fra));
        return KaldAsync("virksomheder", new() { ["max"] = Max(max, 500), ["fra"] = fra }, null, ct);
    }

    /// <summary>Én af jeres virksomheder.</summary>
    public Task<JsonElement> VirksomhedAsync(string id, CancellationToken ct = default) =>
        KaldAsync("virksomhed", new() { ["id"] = Id(id) }, null, ct);

    /// <summary>Luk en virksomhed 30 dage efter udgangen af måneden – eller straks, når tilladelsen til jer er ophørt.</summary>
    public Task<JsonElement> VirksomhedLukAsync(string id, bool tilladelseOphoert = false, CancellationToken ct = default)
    {
        var f = new Dictionary<string, object?> { ["id"] = Id(id) };
        if (tilladelseOphoert) f["tilladelse_ophoert"] = true;
        return KaldAsync("virksomhed_luk", f, null, ct);
    }

    /// <summary>Adressen, Rishah giver besked til. Svaret har «hemmelighed» til <see cref="Webhook.TjekSignatur(byte[], string, string)"/>. "" slår det fra.</summary>
    public Task<JsonElement> WebhookAsync(string url, CancellationToken ct = default)
    {
        var u = (url ?? "").Trim();
        if (u.Length > 0 && !u.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            throw new ArgumentException("Webhook-adressen skal begynde med https://.", nameof(url));
        return KaldAsync("webhook", new() { ["url"] = u }, null, ct);
    }

    /// <summary>Ethvert andet kald i API-vejledningen, fx KaldAsync("send_dokument", new() { ["xml"] = xml }).</summary>
    public Task<JsonElement> KaldAsync(string handling, Dictionary<string, object?> felter, string? virksomhed = null, CancellationToken ct = default)
    {
        if (handling is null || !HandlingForm.IsMatch(handling)) throw new ArgumentException("Ukendt handling: " + handling, nameof(handling));
        felter ??= new();
        if (felter.ContainsKey("handling") || felter.ContainsKey("virksomhed"))
            throw new ArgumentException("«handling» og «virksomhed» gives som egne argumenter.", nameof(felter));
        var krop = new Dictionary<string, object?> { ["handling"] = handling };
        if (virksomhed is not null) krop["virksomhed"] = Id(virksomhed, "Virksomhedens id");
        foreach (var kv in felter) krop[kv.Key] = kv.Value;
        return PostAsync(krop, ct);
    }

    private async Task<JsonElement> PostAsync(Dictionary<string, object?> krop, CancellationToken ct)
    {
        var json = JsonSerializer.Serialize(krop);
        int status;
        string tekst;
        int? vent;
        for (var forsoeg = 0; ; forsoeg++)
        {
            using var req = new HttpRequestMessage(HttpMethod.Post, _adresse + Sti)
            {
                Content = new StringContent(json, Encoding.UTF8, "application/json"),
            };
            req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", _noegle);
            req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));
            req.Headers.UserAgent.ParseAdd("rishah-dotnet/" + Version);
            HttpResponseMessage svar;
            try
            {
                svar = await _http.SendAsync(req, ct).ConfigureAwait(false);
                tekst = await svar.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            }
            catch (Exception e) when (e is HttpRequestException or TaskCanceledException && !ct.IsCancellationRequested)
            {
                throw new RishahException("forbindelse", "Rishah kunne ikke nås: " + e.Message, indre: e);
            }
            status = (int)svar.StatusCode;
            vent = svar.Headers.RetryAfter?.Delta is { } d ? (int)d.TotalSeconds : Sekunder(tekst);
            svar.Dispose();
            if (status == 429 && forsoeg < _forsoegVed429 && vent is { } v && v <= 5)
            {
                await Task.Delay(TimeSpan.FromSeconds(Math.Max(1, v)), ct).ConfigureAwait(false);
                continue;
            }
            break;
        }

        JsonElement? data = null;
        try
        {
            using var doc = JsonDocument.Parse(tekst);
            data = doc.RootElement.Clone();
        }
        catch (JsonException)
        {
        }

        if (status >= 200 && status < 300)
        {
            if (data is not { ValueKind: JsonValueKind.Object } ok || !ok.TryGetProperty("ok", out var o) || o.ValueKind != JsonValueKind.True)
                throw new RishahException("ugyldigt_svar", "Svaret fra Rishah kunne ikke læses.", status);
            return ok;
        }

        string? kode = null, besked = null;
        if (data is { ValueKind: JsonValueKind.Object } f)
        {
            if (f.TryGetProperty("fejl", out var k) && k.ValueKind == JsonValueKind.String) kode = k.GetString();
            if (f.TryGetProperty("besked", out var b) && b.ValueKind == JsonValueKind.String) besked = b.GetString();
        }
        throw new RishahException(kode ?? "ugyldigt_svar", besked ?? $"Rishah svarede {status}.", status,
            status == 429 ? vent ?? 1 : null, data is { ValueKind: JsonValueKind.Object } x ? x : null);
    }

    private static int? Sekunder(string tekst)
    {
        try
        {
            using var doc = JsonDocument.Parse(tekst);
            return doc.RootElement.ValueKind == JsonValueKind.Object && doc.RootElement.TryGetProperty("sekunder", out var s)
                && s.ValueKind == JsonValueKind.Number && s.TryGetInt32(out var n) ? n : null;
        }
        catch (JsonException)
        {
            return null;
        }
    }

    private static string Id(string id, string navn = "Id")
    {
        var v = (id ?? "").Trim();
        if (v.Length == 0 || v.Length > 200 || v.Any(char.IsWhiteSpace)) throw new ArgumentException(navn + " skal være 1–200 tegn uden mellemrum.");
        return v;
    }

    private static string Land(string land)
    {
        var l = (land ?? "").Trim().ToUpperInvariant();
        if (l.Length != 2 || !l.All(c => c >= 'A' && c <= 'Z')) throw new ArgumentException("Landet skal være to bogstaver, fx «DK».", nameof(land));
        return l;
    }

    private static Dictionary<string, object?> MedFormat(Dictionary<string, object?> f, string? format)
    {
        if (format is null) return f;
        if (format is not ("original" or "peppol" or "oioubl")) throw new ArgumentException("Formatet skal være «original», «peppol» eller «oioubl».", nameof(format));
        f["format"] = format;
        return f;
    }

    private static int Max(int max, int hoejst)
    {
        if (max < 1 || max > hoejst) throw new ArgumentException($"«max» skal være mellem 1 og {hoejst}.", nameof(max));
        return max;
    }

    private static Dictionary<string, object?> MedSiden(Dictionary<string, object?> f, string? siden)
    {
        if (siden is null) return f;
        if (!Tid.IsMatch(siden)) throw new ArgumentException("«siden» skal være et tidspunkt som 2026-12-01T00:00:00+01:00.", nameof(siden));
        f["siden"] = siden;
        return f;
    }

    private static List<Dictionary<string, string>> TjekBilag(List<Bilag> bilag)
    {
        if (bilag.Count > MaksBilag) throw new ArgumentException($"Højst {MaksBilag} bilag.", nameof(bilag));
        var ud = new List<Dictionary<string, string>>();
        long iAlt = 0;
        foreach (var b in bilag)
        {
            var navn = (b?.Filnavn ?? "").Trim();
            if (navn.Length == 0 || b?.Indhold is not { Length: > 0 } indhold) throw new ArgumentException("Hvert bilag skal have filnavn og indhold.", nameof(bilag));
            if (indhold.Length > MaksBilagBytes) throw new ArgumentException($"Bilaget «{navn}» er større end 5 MB.", nameof(bilag));
            iAlt += indhold.Length;
            ud.Add(new() { ["filnavn"] = navn, ["fil_base64"] = Convert.ToBase64String(indhold) });
        }
        if (iAlt > MaksBilagIAlt) throw new ArgumentException("Bilagene fylder mere end 10 MB i alt.", nameof(bilag));
        return ud;
    }
}
