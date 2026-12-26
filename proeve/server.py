"""Falsk Rishah til proeverne af klientpakkerne.

Folger API-vejledningen paa rishah.dk: alle kald er POST med JSON til
/platform/api/v1.php, «handling» siger hvad der skal goeres, og fejl kommer som
{"ok": false, "fejl": ..., "besked": ...}. Ved 429 («pause») staar ventetiden i
feltet «sekunder» i svaret.

Noegler:
  rsh_test_gyldig      virker
  rsh_test_ingenapi    403 ingen_api_adgang
  rsh_test_travl       hvert andet kald giver 429 pause (sekunder 1), det naeste virker
  rsh_test_omdiriger   308 til en anden adresse (klienten maa ikke foelge den)
Alt andet giver 401 ugyldig_noegle. Ingen noegle giver 401 mangler_noegle.

Saerlige vaerdier:
  send med <cbc:ID>DUBLET</cbc:ID>   409 dublet med «id»
  status/hent/modtaget med id «x1»   findes, alt andet 404 ikke_fundet
  test med virksomhed «boom»         500 intern_fejl
  opslag med nummer «12345678»       kan_modtage false

GET /_sidste giver den sidste forespoergsel (metode, sti, headere og JSON-krop),
saa proeverne kan se, hvad klienten sendte. GET /_antal giver antal kald i alt. GET /_nulstil
starter rsh_test_travl forfra, saa det naeste kald giver 429. De tre virker uden noegle og taeller ikke med.
"""
import json
import re
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

STI = "/platform/api/v1.php"
tilstand = {"sidste": None, "antal": 0, "travl": 0}

SENDT = {"id": "x1", "type": "faktura", "nummer": "1001", "modtager": "Region Eksempel", "beloeb": "1250.00",
         "valuta": "DKK", "status": "leveret", "sendt": "2026-12-26T10:00:00+01:00", "gensendt": [],
         "kilde": "api", "sendt_som": "peppol"}
MODTAGET = {"id": "x1", "type": "faktura", "nummer": "A-77", "afsender": "Leverandør ApS", "dato": "2026-12-20",
            "beloeb": "500.00", "valuta": "DKK", "modtaget": "2026-12-20T09:00:00+01:00", "kilde": "netvaerk",
            "format": "peppol", "svar": []}
VIRKSOMHED = {"id": "v_abc123", "navn": "Kunde ApS", "land": "DK", "nummer": "12345678", "status": "aktiv"}


def gln_ok(n):
    if not re.fullmatch(r"\d{13}", n):
        return False
    s = sum(int(c) * (3 if i % 2 else 1) for i, c in enumerate(n[:12]))
    return (10 - s % 10) % 10 == int(n[12])


def send_json(h, status, data, ekstra=None):
    krop = json.dumps(data, ensure_ascii=False).encode()
    h.send_response(status)
    h.send_header("Content-Type", "application/json; charset=utf-8")
    h.send_header("Connection", "close")
    for k, v in (ekstra or {}).items():
        h.send_header(k, v)
    h.send_header("Content-Length", str(len(krop)))
    h.end_headers()
    h.wfile.write(krop)


def fejl(h, status, kode, besked, mere=None, ekstra=None):
    send_json(h, status, {"ok": False, "fejl": kode, "besked": besked, **(mere or {})}, ekstra)


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        if self.path == "/_sidste":
            return send_json(self, 200, tilstand["sidste"])
        if self.path == "/_antal":
            return send_json(self, 200, {"antal": tilstand["antal"]})
        if self.path == "/_nulstil":
            tilstand["travl"] = 0
            return send_json(self, 200, {"ok": True})
        tilstand["antal"] += 1
        fejl(self, 405, "kun_post", "API'et tager kun imod POST.", ekstra={"Allow": "POST"})

    def do_POST(self):
        raa = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        tilstand["antal"] += 1
        try:
            krop = json.loads(raa.decode("utf-8"))
        except Exception:
            krop = None
        tilstand["sidste"] = {"metode": "POST", "sti": self.path, "krop": krop,
                              "agent": self.headers.get("User-Agent"),
                              "type": self.headers.get("Content-Type"), "accept": self.headers.get("Accept")}
        if self.path != STI:
            return fejl(self, 404, "ikke_fundet", "Ukendt sti.")
        m = re.fullmatch(r"Bearer\s+(\S+)", self.headers.get("Authorization", "").strip(), re.I)
        if not m:
            return fejl(self, 401, "mangler_noegle", "Send API-nøglen i headeren «Authorization: Bearer rsh_…».")
        noegle = m.group(1)
        if noegle == "rsh_test_omdiriger":
            self.send_response(308)
            self.send_header("Location", "http://127.0.0.1:1/platform/api/v1.php")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if noegle == "rsh_test_travl":
            tilstand["travl"] += 1
            if tilstand["travl"] % 2 == 1:
                return fejl(self, 429, "pause", "Nøglen er sat på pause. Prøv igen om 1 sekunder.", {"sekunder": 1})
        elif noegle == "rsh_test_ingenapi":
            return fejl(self, 403, "ingen_api_adgang", "API'et følger med pakkerne 20, 100 og 250 og med Enterprise.")
        elif noegle != "rsh_test_gyldig":
            return fejl(self, 401, "ugyldig_noegle", "Nøglen er ukendt.")
        if not isinstance(krop, dict):
            return fejl(self, 400, "ugyldig_json", "Forespørgslen skal være JSON, fx {\"handling\":\"test\"}.")
        return self.handling(krop)

    def handling(self, k):
        h = k.get("handling", "")
        v = k.get("virksomhed", "")
        if h == "test":
            if v == "boom":
                return fejl(self, 500, "intern_fejl", "Der skete en fejl hos os. Prøv igen om lidt.")
            return send_json(self, 200, {"ok": True, "virksomhed": "Rishah ApS", "nummer": "36455071",
                                         **({"virksomhed_id": v} if v else {}), "pakke": "enterprise",
                                         "lokal_version": False})
        if h == "opslag":
            nr = str(k.get("nummer", "")).strip()
            if not nr:
                return fejl(self, 400, "mangler_nummer", "Send modtagerens nummer i «nummer».")
            cifre = re.sub(r"\D", "", nr)
            if k.get("land", "DK") == "DK" and len(cifre) == 13 and not gln_ok(cifre):
                return fejl(self, 422, "ugyldigt_nummer", "EAN-nummeret ser forkert ud – tjek de 13 cifre.")
            if cifre == "12345678":
                return send_json(self, 200, {"ok": True, "kan_modtage": False, "peppol": False, "nemhandel": False,
                                             "sendes_som": None, "adresse": None,
                                             "besked": "Modtageren kan ikke modtage e-fakturaer."})
            return send_json(self, 200, {"ok": True, "kan_modtage": True, "peppol": True, "nemhandel": True,
                                         "sendes_som": "peppol", "adresse": "0088:" + cifre,
                                         "besked": "Modtageren kan modtage e-fakturaer i Peppol."})
        if h == "send":
            xml = k.get("xml", "")
            if not xml.strip():
                return fejl(self, 400, "mangler_fil", "Send e-fakturaen i feltet «xml» eller «xml_base64».")
            nr = (re.search(r"<cbc:ID>([^<]+)</cbc:ID>", xml) or [None, "1001"])[1]
            if nr == "DUBLET":
                return fejl(self, 409, "dublet", "Fakturanummeret er allerede sendt.", {"id": "x1"})
            return send_json(self, 201, {"ok": True, "id": "s_" + nr, "type": "faktura", "nummer": nr,
                                         "status": "leveret", "modtaget_som": "peppol", "sendt_som": "peppol",
                                         "lokal_version": False})
        if h in ("status", "hent"):
            if k.get("id") != "x1":
                return fejl(self, 404, "ikke_fundet", "Der er ingen sendt faktura med det id på jeres konto.")
            ud = {"ok": True, **SENDT}
            if h == "hent":
                ud.update({"xml": "<Invoice/>", "xml_format": "peppol", "pdf_base64": "JVBERi0=", "betaling": None})
            return send_json(self, 200, ud)
        if h == "sendte":
            return send_json(self, 200, {"ok": True, "antal": 1, "sendte": [SENDT]})
        if h == "modtagne":
            return send_json(self, 200, {"ok": True, "antal": 1, "modtagne": [MODTAGET]})
        if h == "modtaget":
            if k.get("id") != "x1":
                return fejl(self, 404, "ikke_fundet", "Der er ingen modtaget faktura med det id på jeres konto.")
            return send_json(self, 200, {"ok": True, **MODTAGET, "xml": "<Invoice/>", "xml_format": "peppol",
                                         "pdf_base64": "JVBERi0=", "betaling": None})
        if h == "svar":
            if k.get("kode") not in ("AB", "IP", "UQ", "CA", "RE", "AP", "PD"):
                return fejl(self, 422, "kan_ikke_svare", "Ukendt kode.")
            return send_json(self, 200, {"ok": True, "status": k["kode"], "lokal_version": False})
        if h == "virksomhed_opret":
            return send_json(self, 201, {"ok": True, "findes": False,
                                         "virksomhed": {**VIRKSOMHED, "nummer": k.get("nummer", "")},
                                         "lokal_version": False})
        if h == "virksomheder":
            return send_json(self, 200, {"ok": True, "i_alt": 1, "fra": k.get("fra", 0), "virksomheder": [VIRKSOMHED]})
        if h in ("virksomhed", "virksomhed_luk"):
            if k.get("id") != VIRKSOMHED["id"]:
                return fejl(self, 404, "ukendt_virksomhed", "Der er ingen virksomhed med det id, som I har adgang til.")
            return send_json(self, 200, {"ok": True, "virksomhed": {**VIRKSOMHED, **({"status": "lukket"} if h == "virksomhed_luk" else {})}})
        if h == "webhook":
            url = k.get("url", "")
            if url == "":
                return send_json(self, 200, {"ok": True, "webhook": None})
            if not url.startswith("https://"):
                return fejl(self, 400, "ugyldig_url", "Adressen skal starte med https://.")
            return send_json(self, 200, {"ok": True, "webhook": url, "hemmelighed": "hemmelig123"})
        return fejl(self, 400, "ukendt_handling", "Ukendt handling.")


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8091
    ThreadingHTTPServer(("127.0.0.1", port), H).serve_forever()
