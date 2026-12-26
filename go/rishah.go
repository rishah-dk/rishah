// Package rishah er en klient til Rishah — send og modtag e-fakturaer gennem NemHandel og Peppol
// fra jeres eget regnskabs- eller fakturasystem.
//
//	r, err := rishah.New(os.Getenv("RISHAH_NOEGLE"))
//	o, err := r.Opslag(ctx, "5798009169556", "DK", "")
//	if o["kan_modtage"] == true {
//		s, err := r.Send(ctx, xml, nil, "")   // Peppol BIS 3 eller OIOUBL
//		fmt.Println(s["id"], s["status"])
//	}
//
// Alle kald er POST med JSON til samme adresse og nøglen i «Authorization: Bearer». Systemer, der
// sender for mange virksomheder, giver virksomhedens id med i virksomhed (tom tekst = jeres egen konto).
//
// Nøglen hører hjemme på serveren. Send den aldrig ud til en browser eller en app.
package rishah

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

// Version er pakkens version.
const Version = "1.0.1"

// StandardAdresse er adressen på Rishah.
const StandardAdresse = "https://rishah.dk"

// Sti er API'ets sti på adressen.
const Sti = "/platform/api/v1.php"

// Svarkoder er koderne til svar på en modtaget faktura (Peppol Invoice Response).
var Svarkoder = []string{"AB", "IP", "UQ", "CA", "RE", "AP", "PD"}

// Svargrunde er grundene, der kan gives med et svar.
var Svargrunde = []string{"REF", "LEG", "REC", "QUA", "DEL", "PRI", "QTY", "ITM", "PAY", "UNR", "FIN", "OTH"}

// OpretFelter er felterne, en virksomhed kan oprettes med.
var OpretFelter = []string{"land", "nummer", "navn", "adresse", "postnr", "by", "email", "telefon", "ean", "ekstern_id", "fuldmagt_givet_af"}

const (
	maksBilag      = 20
	maksBilagBytes = 5 * 1024 * 1024
	maksBilagIAlt  = 10 * 1024 * 1024
)

var (
	tidForm      = regexp.MustCompile(`^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?(Z|[+-]\d\d:\d\d)$`)
	handlingForm = regexp.MustCompile(`^[a-z_]{2,40}$`)
	landForm     = regexp.MustCompile(`^[A-Z]{2}$`)
	signaturForm = regexp.MustCompile(`^sha256=([0-9a-f]{64})$`)
)

// Svar er et svar fra Rishah, som det kom. Har altid "ok": true.
type Svar = map[string]any

// Bilag er en fil, der lægges ind i e-fakturaen, fx fakturaen som PDF.
type Bilag struct {
	Filnavn string
	Indhold []byte
}

// Fejl er en fejl fra Rishah, eller forbindelse/ugyldigt_svar fra klienten. Læs den faste kode i Fejlkode.
type Fejl struct {
	Fejlkode   string
	Besked     string
	HTTPStatus int
	// RetryAfter er sekunder, der skal ventes (kun ved pause, 429), ellers 0.
	RetryAfter int
	// Data er hele fejlsvaret fra Rishah, fx med "id" ved en dublet.
	Data map[string]any
}

func (e *Fejl) Error() string { return "rishah: " + e.Fejlkode + ": " + e.Besked }

// Midlertidig fortæller, om det kan betale sig at prøve igen om lidt.
func (e *Fejl) Midlertidig() bool {
	switch e.Fejlkode {
	case "pause", "intern_fejl", "cvr_utilgaengelig", "forbindelse":
		return true
	}
	return false
}

// ErrUgyldigtInput gives (indpakket), når et felt har en form, der ikke kan sendes. Intet er sendt.
var ErrUgyldigtInput = errors.New("rishah: ugyldigt input")

func ugyldig(besked string) error { return fmt.Errorf("%w: %s", ErrUgyldigtInput, besked) }

// Client taler med Rishah. Den må deles mellem goroutiner.
type Client struct {
	noegle        string
	adresse       string
	forsoegVed429 int
	http          *http.Client
}

// Valg ændrer en Client.
type Valg func(*Client)

// MedAdresse bruges kun til prøver: en anden adresse end https://rishah.dk.
func MedAdresse(a string) Valg { return func(c *Client) { c.adresse = a } }

// MedTimeout sætter, hvor længe der højst ventes på et svar. Standard 60 sekunder.
func MedTimeout(d time.Duration) Valg { return func(c *Client) { c.http.Timeout = d } }

// MedForsoegVed429 sætter, hvor mange gange et kald prøves igen, når Rishah beder om at vente højst 5 sekunder. Standard 1.
func MedForsoegVed429(n int) Valg { return func(c *Client) { c.forsoegVed429 = n } }

// New laver en Client med API-nøglen (rsh_…) fra Indstillinger → API på rishah.dk.
func New(noegle string, valg ...Valg) (*Client, error) {
	c := &Client{noegle: noegle, adresse: StandardAdresse, forsoegVed429: 1, http: &http.Client{
		Timeout: 60 * time.Second,
		// Følger aldrig en omdirigering: nøglen må ikke sendes videre til en anden adresse.
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}
	for _, v := range valg {
		v(c)
	}
	if strings.TrimSpace(noegle) == "" || strings.ContainsAny(noegle, " \t\r\n") {
		return nil, ugyldig("API-nøglen er tom eller indeholder mellemrum.")
	}
	u, err := url.Parse(c.adresse)
	if err != nil {
		return nil, ugyldig("Adressen skal begynde med https://.")
	}
	h := u.Hostname()
	lokal := h == "127.0.0.1" || h == "localhost" || h == "::1"
	if u.Scheme != "https" && !(u.Scheme == "http" && lokal) {
		return nil, ugyldig("Adressen skal begynde med https://.") // nøglen sendes aldrig ukrypteret
	}
	c.adresse = strings.TrimRight(c.adresse, "/")
	return c, nil
}

// String viser aldrig nøglen.
func (c *Client) String() string { return "rishah.Client[" + c.adresse + "]" }

// GoString viser aldrig nøglen (fmt %#v).
func (c *Client) GoString() string { return c.String() }

// Test prøver nøglen. Svarer med kontoens navn, nummer og pakke.
func (c *Client) Test(ctx context.Context, virksomhed string) (Svar, error) {
	return c.Kald(ctx, "test", nil, virksomhed)
}

// Opslag: kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? Nummeret er CVR-, EAN-,
// moms- eller organisationsnummer; land er fx "DK".
func (c *Client) Opslag(ctx context.Context, nummer, land, virksomhed string) (Svar, error) {
	n := strings.TrimSpace(nummer)
	if n == "" || utf8.RuneCountInString(n) > 50 {
		return nil, ugyldig("Modtagerens nummer skal være 1–50 tegn.")
	}
	l, err := tjekLand(land)
	if err != nil {
		return nil, err
	}
	return c.Kald(ctx, "opslag", map[string]any{"land": l, "nummer": n}, virksomhed)
}

// Send sender en faktura eller kreditnota (Peppol BIS 3 eller OIOUBL). Bilag lægges ind i e-fakturaen:
// højst 20 filer, 5 MB pr. fil og 10 MB i alt.
func (c *Client) Send(ctx context.Context, xml string, bilag []Bilag, virksomhed string) (Svar, error) {
	if !strings.HasPrefix(strings.TrimLeft(xml, "\uFEFF \t\r\n"), "<") {
		return nil, ugyldig("E-fakturaen skal være XML (Peppol BIS 3 eller OIOUBL).")
	}
	felter := map[string]any{"xml": xml}
	if len(bilag) > 0 {
		b, err := tjekBilag(bilag)
		if err != nil {
			return nil, err
		}
		felter["bilag"] = b
	}
	return c.Kald(ctx, "send", felter, virksomhed)
}

// Status for en sendt faktura.
func (c *Client) Status(ctx context.Context, id, virksomhed string) (Svar, error) {
	return c.medId(ctx, "status", id, "", virksomhed)
}

// Hent en sendt faktura med filen og en PDF. Format: "original", "peppol", "oioubl" eller "" (jeres standard).
func (c *Client) Hent(ctx context.Context, id, format, virksomhed string) (Svar, error) {
	return c.medId(ctx, "hent", id, format, virksomhed)
}

// Modtaget henter én modtaget faktura med filen og en PDF.
func (c *Client) Modtaget(ctx context.Context, id, format, virksomhed string) (Svar, error) {
	return c.medId(ctx, "modtaget", id, format, virksomhed)
}

// Sendte giver de sendte fakturaer, nyeste først. siden (fx "2026-12-01T00:00:00+01:00") giver kun de nye; "" giver alle.
func (c *Client) Sendte(ctx context.Context, max int, siden, virksomhed string) (Svar, error) {
	return c.liste(ctx, "sendte", max, siden, virksomhed)
}

// Modtagne giver de modtagne fakturaer, nyeste først.
func (c *Client) Modtagne(ctx context.Context, max int, siden, virksomhed string) (Svar, error) {
	return c.liste(ctx, "modtagne", max, siden, virksomhed)
}

// Svar på en modtaget faktura til leverandøren. Kode: AB modtaget, IP under behandling, UQ spørgsmål,
// CA godkendt med forbehold, RE afvist, AP godkendt, PD betalt. grund og tekst må være "".
func (c *Client) Svar(ctx context.Context, id, kode, grund, tekst, virksomhed string) (Svar, error) {
	i, err := tjekId(id, "Id")
	if err != nil {
		return nil, err
	}
	k := strings.ToUpper(strings.TrimSpace(kode))
	if !indeholder(Svarkoder, k) {
		return nil, ugyldig("Koden skal være en af " + strings.Join(Svarkoder, ", ") + ".")
	}
	felter := map[string]any{"id": i, "kode": k}
	if grund != "" {
		g := strings.ToUpper(strings.TrimSpace(grund))
		if !indeholder(Svargrunde, g) {
			return nil, ugyldig("Grunden skal være en af " + strings.Join(Svargrunde, ", ") + ".")
		}
		felter["grund"] = g
	}
	if tekst != "" {
		if utf8.RuneCountInString(tekst) > 1000 {
			return nil, ugyldig("Teksten må højst være 1000 tegn.")
		}
		felter["tekst"] = tekst
	}
	return c.Kald(ctx, "svar", felter, virksomhed)
}

// VirksomhedOpret opretter en virksomhed, I sender og modtager for (Enterprise med partneraftalen godkendt),
// fx map[string]any{"land": "DK", "nummer": "12345678", "ekstern_id": "kunde-17"}. Id'et står i svar["virksomhed"]["id"].
func (c *Client) VirksomhedOpret(ctx context.Context, felter map[string]any) (Svar, error) {
	f := map[string]any{}
	for k, v := range felter {
		if !indeholder(OpretFelter, k) {
			return nil, ugyldig("Ukendt felt: " + k)
		}
		f[k] = v
	}
	if nr, _ := f["nummer"].(string); strings.TrimSpace(nr) == "" {
		return nil, ugyldig("Virksomhedens nummer mangler.")
	}
	ls, _ := f["land"].(string)
	l, err := tjekLand(ls)
	if err != nil {
		return nil, err
	}
	if !indeholder([]string{"DK", "SE", "NO", "DE", "BE", "CH"}, l) {
		return nil, ugyldig("Landet skal være DK, SE, NO, DE, BE eller CH.")
	}
	f["land"] = l
	return c.Kald(ctx, "virksomhed_opret", f, "")
}

// Virksomheder giver jeres virksomheder, nyeste først.
func (c *Client) Virksomheder(ctx context.Context, max, fra int) (Svar, error) {
	if max < 1 || max > 500 {
		return nil, ugyldig("max skal være mellem 1 og 500.")
	}
	if fra < 0 {
		return nil, ugyldig("fra må ikke være negativ.")
	}
	return c.Kald(ctx, "virksomheder", map[string]any{"max": max, "fra": fra}, "")
}

// Virksomhed giver én af jeres virksomheder.
func (c *Client) Virksomhed(ctx context.Context, id string) (Svar, error) {
	return c.medId(ctx, "virksomhed", id, "", "")
}

// VirksomhedLuk lukker en virksomhed 30 dage efter udgangen af måneden – eller straks, når tilladelsen til jer er ophørt.
func (c *Client) VirksomhedLuk(ctx context.Context, id string, tilladelseOphoert bool) (Svar, error) {
	i, err := tjekId(id, "Id")
	if err != nil {
		return nil, err
	}
	felter := map[string]any{"id": i}
	if tilladelseOphoert {
		felter["tilladelse_ophoert"] = true
	}
	return c.Kald(ctx, "virksomhed_luk", felter, "")
}

// Webhook sætter adressen, Rishah giver besked til. Svaret har "hemmelighed" til TjekSignatur. "" slår det fra.
func (c *Client) Webhook(ctx context.Context, adresse string) (Svar, error) {
	u := strings.TrimSpace(adresse)
	if u != "" && !strings.HasPrefix(strings.ToLower(u), "https://") {
		return nil, ugyldig("Webhook-adressen skal begynde med https://.")
	}
	return c.Kald(ctx, "webhook", map[string]any{"url": u}, "")
}

// Kald er ethvert andet kald i API-vejledningen, fx Kald(ctx, "send_dokument", map[string]any{"xml": xml}, "").
func (c *Client) Kald(ctx context.Context, handling string, felter map[string]any, virksomhed string) (Svar, error) {
	if !handlingForm.MatchString(handling) {
		return nil, ugyldig("Ukendt handling: " + handling)
	}
	if _, ok := felter["handling"]; ok {
		return nil, ugyldig("«handling» og «virksomhed» gives som egne argumenter.")
	}
	if _, ok := felter["virksomhed"]; ok {
		return nil, ugyldig("«handling» og «virksomhed» gives som egne argumenter.")
	}
	krop := map[string]any{"handling": handling}
	if virksomhed != "" {
		v, err := tjekId(virksomhed, "Virksomhedens id")
		if err != nil {
			return nil, err
		}
		krop["virksomhed"] = v
	}
	for k, v := range felter {
		krop[k] = v
	}
	return c.post(ctx, krop)
}

func (c *Client) medId(ctx context.Context, handling, id, format, virksomhed string) (Svar, error) {
	i, err := tjekId(id, "Id")
	if err != nil {
		return nil, err
	}
	felter := map[string]any{"id": i}
	if format != "" {
		if !indeholder([]string{"original", "peppol", "oioubl"}, format) {
			return nil, ugyldig("Formatet skal være «original», «peppol» eller «oioubl».")
		}
		felter["format"] = format
	}
	return c.Kald(ctx, handling, felter, virksomhed)
}

func (c *Client) liste(ctx context.Context, handling string, max int, siden, virksomhed string) (Svar, error) {
	if max < 1 || max > 200 {
		return nil, ugyldig("max skal være mellem 1 og 200.")
	}
	felter := map[string]any{"max": max}
	if siden != "" {
		if !tidForm.MatchString(siden) {
			return nil, ugyldig("siden skal være et tidspunkt som 2026-12-01T00:00:00+01:00.")
		}
		felter["siden"] = siden
	}
	return c.Kald(ctx, handling, felter, virksomhed)
}

func (c *Client) post(ctx context.Context, krop map[string]any) (Svar, error) {
	b, err := json.Marshal(krop)
	if err != nil {
		return nil, ugyldig("Felterne kunne ikke laves om til JSON.")
	}
	var status int
	var tekst []byte
	var vent int
	harVent := false
	for forsoeg := 0; ; forsoeg++ {
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.adresse+Sti, bytes.NewReader(b))
		if err != nil {
			return nil, &Fejl{Fejlkode: "forbindelse", Besked: "Rishah kunne ikke nås."}
		}
		req.Header.Set("Authorization", "Bearer "+c.noegle)
		req.Header.Set("Content-Type", "application/json; charset=utf-8")
		req.Header.Set("Accept", "application/json")
		req.Header.Set("User-Agent", "rishah-go/"+Version)
		svar, err := c.http.Do(req)
		if err != nil {
			if ctx.Err() != nil {
				return nil, ctx.Err()
			}
			return nil, &Fejl{Fejlkode: "forbindelse", Besked: "Rishah kunne ikke nås: " + rensFejl(err)}
		}
		tekst, err = io.ReadAll(io.LimitReader(svar.Body, 64<<20))
		svar.Body.Close()
		if err != nil {
			return nil, &Fejl{Fejlkode: "forbindelse", Besked: "Svaret fra Rishah blev afbrudt."}
		}
		status = svar.StatusCode
		harVent = false
		if n, err := strconv.Atoi(svar.Header.Get("Retry-After")); err == nil {
			vent, harVent = n, true
		} else {
			var d struct {
				Sekunder *int `json:"sekunder"`
			}
			if json.Unmarshal(tekst, &d) == nil && d.Sekunder != nil {
				vent, harVent = *d.Sekunder, true
			}
		}
		if status == 429 && forsoeg < c.forsoegVed429 && harVent && vent <= 5 {
			select {
			case <-time.After(time.Duration(max(1, vent)) * time.Second):
				continue
			case <-ctx.Done():
				return nil, ctx.Err()
			}
		}
		break
	}

	var data map[string]any
	_ = json.Unmarshal(tekst, &data)
	if status >= 200 && status < 300 {
		if data == nil || data["ok"] != true {
			return nil, &Fejl{Fejlkode: "ugyldigt_svar", Besked: "Svaret fra Rishah kunne ikke læses.", HTTPStatus: status}
		}
		return data, nil
	}
	f := &Fejl{Fejlkode: "ugyldigt_svar", Besked: fmt.Sprintf("Rishah svarede %d.", status), HTTPStatus: status, Data: data}
	if k, ok := data["fejl"].(string); ok {
		f.Fejlkode = k
	}
	if s, ok := data["besked"].(string); ok {
		f.Besked = s
	}
	if status == 429 {
		f.RetryAfter = 1
		if harVent {
			f.RetryAfter = vent
		}
	}
	return nil, f
}

// rensFejl giver netværksfejlen uden adressen (den indeholder aldrig nøglen, men kan være lang).
func rensFejl(err error) string {
	var u *url.Error
	if errors.As(err, &u) {
		return u.Err.Error()
	}
	return err.Error()
}

// TjekSignatur tjekker signaturen på en besked til jeres webhook. Headeren «X-Rishah-Signatur: sha256=<hex>»
// er HMAC-SHA256 af hele indholdet med hemmeligheden. Brug det indhold, der kom ind – ikke en udgave,
// der er læst og skrevet igen.
func TjekSignatur(indhold []byte, signatur, hemmelighed string) bool {
	m := signaturForm.FindStringSubmatch(strings.TrimSpace(signatur))
	if m == nil || hemmelighed == "" {
		return false
	}
	return hmacLig(indhold, hemmelighed, m[1])
}

func tjekId(id, navn string) (string, error) {
	v := strings.TrimSpace(id)
	if v == "" || len(v) > 200 || strings.ContainsAny(v, " \t\r\n") {
		return "", ugyldig(navn + " skal være 1–200 tegn uden mellemrum.")
	}
	return v, nil
}

func tjekLand(land string) (string, error) {
	l := strings.ToUpper(strings.TrimSpace(land))
	if !landForm.MatchString(l) {
		return "", ugyldig("Landet skal være to bogstaver, fx «DK».")
	}
	return l, nil
}

func tjekBilag(bilag []Bilag) ([]map[string]string, error) {
	if len(bilag) > maksBilag {
		return nil, ugyldig(fmt.Sprintf("Højst %d bilag.", maksBilag))
	}
	ud := make([]map[string]string, 0, len(bilag))
	iAlt := 0
	for _, b := range bilag {
		navn := strings.TrimSpace(b.Filnavn)
		if navn == "" || len(b.Indhold) == 0 {
			return nil, ugyldig("Hvert bilag skal have Filnavn og Indhold.")
		}
		if len(b.Indhold) > maksBilagBytes {
			return nil, ugyldig("Bilaget «" + navn + "» er større end 5 MB.")
		}
		iAlt += len(b.Indhold)
		ud = append(ud, map[string]string{"filnavn": navn, "fil_base64": base64.StdEncoding.EncodeToString(b.Indhold)})
	}
	if iAlt > maksBilagIAlt {
		return nil, ugyldig("Bilagene fylder mere end 10 MB i alt.")
	}
	return ud, nil
}

func indeholder(liste []string, v string) bool {
	for _, x := range liste {
		if x == v {
			return true
		}
	}
	return false
}
