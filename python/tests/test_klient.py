"""De 14 prøver mod den falske Rishah (proeve/server.py på port 8091)."""
import base64
import hashlib
import hmac
import json
import unittest
import urllib.request

from rishah import Client, RishahFejl, tjek_signatur

ADR = "http://127.0.0.1:8091"


def hent(sti):
    return json.load(urllib.request.urlopen(ADR + sti))


def sidste():
    return hent("/_sidste")


def antal():
    return hent("/_antal")["antal"]


class Proever(unittest.TestCase):
    r = Client("rsh_test_gyldig", ADR)

    def fejl(self, f):
        with self.assertRaises(RishahFejl) as c:
            f()
        return c.exception

    def test_01_noeglen_virker(self):
        self.assertEqual(self.r.test()["virksomhed"], "Rishah ApS")
        s = sidste()
        self.assertEqual(s["sti"], "/platform/api/v1.php")
        self.assertEqual(s["krop"], {"handling": "test"})
        self.assertTrue(s["agent"].startswith("rishah-python/"))
        self.assertTrue(s["type"].startswith("application/json"))
        self.assertEqual(s["accept"], "application/json")

    def test_02_opslag(self):
        self.assertIs(self.r.opslag(" 5798009169556 ", "dk")["kan_modtage"], True)
        self.assertEqual(sidste()["krop"], {"handling": "opslag", "land": "DK", "nummer": "5798009169556"})
        self.assertIs(self.r.opslag("12345678")["kan_modtage"], False)

    def test_03_send_med_bilag(self):
        s = self.r.send("<Invoice><cbc:ID>1001</cbc:ID></Invoice>", [{"filnavn": "faktura.pdf", "indhold": b"%PDF-1.7 x"}])
        self.assertEqual(s["id"], "s_1001")
        self.assertEqual(sidste()["krop"]["bilag"], [{"filnavn": "faktura.pdf", "fil_base64": base64.b64encode(b"%PDF-1.7 x").decode()}])

    def test_04_ulovligt_sendes_aldrig(self):
        foer = antal()
        for f in (
            lambda: self.r.send("ikke xml"),
            lambda: self.r.send("<Invoice/>", [{"filnavn": "a.pdf", "indhold": b"x"}] * 21),
            lambda: self.r.send("<Invoice/>", [{"filnavn": "", "indhold": b"x"}]),
            lambda: self.r.svar("x1", "NEJ"),
            lambda: self.r.svar("x1", "RE", "XYZ"),
            lambda: self.r.sendte(0),
            lambda: self.r.sendte(10, "1. december"),
            lambda: self.r.opslag(""),
            lambda: self.r.opslag("123", "Danmark"),
            lambda: self.r.virksomhed_opret(land="DK", nummer="1", farve="blå"),
            lambda: self.r.virksomhed_opret(land="FR", nummer="1"),
            lambda: self.r.webhook("http://eksempel.dk/hook"),
            lambda: self.r.status("a b"),
            lambda: self.r.kald("Send!"),
        ):
            with self.assertRaises(ValueError):
                f()
        self.assertEqual(antal(), foer)

    def test_05_forkert_noegle(self):
        e = self.fejl(lambda: Client("rsh_forkert_hemmelig", ADR).test())
        self.assertEqual((e.fejlkode, e.http_status, e.er_midlertidig), ("ugyldig_noegle", 401, False))
        self.assertNotIn("rsh_forkert_hemmelig", str(e) + repr(e))

    def test_06_ingen_api_adgang(self):
        e = self.fejl(lambda: Client("rsh_test_ingenapi", ADR).test())
        self.assertEqual((e.fejlkode, e.http_status), ("ingen_api_adgang", 403))

    def test_07_429_venter_og_proever_igen(self):
        hent("/_nulstil")
        foer = antal()
        self.assertIs(Client("rsh_test_travl", ADR).test()["ok"], True)
        self.assertEqual(antal(), foer + 2)

    def test_08_429_uden_genforsoeg(self):
        hent("/_nulstil")
        e = self.fejl(lambda: Client("rsh_test_travl", ADR, forsoeg_ved_429=0).test())
        self.assertEqual((e.fejlkode, e.retry_after, e.er_midlertidig), ("pause", 1, True))

    def test_09_dublet(self):
        e = self.fejl(lambda: self.r.send("<Invoice><cbc:ID>DUBLET</cbc:ID></Invoice>"))
        self.assertEqual((e.fejlkode, e.http_status, e.data.get("id")), ("dublet", 409, "x1"))

    def test_10_status_hent_modtagne_svar(self):
        self.assertEqual(self.r.status("x1")["status"], "leveret")
        self.assertEqual(self.r.hent("x1", "oioubl")["xml"], "<Invoice/>")
        self.assertEqual(sidste()["krop"], {"handling": "hent", "id": "x1", "format": "oioubl"})
        self.assertEqual(len(self.r.modtagne(10, "2026-12-01T00:00:00+01:00")["modtagne"]), 1)
        self.assertEqual(sidste()["krop"], {"handling": "modtagne", "max": 10, "siden": "2026-12-01T00:00:00+01:00"})
        self.assertEqual(self.r.svar("x1", "ap")["status"], "AP")
        self.assertEqual(self.r.modtaget("x1")["afsender"], "Leverandør ApS")
        self.assertEqual(len(self.r.sendte()["sendte"]), 1)
        e = self.fejl(lambda: self.r.status("findes-ikke"))
        self.assertEqual((e.fejlkode, e.http_status), ("ikke_fundet", 404))
        e = self.fejl(lambda: self.r.test("boom"))
        self.assertEqual((e.fejlkode, e.http_status, e.er_midlertidig), ("intern_fejl", 500, True))

    def test_11_virksomheder(self):
        v = self.r.virksomhed_opret(land="dk", nummer="12345678", ekstern_id="kunde-17")
        self.assertEqual(sidste()["krop"], {"handling": "virksomhed_opret", "land": "DK", "nummer": "12345678", "ekstern_id": "kunde-17"})
        vid = v["virksomhed"]["id"]
        self.assertEqual(self.r.virksomheder(10, 0)["i_alt"], 1)
        self.assertEqual(self.r.virksomhed(vid)["virksomhed"]["status"], "aktiv")
        self.r.send("<Invoice><cbc:ID>2002</cbc:ID></Invoice>", virksomhed=vid)
        self.assertEqual(sidste()["krop"]["virksomhed"], vid)
        self.assertEqual(self.r.virksomhed_luk(vid, True)["virksomhed"]["status"], "lukket")
        self.assertEqual(sidste()["krop"], {"handling": "virksomhed_luk", "id": vid, "tilladelse_ophoert": True})

    def test_12_https_og_noegle(self):
        for f in (lambda: Client("rsh_x", "http://rishah.dk"), lambda: Client(" "), lambda: Client("rsh x")):
            with self.assertRaises(ValueError):
                f()
        self.assertNotIn("rsh_hemmelig_noegle", repr(Client("rsh_hemmelig_noegle", ADR)))
        self.assertNotIn("rsh_hemmelig_noegle", str(Client("rsh_hemmelig_noegle", ADR)))

    def test_13_forbindelse_og_omdirigering(self):
        e = self.fejl(lambda: Client("rsh_x", "http://127.0.0.1:1", sekunder=3).test())
        self.assertEqual((e.fejlkode, e.er_midlertidig), ("forbindelse", True))
        foer = antal()
        e = self.fejl(lambda: Client("rsh_test_omdiriger", ADR).test())
        self.assertEqual((e.fejlkode, e.http_status), ("ugyldigt_svar", 308))
        self.assertEqual(antal(), foer + 1)

    def test_14_webhook(self):
        hem = self.r.webhook("https://eksempel.dk/rishah")["hemmelighed"]
        indhold = '{"haendelse":"modtaget","data":{"id":"x1"},"tid":"2026-12-26T10:00:00+01:00"}'
        sig = "sha256=" + hmac.new(hem.encode(), indhold.encode(), hashlib.sha256).hexdigest()
        self.assertTrue(tjek_signatur(indhold, sig, hem))
        self.assertTrue(tjek_signatur(indhold.encode(), sig, hem))
        self.assertFalse(tjek_signatur(indhold + " ", sig, hem))
        self.assertFalse(tjek_signatur(indhold, sig.upper(), hem))
        self.assertFalse(tjek_signatur(indhold, sig, "forkert"))
        self.assertFalse(tjek_signatur(indhold, "", hem))
        self.assertIsNone(self.r.webhook("")["webhook"])


if __name__ == "__main__":
    unittest.main()
