package dk.rishah;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * De 14 prøver mod den falske Rishah (proeve/server.py på port 8091). Kræver intet testbibliotek:
 * {@code java -cp ... dk.rishah.Proever}. Slutkode 0 betyder, at alle prøver bestod.
 */
public final class Proever {
    private static final String ADR = "http://127.0.0.1:8091";
    private static final Duration T = Duration.ofSeconds(30);
    private static int fejl = 0;
    private static int i = 0;

    interface Proeve {
        void koer() throws Exception;
    }

    private static void proev(String navn, Proeve p) {
        i++;
        try {
            p.koer();
            System.out.println("OK   " + navn);
        } catch (Throwable t) {
            fejl++;
            System.out.println("FEJL " + navn + ": " + t);
        }
    }

    private static void sand(boolean b, String hvad) {
        if (!b) {
            throw new AssertionError(hvad);
        }
    }

    private static void lig(Object fik, Object ventet) {
        String a = Json.skriv(normal(fik));
        String b = Json.skriv(normal(ventet));
        if (!a.equals(b)) {
            throw new AssertionError("fik " + a + ", ventede " + b);
        }
    }

    /** Tal som Long og nøgler sorteret, så to ens JSON-værdier skrives ens. */
    private static Object normal(Object v) {
        if (v instanceof Map) {
            Map<String, Object> m = new java.util.TreeMap<>();
            ((Map<?, ?>) v).forEach((k, x) -> m.put(String.valueOf(k), normal(x)));
            return m;
        }
        if (v instanceof List) {
            List<Object> l = new ArrayList<>();
            ((List<?>) v).forEach(x -> l.add(normal(x)));
            return l;
        }
        if (v instanceof Integer) {
            return ((Integer) v).longValue();
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> hent(String sti) throws Exception {
        try (InputStream in = URI.create(ADR + sti).toURL().openStream()) {
            return (Map<String, Object>) Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> krop() throws Exception {
        return (Map<String, Object>) hent("/_sidste").get("krop");
    }

    private static long antal() throws Exception {
        return ((Number) hent("/_antal").get("antal")).longValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> m(Object o) {
        return (Map<String, Object>) o;
    }

    private static RishahException fejlen(Proeve p) throws Exception {
        try {
            p.koer();
        } catch (RishahException e) {
            return e;
        }
        throw new AssertionError("ingen RishahException");
    }

    private static Map<String, Object> kort(Object... kv) {
        Map<String, Object> mm = new LinkedHashMap<>();
        for (int k = 0; k < kv.length; k += 2) {
            mm.put((String) kv[k], kv[k + 1]);
        }
        return mm;
    }

    public static void main(String[] args) {
        Rishah r = new Rishah("rsh_test_gyldig", ADR, T, 1);

        proev("nøglen virker, og kaldet er POST med JSON", () -> {
            sand("Rishah ApS".equals(r.test().get("virksomhed")), "virksomhed");
            Map<String, Object> s = hent("/_sidste");
            lig(s.get("metode"), "POST");
            lig(s.get("sti"), "/platform/api/v1.php");
            lig(s.get("krop"), kort("handling", "test"));
            sand(((String) s.get("agent")).startsWith("rishah-java/"), "agent");
            sand(((String) s.get("type")).startsWith("application/json"), "type");
            lig(s.get("accept"), "application/json");
        });

        proev("opslag: EAN-nummer og land sendes rigtigt", () -> {
            lig(r.opslag(" 5798009169556 ", "dk").get("kan_modtage"), true);
            lig(krop(), kort("handling", "opslag", "land", "DK", "nummer", "5798009169556"));
            lig(r.opslag("12345678").get("kan_modtage"), false);
        });

        proev("send: XML og bilag base64-kodet", () -> {
            byte[] pdf = "%PDF-1.7 x".getBytes(StandardCharsets.UTF_8);
            lig(r.send("<Invoice><cbc:ID>1001</cbc:ID></Invoice>", List.of(new Bilag("faktura.pdf", pdf))).get("id"),
                    "s_1001");
            lig(krop().get("bilag"),
                    List.of(kort("filnavn", "faktura.pdf", "fil_base64", Base64.getEncoder().encodeToString(pdf))));
        });

        proev("ulovligt input sendes aldrig", () -> {
            long foer = antal();
            List<Bilag> mange = new ArrayList<>();
            for (int k = 0; k < 21; k++) {
                mange.add(new Bilag("a.pdf", new byte[] {1}));
            }
            List<Runnable> forsoeg = List.of(
                    () -> r.send("ikke xml"),
                    () -> r.send("<Invoice/>", mange),
                    () -> r.send("<Invoice/>", List.of(new Bilag("", new byte[] {1}))),
                    () -> r.svar("x1", "NEJ"),
                    () -> r.svar("x1", "RE", "XYZ", null),
                    () -> r.sendte(0, null),
                    () -> r.sendte(10, "1. december"),
                    () -> r.opslag(""),
                    () -> r.opslag("123", "Danmark"),
                    () -> r.virksomhedOpret(Map.of("land", "DK", "nummer", "1", "farve", "blå")),
                    () -> r.virksomhedOpret(Map.of("land", "FR", "nummer", "1")),
                    () -> r.webhook("http://eksempel.dk/hook"),
                    () -> r.status("a b"),
                    () -> r.kald("Send!", null));
            int k = 0;
            for (Runnable f : forsoeg) {
                k++;
                try {
                    f.run();
                    throw new AssertionError("forsøg " + k + " blev sendt");
                } catch (IllegalArgumentException e) {
                    // rigtigt
                }
            }
            lig(antal(), foer);
        });

        proev("forkert nøgle giver ugyldig_noegle, og nøglen står ikke i fejlen", () -> {
            RishahException e = fejlen(() -> new Rishah("rsh_forkert_hemmelig", ADR, T, 1).test());
            lig(e.getFejlkode(), "ugyldig_noegle");
            lig(e.getHttpStatus(), 401);
            sand(!e.erMidlertidig(), "midlertidig");
            sand(!(e.toString() + e.getMessage()).contains("rsh_forkert_hemmelig"), "nøglen står i fejlen");
        });

        proev("pakke uden API giver ingen_api_adgang", () -> {
            RishahException e = fejlen(() -> new Rishah("rsh_test_ingenapi", ADR, T, 1).test());
            lig(e.getFejlkode(), "ingen_api_adgang");
            lig(e.getHttpStatus(), 403);
        });

        proev("429: klienten venter og prøver igen", () -> {
            hent("/_nulstil");
            long foer = antal();
            lig(new Rishah("rsh_test_travl", ADR, T, 1).test().get("ok"), true);
            lig(antal(), foer + 2);
        });

        proev("429 uden genforsøg giver pause med ventetid", () -> {
            hent("/_nulstil");
            RishahException e = fejlen(() -> new Rishah("rsh_test_travl", ADR, T, 0).test());
            lig(e.getFejlkode(), "pause");
            lig(e.getRetryAfter(), 1);
            sand(e.erMidlertidig(), "midlertidig");
        });

        proev("dublet giver 409 med den førstes id", () -> {
            RishahException e = fejlen(() -> r.send("<Invoice><cbc:ID>DUBLET</cbc:ID></Invoice>"));
            lig(e.getFejlkode(), "dublet");
            lig(e.getHttpStatus(), 409);
            lig(e.getData().get("id"), "x1");
        });

        proev("status, hent, modtagne og svar; ikke_fundet og intern_fejl", () -> {
            lig(r.status("x1").get("status"), "leveret");
            lig(r.hent("x1", "oioubl").get("xml"), "<Invoice/>");
            lig(krop(), kort("handling", "hent", "id", "x1", "format", "oioubl"));
            lig(((List<?>) r.modtagne(10, "2026-12-01T00:00:00+01:00").get("modtagne")).size(), 1);
            lig(krop(), kort("handling", "modtagne", "max", 10, "siden", "2026-12-01T00:00:00+01:00"));
            lig(r.svar("x1", "ap").get("status"), "AP");
            lig(r.modtaget("x1").get("afsender"), "Leverandør ApS");
            lig(((List<?>) r.sendte().get("sendte")).size(), 1);
            RishahException e = fejlen(() -> r.status("findes-ikke"));
            lig(e.getFejlkode(), "ikke_fundet");
            lig(e.getHttpStatus(), 404);
            e = fejlen(() -> r.forVirksomhed("boom").test());
            lig(e.getFejlkode(), "intern_fejl");
            lig(e.getHttpStatus(), 500);
            sand(e.erMidlertidig(), "midlertidig");
        });

        proev("virksomheder: opret, list og send for en virksomhed", () -> {
            Map<String, Object> v = r.virksomhedOpret(kort("land", "dk", "nummer", "12345678", "ekstern_id", "kunde-17"));
            lig(krop(), kort("handling", "virksomhed_opret", "land", "DK", "nummer", "12345678", "ekstern_id", "kunde-17"));
            String vid = (String) m(v.get("virksomhed")).get("id");
            lig(r.virksomheder(10, 0).get("i_alt"), 1);
            lig(m(r.virksomhed(vid).get("virksomhed")).get("status"), "aktiv");
            r.forVirksomhed(vid).send("<Invoice><cbc:ID>2002</cbc:ID></Invoice>");
            lig(krop().get("virksomhed"), vid);
            lig(m(r.virksomhedLuk(vid, true).get("virksomhed")).get("status"), "lukket");
            lig(krop(), kort("handling", "virksomhed_luk", "id", vid, "tilladelse_ophoert", true));
        });

        proev("adresse uden https og tom nøgle afvises; nøglen vises ikke", () -> {
            List<Runnable> forsoeg = List.of(
                    () -> new Rishah("rsh_x", "http://rishah.dk", T, 1),
                    () -> new Rishah(" "),
                    () -> new Rishah("rsh x"));
            for (Runnable f : forsoeg) {
                try {
                    f.run();
                    throw new AssertionError("blev ikke afvist");
                } catch (IllegalArgumentException e) {
                    // rigtigt
                }
            }
            sand(!new Rishah("rsh_hemmelig_noegle", ADR, T, 1).toString().contains("rsh_hemmelig_noegle"), "nøglen vises");
        });

        proev("ingen server giver forbindelse, og omdirigeringer følges ikke", () -> {
            RishahException e = fejlen(() -> new Rishah("rsh_x", "http://127.0.0.1:1", Duration.ofSeconds(3), 1).test());
            lig(e.getFejlkode(), "forbindelse");
            sand(e.erMidlertidig(), "midlertidig");
            long foer = antal();
            e = fejlen(() -> new Rishah("rsh_test_omdiriger", ADR, T, 1).test());
            lig(e.getFejlkode(), "ugyldigt_svar");
            lig(e.getHttpStatus(), 308);
            lig(antal(), foer + 1);
        });

        proev("webhook: sæt adressen og tjek signaturen", () -> {
            String hem = (String) r.webhook("https://eksempel.dk/rishah").get("hemmelighed");
            String indhold = "{\"haendelse\":\"modtaget\",\"data\":{\"id\":\"x1\"},\"tid\":\"2026-12-26T10:00:00+01:00\"}";
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hem.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            StringBuilder b = new StringBuilder("sha256=");
            for (byte x : mac.doFinal(indhold.getBytes(StandardCharsets.UTF_8))) {
                b.append(String.format("%02x", x));
            }
            String sig = b.toString();
            sand(Webhook.tjekSignatur(indhold, sig, hem), "rigtig signatur");
            sand(Webhook.tjekSignatur(indhold.getBytes(StandardCharsets.UTF_8), sig, hem), "bytes");
            sand(!Webhook.tjekSignatur(indhold + " ", sig, hem), "ændret indhold");
            sand(!Webhook.tjekSignatur(indhold, sig.toUpperCase(), hem), "store bogstaver");
            sand(!Webhook.tjekSignatur(indhold, sig, "forkert"), "forkert hemmelighed");
            sand(!Webhook.tjekSignatur(indhold, "", hem), "tom signatur");
            sand(r.webhook("").get("webhook") == null, "slået fra");
        });

        System.out.println();
        System.out.println((i - fejl) + " af " + i + " prøver bestået");
        System.exit(fejl == 0 ? 0 : 1);
    }
}
