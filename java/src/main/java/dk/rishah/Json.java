package dk.rishah;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lille JSON-læser, så pakken ikke har afhængigheder.
 * Objekter bliver {@code Map<String, Object>}, lister {@code List<Object>}, tekst {@code String},
 * heltal {@code Long}, kommatal {@code Double}, sand/falsk {@code Boolean} og null {@code null}.
 */
final class Json {
    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    static Object parse(String tekst) {
        Json j = new Json(tekst);
        j.mellemrum();
        Object v = j.vaerdi();
        j.mellemrum();
        if (j.i != j.s.length()) {
            throw new IllegalArgumentException("Tegn efter JSON");
        }
        return v;
    }

    private void mellemrum() {
        while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) {
            i++;
        }
    }

    private char naeste() {
        if (i >= s.length()) {
            throw new IllegalArgumentException("JSON slutter for tidligt");
        }
        return s.charAt(i++);
    }

    private void forvent(String ord) {
        if (!s.startsWith(ord, i)) {
            throw new IllegalArgumentException("Ugyldig JSON ved " + i);
        }
        i += ord.length();
    }

    private Object vaerdi() {
        if (i >= s.length()) {
            throw new IllegalArgumentException("JSON slutter for tidligt");
        }
        char c = s.charAt(i);
        switch (c) {
            case '{': return objekt();
            case '[': return liste();
            case '"': return tekst();
            case 't': forvent("true"); return Boolean.TRUE;
            case 'f': forvent("false"); return Boolean.FALSE;
            case 'n': forvent("null"); return null;
            default: return tal();
        }
    }

    private Map<String, Object> objekt() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++;
        mellemrum();
        if (i < s.length() && s.charAt(i) == '}') {
            i++;
            return m;
        }
        while (true) {
            mellemrum();
            if (i >= s.length() || s.charAt(i) != '"') {
                throw new IllegalArgumentException("Forventede navn ved " + i);
            }
            String k = tekst();
            mellemrum();
            if (naeste() != ':') {
                throw new IllegalArgumentException("Forventede : ved " + i);
            }
            mellemrum();
            m.put(k, vaerdi());
            mellemrum();
            char c = naeste();
            if (c == '}') {
                return m;
            }
            if (c != ',') {
                throw new IllegalArgumentException("Forventede , ved " + i);
            }
        }
    }

    private List<Object> liste() {
        List<Object> l = new ArrayList<>();
        i++;
        mellemrum();
        if (i < s.length() && s.charAt(i) == ']') {
            i++;
            return l;
        }
        while (true) {
            mellemrum();
            l.add(vaerdi());
            mellemrum();
            char c = naeste();
            if (c == ']') {
                return l;
            }
            if (c != ',') {
                throw new IllegalArgumentException("Forventede , ved " + i);
            }
        }
    }

    private String tekst() {
        i++;
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = naeste();
            if (c == '"') {
                return b.toString();
            }
            if (c == '\\') {
                char e = naeste();
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) {
                            throw new IllegalArgumentException("Ugyldig \\u");
                        }
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                        break;
                    default: throw new IllegalArgumentException("Ugyldig escape ved " + i);
                }
            } else {
                b.append(c);
            }
        }
    }

    private Object tal() {
        int start = i;
        boolean komma = false;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
            char c = s.charAt(i);
            if (c == '.' || c == 'e' || c == 'E') {
                komma = true;
            }
            i++;
        }
        String t = s.substring(start, i);
        if (t.isEmpty()) {
            throw new IllegalArgumentException("Ugyldig JSON ved " + start);
        }
        if (!komma) {
            try {
                return Long.parseLong(t);
            } catch (NumberFormatException ignored) {
                // for stort til long — bliver kommatal
            }
        }
        return Double.parseDouble(t);
    }

    /** Skriver Map, List, String, Number, Boolean og null som JSON. */
    static String skriv(Object v) {
        StringBuilder b = new StringBuilder();
        skriv(b, v);
        return b.toString();
    }

    private static void skriv(StringBuilder b, Object v) {
        if (v == null) {
            b.append("null");
        } else if (v instanceof String) {
            String t = (String) v;
            b.append('"');
            for (int k = 0; k < t.length(); k++) {
                char c = t.charAt(k);
                switch (c) {
                    case '"': b.append("\\\""); break;
                    case '\\': b.append("\\\\"); break;
                    case '\n': b.append("\\n"); break;
                    case '\r': b.append("\\r"); break;
                    case '\t': b.append("\\t"); break;
                    default:
                        if (c < 0x20) {
                            b.append(String.format("\\u%04x", (int) c));
                        } else {
                            b.append(c);
                        }
                }
            }
            b.append('"');
        } else if (v instanceof Boolean || v instanceof Integer || v instanceof Long) {
            b.append(v);
        } else if (v instanceof Map) {
            b.append('{');
            boolean foerste = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!foerste) {
                    b.append(',');
                }
                foerste = false;
                skriv(b, String.valueOf(e.getKey()));
                b.append(':');
                skriv(b, e.getValue());
            }
            b.append('}');
        } else if (v instanceof List) {
            b.append('[');
            boolean foerste = true;
            for (Object o : (List<?>) v) {
                if (!foerste) {
                    b.append(',');
                }
                foerste = false;
                skriv(b, o);
            }
            b.append(']');
        } else {
            throw new IllegalArgumentException("Kan ikke skrives som JSON: " + v.getClass().getSimpleName());
        }
    }
}
