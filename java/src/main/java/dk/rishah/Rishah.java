package dk.rishah;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Klient til Rishah: send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget regnskabs- eller
 * fakturasystem.
 *
 * <pre>{@code
 * Rishah r = new Rishah(System.getenv("RISHAH_NOEGLE"));
 * if (Boolean.TRUE.equals(r.opslag("5798009169556", "DK").get("kan_modtage"))) {
 *     Map<String, Object> s = r.send(xml);      // Peppol BIS 3 eller OIOUBL
 *     System.out.println(s.get("id") + " " + s.get("status"));
 * }
 * }</pre>
 *
 * <p>Systemer, der sender for mange virksomheder, bruger {@link #forVirksomhed(String)}.
 * Nøglen hører hjemme på serveren. Send den aldrig ud til en browser eller en app.
 * Klienten må deles mellem tråde.
 */
public final class Rishah {
    /** Pakkens version. */
    public static final String VERSION = "1.0.0";
    /** Adressen på Rishah. */
    public static final String STANDARD_ADRESSE = "https://rishah.dk";
    /** API'ets sti på adressen. */
    public static final String STI = "/platform/api/v1.php";

    /** Koderne til svar på en modtaget faktura. */
    public static final List<String> SVARKODER = Arrays.asList("AB", "IP", "UQ", "CA", "RE", "AP", "PD");
    /** Grundene, der kan gives med et svar. */
    public static final List<String> SVARGRUNDE =
            Arrays.asList("REF", "LEG", "REC", "QUA", "DEL", "PRI", "QTY", "ITM", "PAY", "UNR", "FIN", "OTH");
    /** Felterne, en virksomhed kan oprettes med. */
    public static final List<String> OPRET_FELTER = Arrays.asList("land", "nummer", "navn", "adresse", "postnr",
            "by", "email", "telefon", "ean", "ekstern_id", "fuldmagt_givet_af");

    private static final int MAKS_BILAG = 20;
    private static final int MAKS_BILAG_BYTES = 5 * 1024 * 1024;
    private static final int MAKS_BILAG_I_ALT = 10 * 1024 * 1024;
    private static final String TID = "\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?(Z|[+-]\\d\\d:\\d\\d)";

    private final String noegle;
    private final String adresse;
    private final Duration timeout;
    private final int forsoegVed429;
    private final String virksomhed;
    private final HttpClient http;

    /** Klient med API-nøglen (rsh_…) fra Indstillinger → API på rishah.dk. */
    public Rishah(String noegle) {
        this(noegle, STANDARD_ADRESSE, Duration.ofSeconds(60), 1);
    }

    /**
     * Fuld udgave. adresse bruges kun til prøver; timeout er hvor længe der højst ventes på et svar;
     * forsoegVed429 er hvor mange gange et kald prøves igen, når Rishah beder om at vente højst 5 sekunder.
     */
    public Rishah(String noegle, String adresse, Duration timeout, int forsoegVed429) {
        this(noegle, adresse, timeout, forsoegVed429, null, null);
    }

    private Rishah(String noegle, String adresse, Duration timeout, int forsoegVed429, String virksomhed,
            HttpClient http) {
        if (noegle == null || noegle.trim().isEmpty() || noegle.matches(".*\\s.*")) {
            throw new IllegalArgumentException("API-nøglen er tom eller indeholder mellemrum.");
        }
        URI u;
        try {
            u = URI.create(adresse == null ? "" : adresse);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Adressen skal begynde med https://.");
        }
        String h = u.getHost() == null ? "" : u.getHost();
        boolean lokal = h.equals("127.0.0.1") || h.equals("localhost") || h.equals("[::1]");
        // Nøglen sendes aldrig ukrypteret.
        if (!"https".equals(u.getScheme()) && !("http".equals(u.getScheme()) && lokal)) {
            throw new IllegalArgumentException("Adressen skal begynde med https://.");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout skal være over 0.");
        }
        this.noegle = noegle;
        this.adresse = adresse.replaceAll("/+$", "");
        this.timeout = timeout;
        this.forsoegVed429 = Math.max(0, forsoegVed429);
        this.virksomhed = virksomhed;
        // Følger aldrig en omdirigering: nøglen må ikke sendes videre til en anden adresse.
        this.http = http != null ? http : HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10)).build();
    }

    /**
     * En klient, der handler for en af jeres virksomheder (Enterprise). Alle kald sendes med virksomhedens id.
     */
    public Rishah forVirksomhed(String virksomhedId) {
        return new Rishah(noegle, adresse, timeout, forsoegVed429, id(virksomhedId, "Virksomhedens id"), http);
    }

    @Override
    public String toString() {
        return "Rishah[" + adresse + (virksomhed == null ? "" : ", " + virksomhed) + "]"; // aldrig nøglen
    }

    /** Prøv nøglen. Svarer med kontoens navn, nummer og pakke. */
    public Map<String, Object> test() {
        return kald("test", null);
    }

    /** Kan modtageren tage imod e-fakturaer? Nummeret er CVR-, EAN-, moms- eller organisationsnummer. */
    public Map<String, Object> opslag(String nummer, String land) {
        String n = nummer == null ? "" : nummer.trim();
        if (n.isEmpty() || n.codePointCount(0, n.length()) > 50) {
            throw new IllegalArgumentException("Modtagerens nummer skal være 1–50 tegn.");
        }
        return kald("opslag", felter("land", land(land), "nummer", n));
    }

    /** Som {@link #opslag(String, String)} i Danmark. */
    public Map<String, Object> opslag(String nummer) {
        return opslag(nummer, "DK");
    }

    /** Send en faktura eller kreditnota (Peppol BIS 3 eller OIOUBL). */
    public Map<String, Object> send(String xml) {
        return send(xml, null);
    }

    /** Send med bilag: højst 20 filer, 5 MB pr. fil og 10 MB i alt. */
    public Map<String, Object> send(String xml, List<Bilag> bilag) {
        String x = xml == null ? "" : xml.replaceFirst("^[\\uFEFF\\s]+", "");
        if (!x.startsWith("<")) {
            throw new IllegalArgumentException("E-fakturaen skal være XML (Peppol BIS 3 eller OIOUBL).");
        }
        Map<String, Object> f = felter("xml", xml);
        if (bilag != null && !bilag.isEmpty()) {
            f.put("bilag", bilag(bilag));
        }
        return kald("send", f);
    }

    /** Status for en sendt faktura. */
    public Map<String, Object> status(String id) {
        return kald("status", felter("id", id(id, "Id")));
    }

    /** En sendt faktura med filen og en PDF, i jeres standardformat. */
    public Map<String, Object> hent(String id) {
        return hent(id, null);
    }

    /** En sendt faktura med filen og en PDF. Format: «original», «peppol» eller «oioubl». */
    public Map<String, Object> hent(String id, String format) {
        return kald("hent", medFormat(id, format));
    }

    /** Én modtaget faktura med filen og en PDF. */
    public Map<String, Object> modtaget(String id) {
        return modtaget(id, null);
    }

    /** Én modtaget faktura i et bestemt format. */
    public Map<String, Object> modtaget(String id, String format) {
        return kald("modtaget", medFormat(id, format));
    }

    /** De 50 nyeste sendte fakturaer. */
    public Map<String, Object> sendte() {
        return sendte(50, null);
    }

    /** Sendte fakturaer, nyeste først. siden (fx «2026-12-01T00:00:00+01:00») giver kun de nye. */
    public Map<String, Object> sendte(int max, String siden) {
        return kald("sendte", liste(max, siden));
    }

    /** De 50 nyeste modtagne fakturaer. */
    public Map<String, Object> modtagne() {
        return modtagne(50, null);
    }

    /** Modtagne fakturaer, nyeste først. */
    public Map<String, Object> modtagne(int max, String siden) {
        return kald("modtagne", liste(max, siden));
    }

    /** Svar på en modtaget faktura: AB, IP, UQ, CA, RE, AP eller PD. */
    public Map<String, Object> svar(String id, String kode) {
        return svar(id, kode, null, null);
    }

    /** Svar med en grund (REF, LEG, …) og en tekst til leverandøren. Begge må være null. */
    public Map<String, Object> svar(String id, String kode, String grund, String tekst) {
        String k = kode == null ? "" : kode.trim().toUpperCase(Locale.ROOT);
        if (!SVARKODER.contains(k)) {
            throw new IllegalArgumentException("Koden skal være en af " + String.join(", ", SVARKODER) + ".");
        }
        Map<String, Object> f = felter("id", id(id, "Id"), "kode", k);
        if (grund != null && !grund.isEmpty()) {
            String g = grund.trim().toUpperCase(Locale.ROOT);
            if (!SVARGRUNDE.contains(g)) {
                throw new IllegalArgumentException("Grunden skal være en af " + String.join(", ", SVARGRUNDE) + ".");
            }
            f.put("grund", g);
        }
        if (tekst != null && !tekst.isEmpty()) {
            if (tekst.codePointCount(0, tekst.length()) > 1000) {
                throw new IllegalArgumentException("Teksten må højst være 1000 tegn.");
            }
            f.put("tekst", tekst);
        }
        return kald("svar", f);
    }

    /**
     * Opret en virksomhed, I sender og modtager for (Enterprise med partneraftalen godkendt), fx
     * {@code Map.of("land", "DK", "nummer", "12345678", "ekstern_id", "kunde-17")}.
     */
    public Map<String, Object> virksomhedOpret(Map<String, ?> felter) {
        Map<String, Object> f = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : (felter == null ? Map.<String, Object>of() : felter).entrySet()) {
            if (!OPRET_FELTER.contains(e.getKey())) {
                throw new IllegalArgumentException("Ukendt felt: " + e.getKey());
            }
            f.put(e.getKey(), e.getValue());
        }
        Object nr = f.get("nummer");
        if (!(nr instanceof String) || ((String) nr).trim().isEmpty()) {
            throw new IllegalArgumentException("Virksomhedens nummer mangler.");
        }
        String l = land(f.get("land") instanceof String ? (String) f.get("land") : "");
        if (!Arrays.asList("DK", "SE", "NO", "DE", "BE", "CH").contains(l)) {
            throw new IllegalArgumentException("Landet skal være DK, SE, NO, DE, BE eller CH.");
        }
        f.put("land", l);
        return utenVirksomhed().kald("virksomhed_opret", f);
    }

    /** De 100 nyeste af jeres virksomheder. */
    public Map<String, Object> virksomheder() {
        return virksomheder(100, 0);
    }

    /** Jeres virksomheder, nyeste først. max 1–500. */
    public Map<String, Object> virksomheder(int max, int fra) {
        if (max < 1 || max > 500) {
            throw new IllegalArgumentException("max skal være mellem 1 og 500.");
        }
        if (fra < 0) {
            throw new IllegalArgumentException("fra må ikke være negativ.");
        }
        return utenVirksomhed().kald("virksomheder", felter("max", max, "fra", fra));
    }

    /** Én af jeres virksomheder. */
    public Map<String, Object> virksomhed(String id) {
        return utenVirksomhed().kald("virksomhed", felter("id", id(id, "Id")));
    }

    /**
     * Luk en virksomhed 30 dage efter udgangen af måneden – eller straks, når tilladelsen til jer er ophørt.
     */
    public Map<String, Object> virksomhedLuk(String id, boolean tilladelseOphoert) {
        Map<String, Object> f = felter("id", id(id, "Id"));
        if (tilladelseOphoert) {
            f.put("tilladelse_ophoert", true);
        }
        return utenVirksomhed().kald("virksomhed_luk", f);
    }

    /** Sæt adressen, Rishah giver besked til. Svaret har «hemmelighed». Tom tekst eller null slår det fra. */
    public Map<String, Object> webhook(String adresse) {
        String u = adresse == null ? "" : adresse.trim();
        if (!u.isEmpty() && !u.toLowerCase(Locale.ROOT).startsWith("https://")) {
            throw new IllegalArgumentException("Webhook-adressen skal begynde med https://.");
        }
        return utenVirksomhed().kald("webhook", felter("url", u));
    }

    /** Ethvert andet kald i API-vejledningen, fx {@code kald("send_dokument", Map.of("xml", xml))}. */
    public Map<String, Object> kald(String handling, Map<String, ?> felter) {
        if (handling == null || !handling.matches("[a-z_]{2,40}")) {
            throw new IllegalArgumentException("Ukendt handling: " + handling);
        }
        Map<String, Object> krop = new LinkedHashMap<>();
        krop.put("handling", handling);
        if (virksomhed != null) {
            krop.put("virksomhed", virksomhed);
        }
        if (felter != null) {
            if (felter.containsKey("handling") || felter.containsKey("virksomhed")) {
                throw new IllegalArgumentException("«handling» og «virksomhed» gives ikke som felter.");
            }
            krop.putAll(felter);
        }
        String json;
        try {
            json = Json.skriv(krop);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Felterne kunne ikke laves om til JSON.", e);
        }
        return post(json);
    }

    private Rishah utenVirksomhed() {
        return virksomhed == null ? this : new Rishah(noegle, adresse, timeout, forsoegVed429, null, http);
    }

    private Map<String, Object> post(String json) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(adresse + STI))
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .timeout(timeout)
                .header("Authorization", "Bearer " + noegle)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .header("User-Agent", "rishah-java/" + VERSION)
                .build();

        HttpResponse<String> svar;
        Object data;
        Integer vent;
        for (int forsoeg = 0; ; forsoeg++) {
            try {
                svar = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new RishahException("forbindelse", "Rishah kunne ikke nås: " + e.getClass().getSimpleName(),
                        0, null, null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RishahException("forbindelse", "Kaldet blev afbrudt.", 0, null, null);
            }
            try {
                data = Json.parse(svar.body());
            } catch (RuntimeException e) {
                data = null;
            }
            vent = svar.headers().firstValue("Retry-After").filter(s -> s.matches("\\d+"))
                    .map(Integer::valueOf).orElse(null);
            if (vent == null && data instanceof Map && ((Map<?, ?>) data).get("sekunder") instanceof Number) {
                vent = ((Number) ((Map<?, ?>) data).get("sekunder")).intValue();
            }
            if (svar.statusCode() == 429 && forsoeg < forsoegVed429 && vent != null && vent <= 5) {
                try {
                    Thread.sleep(Math.max(1, vent) * 1000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RishahException("forbindelse", "Kaldet blev afbrudt.", 0, null, null);
                }
                continue;
            }
            break;
        }

        int status = svar.statusCode();
        @SuppressWarnings("unchecked")
        Map<String, Object> d = data instanceof Map ? (Map<String, Object>) data : null;
        if (status >= 200 && status < 300) {
            if (d == null || !Boolean.TRUE.equals(d.get("ok"))) {
                throw new RishahException("ugyldigt_svar", "Svaret fra Rishah kunne ikke læses.", status, null, null);
            }
            return d;
        }
        Object fejl = d == null ? null : d.get("fejl");
        Object besked = d == null ? null : d.get("besked");
        throw new RishahException(
                fejl instanceof String ? (String) fejl : "ugyldigt_svar",
                besked instanceof String ? (String) besked : "Rishah svarede " + status + ".",
                status,
                status == 429 ? (vent == null ? 1 : vent) : null,
                d);
    }

    private static Map<String, Object> felter(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k < kv.length; k += 2) {
            m.put((String) kv[k], kv[k + 1]);
        }
        return m;
    }

    private static Map<String, Object> medFormat(String id, String format) {
        Map<String, Object> f = felter("id", id(id, "Id"));
        if (format != null && !format.isEmpty()) {
            if (!Arrays.asList("original", "peppol", "oioubl").contains(format)) {
                throw new IllegalArgumentException("Formatet skal være «original», «peppol» eller «oioubl».");
            }
            f.put("format", format);
        }
        return f;
    }

    private static Map<String, Object> liste(int max, String siden) {
        if (max < 1 || max > 200) {
            throw new IllegalArgumentException("max skal være mellem 1 og 200.");
        }
        Map<String, Object> f = felter("max", max);
        if (siden != null && !siden.isEmpty()) {
            if (!siden.matches(TID)) {
                throw new IllegalArgumentException("siden skal være et tidspunkt som 2026-12-01T00:00:00+01:00.");
            }
            f.put("siden", siden);
        }
        return f;
    }

    private static String id(String id, String navn) {
        String v = id == null ? "" : id.trim();
        if (v.isEmpty() || v.length() > 200 || v.matches(".*\\s.*")) {
            throw new IllegalArgumentException(navn + " skal være 1–200 tegn uden mellemrum.");
        }
        return v;
    }

    private static String land(String land) {
        String l = land == null ? "" : land.trim().toUpperCase(Locale.ROOT);
        if (!l.matches("[A-Z]{2}")) {
            throw new IllegalArgumentException("Landet skal være to bogstaver, fx «DK».");
        }
        return l;
    }

    private static List<Map<String, Object>> bilag(List<Bilag> bilag) {
        if (bilag.size() > MAKS_BILAG) {
            throw new IllegalArgumentException("Højst " + MAKS_BILAG + " bilag.");
        }
        List<Map<String, Object>> ud = new ArrayList<>();
        long iAlt = 0;
        for (Bilag b : bilag) {
            if (b == null || b.filnavn.isEmpty() || b.indhold.length == 0) {
                throw new IllegalArgumentException("Hvert bilag skal have filnavn og indhold.");
            }
            if (b.indhold.length > MAKS_BILAG_BYTES) {
                throw new IllegalArgumentException("Bilaget «" + b.filnavn + "» er større end 5 MB.");
            }
            iAlt += b.indhold.length;
            ud.add(felter("filnavn", b.filnavn, "fil_base64", Base64.getEncoder().encodeToString(b.indhold)));
        }
        if (iAlt > MAKS_BILAG_I_ALT) {
            throw new IllegalArgumentException("Bilagene fylder mere end 10 MB i alt.");
        }
        return ud;
    }
}
