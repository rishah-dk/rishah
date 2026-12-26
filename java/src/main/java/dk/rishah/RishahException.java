package dk.rishah;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Kastes, når et kald ikke lykkes. Læs den faste kode med {@link #getFejlkode()}, fx «ugyldig_noegle»,
 * «ingen_api_adgang», «pause», «dublet», «ikke_fundet» eller «intern_fejl».
 * Fra klienten: forbindelse og ugyldigt_svar.
 *
 * <p>Et felt med en form, der ikke kan sendes, giver {@link IllegalArgumentException}, før noget sendes.
 */
public final class RishahException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private static final List<String> MIDLERTIDIG =
            Arrays.asList("pause", "intern_fejl", "cvr_utilgaengelig", "forbindelse");

    private final String fejlkode;
    private final int httpStatus;
    private final Integer retryAfter;
    private final transient Map<String, Object> data;

    RishahException(String fejlkode, String besked, int httpStatus, Integer retryAfter, Map<String, Object> data) {
        super(besked);
        this.fejlkode = fejlkode;
        this.httpStatus = httpStatus;
        this.retryAfter = retryAfter;
        this.data = data == null ? Collections.emptyMap() : Collections.unmodifiableMap(data);
    }

    /** Den faste fejlkode. */
    public String getFejlkode() {
        return fejlkode;
    }

    /** HTTP-status fra Rishah. 0, hvis der aldrig kom et svar. */
    public int getHttpStatus() {
        return httpStatus;
    }

    /** Sekunder, der skal ventes før næste forsøg (kun ved pause), ellers null. */
    public Integer getRetryAfter() {
        return retryAfter;
    }

    /** Hele fejlsvaret fra Rishah, fx med «id» ved en dublet. Tomt, hvis der ikke kom et. */
    public Map<String, Object> getData() {
        return data;
    }

    /** Kan det betale sig at prøve igen om lidt? */
    public boolean erMidlertidig() {
        return MIDLERTIDIG.contains(fejlkode);
    }

    @Override
    public String toString() {
        return "RishahException[" + fejlkode + "]: " + getMessage();
    }
}
