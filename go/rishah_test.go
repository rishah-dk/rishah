package rishah

// De 14 prøver mod den falske Rishah (proeve/server.py på port 8091).

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"reflect"
	"strings"
	"testing"
	"time"
)

const adr = "http://127.0.0.1:8091"

var ctx = context.Background()

func klient(t *testing.T, noegle string, valg ...Valg) *Client {
	t.Helper()
	c, err := New(noegle, append([]Valg{MedAdresse(adr)}, valg...)...)
	if err != nil {
		t.Fatal(err)
	}
	return c
}

type sidsteKald struct {
	Sti    string         `json:"sti"`
	Krop   map[string]any `json:"krop"`
	Agent  string         `json:"agent"`
	Type   string         `json:"type"`
	Accept string         `json:"accept"`
}

func hentJSON(t *testing.T, sti string, ud any) {
	t.Helper()
	r, err := http.Get(adr + sti)
	if err != nil {
		t.Fatal(err)
	}
	defer r.Body.Close()
	json.NewDecoder(r.Body).Decode(ud)
}

func sidste(t *testing.T) sidsteKald { var s sidsteKald; hentJSON(t, "/_sidste", &s); return s }
func antal(t *testing.T) int         { var a struct{ Antal int }; hentJSON(t, "/_antal", &a); return a.Antal }
func nulstil(t *testing.T)           { var x any; hentJSON(t, "/_nulstil", &x) }

func lig(t *testing.T, fik, ventet any) {
	t.Helper()
	a, _ := json.Marshal(fik)
	b, _ := json.Marshal(ventet)
	var x, y any
	json.Unmarshal(a, &x)
	json.Unmarshal(b, &y)
	if !reflect.DeepEqual(x, y) {
		t.Fatalf("fik %s, ventede %s", a, b)
	}
}

func fejl(t *testing.T, _ any, err error) *Fejl {
	t.Helper()
	var f *Fejl
	if !errors.As(err, &f) {
		t.Fatalf("ventede *Fejl, fik %v", err)
	}
	return f
}

func m(v any) map[string]any { return v.(map[string]any) }

func Test01NoeglenVirker(t *testing.T) {
	s, err := klient(t, "rsh_test_gyldig").Test(ctx, "")
	if err != nil || s["virksomhed"] != "Rishah ApS" {
		t.Fatal(s, err)
	}
	k := sidste(t)
	lig(t, k.Sti, "/platform/api/v1.php")
	lig(t, k.Krop, map[string]any{"handling": "test"})
	if !strings.HasPrefix(k.Agent, "rishah-go/") || !strings.HasPrefix(k.Type, "application/json") || k.Accept != "application/json" {
		t.Fatal(k)
	}
}

func Test02Opslag(t *testing.T) {
	r := klient(t, "rsh_test_gyldig")
	s, err := r.Opslag(ctx, " 5798009169556 ", "dk", "")
	if err != nil || s["kan_modtage"] != true {
		t.Fatal(s, err)
	}
	lig(t, sidste(t).Krop, map[string]any{"handling": "opslag", "land": "DK", "nummer": "5798009169556"})
	s, _ = r.Opslag(ctx, "12345678", "DK", "")
	if s["kan_modtage"] != false {
		t.Fatal(s)
	}
}

func Test03SendMedBilag(t *testing.T) {
	s, err := klient(t, "rsh_test_gyldig").Send(ctx, "<Invoice><cbc:ID>1001</cbc:ID></Invoice>", []Bilag{{"faktura.pdf", []byte("%PDF-1.7 x")}}, "")
	if err != nil || s["id"] != "s_1001" {
		t.Fatal(s, err)
	}
	lig(t, sidste(t).Krop["bilag"], []map[string]string{{"filnavn": "faktura.pdf", "fil_base64": base64.StdEncoding.EncodeToString([]byte("%PDF-1.7 x"))}})
}

func Test04UlovligtSendesAldrig(t *testing.T) {
	r := klient(t, "rsh_test_gyldig")
	foer := antal(t)
	mange := make([]Bilag, 21)
	for i := range mange {
		mange[i] = Bilag{"a.pdf", []byte("x")}
	}
	forsoeg := []func() error{
		func() error { _, e := r.Send(ctx, "ikke xml", nil, ""); return e },
		func() error { _, e := r.Send(ctx, "<Invoice/>", mange, ""); return e },
		func() error { _, e := r.Send(ctx, "<Invoice/>", []Bilag{{"", []byte("x")}}, ""); return e },
		func() error { _, e := r.Svar(ctx, "x1", "NEJ", "", "", ""); return e },
		func() error { _, e := r.Svar(ctx, "x1", "RE", "XYZ", "", ""); return e },
		func() error { _, e := r.Sendte(ctx, 0, "", ""); return e },
		func() error { _, e := r.Sendte(ctx, 10, "1. december", ""); return e },
		func() error { _, e := r.Opslag(ctx, "", "DK", ""); return e },
		func() error { _, e := r.Opslag(ctx, "123", "Danmark", ""); return e },
		func() error {
			_, e := r.VirksomhedOpret(ctx, map[string]any{"land": "DK", "nummer": "1", "farve": "blå"})
			return e
		},
		func() error { _, e := r.VirksomhedOpret(ctx, map[string]any{"land": "FR", "nummer": "1"}); return e },
		func() error { _, e := r.Webhook(ctx, "http://eksempel.dk/hook"); return e },
		func() error { _, e := r.Status(ctx, "a b", ""); return e },
		func() error { _, e := r.Kald(ctx, "Send!", nil, ""); return e },
	}
	for i, f := range forsoeg {
		if err := f(); !errors.Is(err, ErrUgyldigtInput) {
			t.Fatalf("forsøg %d: %v", i, err)
		}
	}
	lig(t, antal(t), foer)
}

func Test05ForkertNoegle(t *testing.T) {
	s, err := klient(t, "rsh_forkert_hemmelig").Test(ctx, "")
	f := fejl(t, s, err)
	if f.Fejlkode != "ugyldig_noegle" || f.HTTPStatus != 401 || f.Midlertidig() {
		t.Fatal(f)
	}
	if strings.Contains(f.Error()+fmt.Sprintf("%v %+v", f, *f), "rsh_forkert_hemmelig") {
		t.Fatal("nøglen står i fejlen")
	}
}

func Test06IngenAPIAdgang(t *testing.T) {
	s, err := klient(t, "rsh_test_ingenapi").Test(ctx, "")
	f := fejl(t, s, err)
	if f.Fejlkode != "ingen_api_adgang" || f.HTTPStatus != 403 {
		t.Fatal(f)
	}
}

func Test07VenterOgProeverIgen(t *testing.T) {
	nulstil(t)
	foer := antal(t)
	s, err := klient(t, "rsh_test_travl").Test(ctx, "")
	if err != nil || s["ok"] != true {
		t.Fatal(s, err)
	}
	lig(t, antal(t), foer+2)
}

func Test08UdenGenforsoeg(t *testing.T) {
	nulstil(t)
	s, err := klient(t, "rsh_test_travl", MedForsoegVed429(0)).Test(ctx, "")
	f := fejl(t, s, err)
	if f.Fejlkode != "pause" || f.RetryAfter != 1 || !f.Midlertidig() {
		t.Fatal(f)
	}
}

func Test09Dublet(t *testing.T) {
	s, err := klient(t, "rsh_test_gyldig").Send(ctx, "<Invoice><cbc:ID>DUBLET</cbc:ID></Invoice>", nil, "")
	f := fejl(t, s, err)
	if f.Fejlkode != "dublet" || f.HTTPStatus != 409 || f.Data["id"] != "x1" {
		t.Fatal(f)
	}
}

func Test10StatusHentModtagneSvar(t *testing.T) {
	r := klient(t, "rsh_test_gyldig")
	if s, _ := r.Status(ctx, "x1", ""); s["status"] != "leveret" {
		t.Fatal(s)
	}
	if s, _ := r.Hent(ctx, "x1", "oioubl", ""); s["xml"] != "<Invoice/>" {
		t.Fatal(s)
	}
	lig(t, sidste(t).Krop, map[string]any{"handling": "hent", "id": "x1", "format": "oioubl"})
	if s, _ := r.Modtagne(ctx, 10, "2026-12-01T00:00:00+01:00", ""); len(s["modtagne"].([]any)) != 1 {
		t.Fatal(s)
	}
	lig(t, sidste(t).Krop, map[string]any{"handling": "modtagne", "max": 10, "siden": "2026-12-01T00:00:00+01:00"})
	if s, _ := r.Svar(ctx, "x1", "ap", "", "", ""); s["status"] != "AP" {
		t.Fatal(s)
	}
	if s, _ := r.Modtaget(ctx, "x1", "", ""); s["afsender"] != "Leverandør ApS" {
		t.Fatal(s)
	}
	if s, _ := r.Sendte(ctx, 50, "", ""); len(s["sendte"].([]any)) != 1 {
		t.Fatal(s)
	}
	s, err := r.Status(ctx, "findes-ikke", "")
	if f := fejl(t, s, err); f.Fejlkode != "ikke_fundet" || f.HTTPStatus != 404 {
		t.Fatal(f)
	}
	s, err = r.Test(ctx, "boom")
	if f := fejl(t, s, err); f.Fejlkode != "intern_fejl" || f.HTTPStatus != 500 || !f.Midlertidig() {
		t.Fatal(f)
	}
}

func Test11Virksomheder(t *testing.T) {
	r := klient(t, "rsh_test_gyldig")
	v, err := r.VirksomhedOpret(ctx, map[string]any{"land": "dk", "nummer": "12345678", "ekstern_id": "kunde-17"})
	if err != nil {
		t.Fatal(err)
	}
	lig(t, sidste(t).Krop, map[string]any{"handling": "virksomhed_opret", "land": "DK", "nummer": "12345678", "ekstern_id": "kunde-17"})
	vid := m(v["virksomhed"])["id"].(string)
	if s, _ := r.Virksomheder(ctx, 10, 0); s["i_alt"] != float64(1) {
		t.Fatal(s)
	}
	if s, _ := r.Virksomhed(ctx, vid); m(s["virksomhed"])["status"] != "aktiv" {
		t.Fatal(s)
	}
	if _, err := r.Send(ctx, "<Invoice><cbc:ID>2002</cbc:ID></Invoice>", nil, vid); err != nil {
		t.Fatal(err)
	}
	lig(t, sidste(t).Krop["virksomhed"], vid)
	if s, _ := r.VirksomhedLuk(ctx, vid, true); m(s["virksomhed"])["status"] != "lukket" {
		t.Fatal(s)
	}
	lig(t, sidste(t).Krop, map[string]any{"handling": "virksomhed_luk", "id": vid, "tilladelse_ophoert": true})
}

func Test12HttpsOgNoegle(t *testing.T) {
	for _, f := range []func() error{
		func() error { _, e := New("rsh_x", MedAdresse("http://rishah.dk")); return e },
		func() error { _, e := New(" "); return e },
		func() error { _, e := New("rsh x"); return e },
	} {
		if !errors.Is(f(), ErrUgyldigtInput) {
			t.Fatal("blev ikke afvist")
		}
	}
	c := klient(t, "rsh_hemmelig_noegle")
	if strings.Contains(fmt.Sprintf("%v %s %#v %+v", c, c, c, c), "rsh_hemmelig_noegle") {
		t.Fatal("nøglen vises")
	}
}

func Test13ForbindelseOgOmdirigering(t *testing.T) {
	c, _ := New("rsh_x", MedAdresse("http://127.0.0.1:1"), MedTimeout(3*time.Second))
	s, err := c.Test(ctx, "")
	if f := fejl(t, s, err); f.Fejlkode != "forbindelse" || !f.Midlertidig() {
		t.Fatal(f)
	}
	foer := antal(t)
	s, err = klient(t, "rsh_test_omdiriger").Test(ctx, "")
	if f := fejl(t, s, err); f.Fejlkode != "ugyldigt_svar" || f.HTTPStatus != 308 {
		t.Fatal(f)
	}
	lig(t, antal(t), foer+1)
}

func Test14Webhook(t *testing.T) {
	r := klient(t, "rsh_test_gyldig")
	s, err := r.Webhook(ctx, "https://eksempel.dk/rishah")
	if err != nil {
		t.Fatal(err)
	}
	hem := s["hemmelighed"].(string)
	indhold := []byte(`{"haendelse":"modtaget","data":{"id":"x1"},"tid":"2026-12-26T10:00:00+01:00"}`)
	h := hmac.New(sha256.New, []byte(hem))
	h.Write(indhold)
	sig := "sha256=" + hex.EncodeToString(h.Sum(nil))
	if !TjekSignatur(indhold, sig, hem) || TjekSignatur(append(indhold, ' '), sig, hem) ||
		TjekSignatur(indhold, strings.ToUpper(sig), hem) || TjekSignatur(indhold, sig, "forkert") || TjekSignatur(indhold, "", hem) {
		t.Fatal("signaturen tjekkes forkert")
	}
	if s, _ := r.Webhook(ctx, ""); s["webhook"] != nil {
		t.Fatal(s)
	}
}
