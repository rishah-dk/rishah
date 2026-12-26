package dk.rishah;

/** En fil, der lægges ind i e-fakturaen, fx fakturaen som PDF. */
public final class Bilag {
    final String filnavn;
    final byte[] indhold;

    public Bilag(String filnavn, byte[] indhold) {
        this.filnavn = filnavn == null ? "" : filnavn.trim();
        this.indhold = indhold == null ? new byte[0] : indhold.clone();
    }
}
