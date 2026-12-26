package dk.rishah;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Tjek af beskeder til jeres webhook. */
public final class Webhook {
    private Webhook() {
    }

    /**
     * Headeren «X-Rishah-Signatur: sha256=&lt;hex&gt;» er HMAC-SHA256 af hele indholdet med hemmeligheden.
     * Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen.
     */
    public static boolean tjekSignatur(byte[] indhold, String signatur, String hemmelighed) {
        if (indhold == null || signatur == null || hemmelighed == null || hemmelighed.isEmpty()) {
            return false;
        }
        String s = signatur.trim();
        if (!s.matches("sha256=[0-9a-f]{64}")) {
            return false;
        }
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(hemmelighed.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = m.doFinal(indhold);
            StringBuilder b = new StringBuilder();
            for (byte x : h) {
                b.append(String.format("%02x", x));
            }
            return MessageDigest.isEqual(b.toString().getBytes(StandardCharsets.US_ASCII),
                    s.substring(7).getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.GeneralSecurityException e) {
            return false;
        }
    }

    /** Som ovenfor, når indholdet allerede er tekst (UTF-8). */
    public static boolean tjekSignatur(String indhold, String signatur, String hemmelighed) {
        return indhold != null && tjekSignatur(indhold.getBytes(StandardCharsets.UTF_8), signatur, hemmelighed);
    }
}
