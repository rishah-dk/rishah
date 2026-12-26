"""Klient til Rishah — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget system.

    from rishah import Client
    rishah = Client(os.environ["RISHAH_NOEGLE"])
    if rishah.opslag("5798009169556")["kan_modtage"]:
        svar = rishah.send(xml)          # Peppol BIS 3 eller OIOUBL
        print(svar["id"], svar["status"])

Alle kald er POST med JSON til samme adresse og nøglen i «Authorization: Bearer».
Systemer, der sender for mange virksomheder, giver virksomhedens id med i ``virksomhed``.

Nøglen hører hjemme på serveren. Send den aldrig ud til en browser eller en app.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import re
import time
import urllib.error
import urllib.request
from typing import Any, Dict, Iterable, Mapping, Optional, Union
from urllib.parse import urlsplit

__all__ = ["Client", "RishahFejl", "tjek_signatur", "VERSION", "STANDARD_ADRESSE",
           "SVARKODER", "SVARGRUNDE", "OPRET_FELTER"]

VERSION = "1.0.2"
STANDARD_ADRESSE = "https://rishah.dk"
STI = "/platform/api/v1.php"

SVARKODER = ("AB", "IP", "UQ", "CA", "RE", "AP", "PD")
SVARGRUNDE = ("REF", "LEG", "REC", "QUA", "DEL", "PRI", "QTY", "ITM", "PAY", "UNR", "FIN", "OTH")
OPRET_FELTER = ("land", "nummer", "navn", "adresse", "postnr", "by", "email", "telefon", "ean",
                "ekstern_id", "fuldmagt_givet_af")

_MIDLERTIDIG = {"pause", "intern_fejl", "cvr_utilgaengelig", "forbindelse"}
_MAKS_BILAG = 20
_MAKS_BILAG_BYTES = 5 * 1024 * 1024
_MAKS_BILAG_I_ALT = 10 * 1024 * 1024
_TID = re.compile(r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?(Z|[+-]\d\d:\d\d)$")

Svar = Dict[str, Any]


class RishahFejl(Exception):
    """Kastes, når et kald ikke lykkes. Læs den faste kode i ``fejlkode``.

    Fra Rishah fx: mangler_noegle, ugyldig_noegle, tilbagekaldt, pause, konto_laast, ingen_api_adgang,
    ugyldig_fil, dublet, kan_ikke_sende, kan_ikke_levere, ikke_fundet, udloebet, ukendt_virksomhed,
    ingen_partneradgang, intern_fejl – alle står i API-vejledningen.
    Fra klienten: forbindelse, ugyldigt_svar.
    """

    def __init__(self, fejlkode: str, besked: str, http_status: int = 0,
                 retry_after: Optional[int] = None, data: Optional[Dict[str, Any]] = None):
        super().__init__(besked)
        self.fejlkode = fejlkode
        self.besked = besked
        self.http_status = http_status
        self.retry_after = retry_after
        #: Hele fejlsvaret fra Rishah, fx med «id» ved en dublet.
        self.data = data or {}

    @property
    def er_midlertidig(self) -> bool:
        """Kan det betale sig at prøve igen om lidt?"""
        return self.fejlkode in _MIDLERTIDIG


class Client:
    """Klient til Rishah.

    :param noegle: API-nøglen (rsh_…) fra Indstillinger → API på rishah.dk.
    :param adresse: Kun til prøver: en anden adresse end https://rishah.dk.
    :param sekunder: Hvor længe der højst ventes på et svar. Standard 60.
    :param forsoeg_ved_429: Så mange gange prøves et kald igen, når Rishah beder om at vente
        højst 5 sekunder (429). 0 slår det fra.
    """

    def __init__(self, noegle: str, adresse: str = STANDARD_ADRESSE, sekunder: float = 60,
                 forsoeg_ved_429: int = 1):
        if not isinstance(noegle, str) or not noegle.strip() or re.search(r"\s", noegle):
            raise ValueError("API-nøglen er tom eller indeholder mellemrum.")
        u = urlsplit(adresse)
        lokal = (u.hostname or "") in ("127.0.0.1", "localhost", "::1")
        if u.scheme != "https" and not (u.scheme == "http" and lokal):
            # Nøglen sendes aldrig ukrypteret ud over nettet.
            raise ValueError("Adressen skal begynde med https://.")
        self.__noegle = noegle
        self.adresse = adresse.rstrip("/")
        self.sekunder = sekunder
        self.forsoeg_ved_429 = forsoeg_ved_429

    def __repr__(self) -> str:  # nøglen vises aldrig
        return f"rishah.Client(adresse={self.adresse!r})"

    # ------------------------------------------------------------------ kaldene

    def test(self, virksomhed: Optional[str] = None) -> Svar:
        """Prøv nøglen. Svarer med kontoens navn, nummer og pakke."""
        return self.kald("test", {}, virksomhed)

    def opslag(self, nummer: str, land: str = "DK", virksomhed: Optional[str] = None) -> Svar:
        """Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel?

        Nummeret er et CVR-, EAN-, moms- eller organisationsnummer.
        """
        n = str(nummer if nummer is not None else "").strip()
        if not n or len(n) > 50:
            raise ValueError("Modtagerens nummer skal være 1–50 tegn.")
        return self.kald("opslag", {"land": _land(land), "nummer": n}, virksomhed)

    def send(self, xml: str, bilag: Iterable[Mapping[str, Any]] = (), virksomhed: Optional[str] = None) -> Svar:
        """Send en faktura eller kreditnota (Peppol BIS 3 eller OIOUBL).

        ``bilag`` er fx ``[{"filnavn": "faktura.pdf", "indhold": open("faktura.pdf", "rb").read()}]`` –
        højst 20 filer, 5 MB pr. fil og 10 MB i alt. De lægges ind i e-fakturaen før afsendelse.
        """
        if not isinstance(xml, str) or not xml.lstrip("\ufeff \t\r\n").startswith("<"):
            raise ValueError("E-fakturaen skal være XML (Peppol BIS 3 eller OIOUBL).")
        felter: Dict[str, Any] = {"xml": xml}
        liste = list(bilag)
        if liste:
            felter["bilag"] = _bilag(liste)
        return self.kald("send", felter, virksomhed)

    def status(self, id: str, virksomhed: Optional[str] = None) -> Svar:
        """Status for en sendt faktura."""
        return self.kald("status", {"id": _id(id)}, virksomhed)

    def hent(self, id: str, format: Optional[str] = None, virksomhed: Optional[str] = None) -> Svar:
        """En sendt faktura med filen og en PDF. ``format``: «original», «peppol» eller «oioubl»."""
        return self.kald("hent", {"id": _id(id), **_format(format)}, virksomhed)

    def sendte(self, max: int = 50, siden: Optional[str] = None, virksomhed: Optional[str] = None) -> Svar:
        """Sendte fakturaer, nyeste først. ``siden`` (fx «2026-12-01T00:00:00+01:00») giver kun de nye."""
        return self.kald("sendte", {**_max(max, 200), **_siden(siden)}, virksomhed)

    def modtagne(self, max: int = 50, siden: Optional[str] = None, virksomhed: Optional[str] = None) -> Svar:
        """Modtagne fakturaer, nyeste først."""
        return self.kald("modtagne", {**_max(max, 200), **_siden(siden)}, virksomhed)

    def modtaget(self, id: str, format: Optional[str] = None, virksomhed: Optional[str] = None) -> Svar:
        """Én modtaget faktura med filen og en PDF."""
        return self.kald("modtaget", {"id": _id(id), **_format(format)}, virksomhed)

    def svar(self, id: str, kode: str, grund: Optional[str] = None, tekst: Optional[str] = None,
             virksomhed: Optional[str] = None) -> Svar:
        """Svar leverandøren på en modtaget faktura.

        Kode: AB modtaget, IP under behandling, UQ spørgsmål, CA godkendt med forbehold, RE afvist,
        AP godkendt, PD betalt. Grund fx «PRI» (pris) eller «QTY» (antal).
        """
        k = str(kode or "").strip().upper()
        if k not in SVARKODER:
            raise ValueError("Koden skal være en af " + ", ".join(SVARKODER) + ".")
        felter: Dict[str, Any] = {"id": _id(id), "kode": k}
        if grund is not None:
            g = str(grund).strip().upper()
            if g not in SVARGRUNDE:
                raise ValueError("Grunden skal være en af " + ", ".join(SVARGRUNDE) + ".")
            felter["grund"] = g
        if tekst is not None:
            if len(tekst) > 1000:
                raise ValueError("Teksten må højst være 1000 tegn.")
            felter["tekst"] = tekst
        return self.kald("svar", felter, virksomhed)

    def virksomhed_opret(self, **felter: Union[str, Iterable[str]]) -> Svar:
        """Opret en virksomhed, I sender og modtager for (Enterprise med partneraftalen godkendt).

        Fx ``virksomhed_opret(land="DK", nummer="12345678", ekstern_id="kunde-17")``. Svaret har
        id'et i ``["virksomhed"]["id"]`` – giv det med i ``virksomhed`` på de andre kald.
        """
        for navn in felter:
            if navn not in OPRET_FELTER:
                raise ValueError("Ukendt felt: " + navn)
        if not str(felter.get("nummer", "")).strip():
            raise ValueError("Virksomhedens nummer mangler.")
        land = _land(str(felter.get("land", "")))
        if land not in ("DK", "SE", "NO", "DE", "BE", "CH"):
            raise ValueError("Landet skal være DK, SE, NO, DE, BE eller CH.")
        ud: Dict[str, Any] = {k: (list(v) if not isinstance(v, str) else v) for k, v in felter.items()}
        ud["land"] = land
        return self.kald("virksomhed_opret", ud)

    def virksomheder(self, max: int = 100, fra: int = 0) -> Svar:
        """Jeres virksomheder, nyeste først."""
        if not isinstance(fra, int) or isinstance(fra, bool) or fra < 0:
            raise ValueError("«fra» skal være et helt tal, 0 eller større.")
        return self.kald("virksomheder", {**_max(max, 500), "fra": fra})

    def virksomhed(self, id: str) -> Svar:
        """Én af jeres virksomheder."""
        return self.kald("virksomhed", {"id": _id(id)})

    def virksomhed_luk(self, id: str, tilladelse_ophoert: bool = False) -> Svar:
        """Luk en virksomhed 30 dage efter udgangen af måneden – eller straks, når tilladelsen er ophørt."""
        return self.kald("virksomhed_luk", {"id": _id(id), **({"tilladelse_ophoert": True} if tilladelse_ophoert else {})})

    def webhook(self, url: str) -> Svar:
        """Adressen, Rishah giver besked til. Svaret har «hemmelighed» til tjek_signatur. "" slår det fra."""
        u = str(url or "").strip()
        if u and not u.lower().startswith("https://"):
            raise ValueError("Webhook-adressen skal begynde med https://.")
        return self.kald("webhook", {"url": u})

    def kald(self, handling: str, felter: Optional[Mapping[str, Any]] = None, virksomhed: Optional[str] = None) -> Svar:
        """Ethvert andet kald i API-vejledningen, fx ``kald("send_dokument", {"xml": xml})``."""
        if not isinstance(handling, str) or not re.fullmatch(r"[a-z_]{2,40}", handling):
            raise ValueError("Ukendt handling: " + str(handling))
        felter = dict(felter or {})
        if "handling" in felter or "virksomhed" in felter:
            raise ValueError("«handling» og «virksomhed» gives som egne argumenter.")
        krop: Dict[str, Any] = {"handling": handling}
        if virksomhed is not None:
            krop["virksomhed"] = _id(virksomhed, "Virksomhedens id")
        krop.update(felter)
        return self._post(krop)

    # ------------------------------------------------------------------ selve kaldet

    def _post(self, krop: Dict[str, Any]) -> Svar:
        req = urllib.request.Request(self.adresse + STI, method="POST",
                                     data=json.dumps(krop, ensure_ascii=False).encode("utf-8"), headers={
            "Authorization": "Bearer " + self.__noegle,
            "Content-Type": "application/json; charset=utf-8",
            "Accept": "application/json",
            "User-Agent": "rishah-python/" + VERSION,
        })
        opener = urllib.request.build_opener(_IngenOmdirigering)

        forsoeg = 0
        while True:
            try:
                with opener.open(req, timeout=self.sekunder) as r:
                    status, raa, ra = r.status, r.read(), r.headers.get("Retry-After")
            except urllib.error.HTTPError as e:
                status, raa, ra = e.code, e.read(), e.headers.get("Retry-After")
            except (urllib.error.URLError, OSError) as e:
                raise RishahFejl("forbindelse", "Rishah kunne ikke nås: " + str(getattr(e, "reason", e))) from None

            try:
                data = json.loads(raa.decode("utf-8"))
            except (ValueError, UnicodeDecodeError):
                data = None
            vent = int(ra) if ra and ra.isdigit() else (
                data["sekunder"] if isinstance(data, dict) and type(data.get("sekunder")) is int else None)
            if status == 429 and forsoeg < self.forsoeg_ved_429 and vent is not None and vent <= 5:
                forsoeg += 1
                time.sleep(max(1, vent))
                continue
            break

        if 200 <= status < 300:
            if not isinstance(data, dict) or data.get("ok") is not True:
                raise RishahFejl("ugyldigt_svar", "Svaret fra Rishah kunne ikke læses.", status)
            return data

        d = data if isinstance(data, dict) else {}
        raise RishahFejl(
            d["fejl"] if isinstance(d.get("fejl"), str) else "ugyldigt_svar",
            d["besked"] if isinstance(d.get("besked"), str) else f"Rishah svarede {status}.",
            status,
            (vent if vent is not None else 1) if status == 429 else None,
            d,
        )


def tjek_signatur(indhold: Union[bytes, str], signatur: str, hemmelighed: str) -> bool:
    """Tjek signaturen på en besked til jeres webhook.

    Headeren «X-Rishah-Signatur: sha256=<hex>» er HMAC-SHA256 af hele indholdet med hemmeligheden.
    Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen.
    """
    m = re.fullmatch(r"sha256=([0-9a-f]{64})", (signatur or "").strip())
    if not m or not hemmelighed:
        return False
    data = indhold.encode("utf-8") if isinstance(indhold, str) else bytes(indhold)
    mac = hmac.new(hemmelighed.encode("utf-8"), data, hashlib.sha256).hexdigest()
    return hmac.compare_digest(mac, m.group(1))


class _IngenOmdirigering(urllib.request.HTTPRedirectHandler):
    """Følg aldrig en omdirigering: nøglen må ikke sendes videre til en anden adresse."""

    def redirect_request(self, *a, **k):
        return None


# ---------------------------------------------------------------------- kontrol før kaldet

def _id(id: str, navn: str = "Id") -> str:
    v = str(id if id is not None else "").strip()
    if not v or len(v) > 200 or re.search(r"\s", v):
        raise ValueError(navn + " skal være 1–200 tegn uden mellemrum.")
    return v


def _land(land: str) -> str:
    v = str(land or "").strip().upper()
    if not re.fullmatch(r"[A-Z]{2}", v):
        raise ValueError("Landet skal være to bogstaver, fx «DK».")
    return v


def _format(format: Optional[str]) -> Dict[str, str]:
    if format is None:
        return {}
    if format not in ("original", "peppol", "oioubl"):
        raise ValueError("Formatet skal være «original», «peppol» eller «oioubl».")
    return {"format": format}


def _max(max: int, hoejst: int) -> Dict[str, int]:
    if not isinstance(max, int) or isinstance(max, bool) or not 1 <= max <= hoejst:
        raise ValueError(f"«max» skal være mellem 1 og {hoejst}.")
    return {"max": max}


def _siden(siden: Optional[str]) -> Dict[str, str]:
    if siden is None:
        return {}
    if not isinstance(siden, str) or not _TID.match(siden):
        raise ValueError("«siden» skal være et tidspunkt som 2026-12-01T00:00:00+01:00.")
    return {"siden": siden}


def _bilag(bilag: list) -> list:
    if len(bilag) > _MAKS_BILAG:
        raise ValueError(f"Højst {_MAKS_BILAG} bilag.")
    ud, i_alt = [], 0
    for b in bilag:
        navn = str(b.get("filnavn", "") if isinstance(b, Mapping) else "").strip()
        indhold = b.get("indhold") if isinstance(b, Mapping) else None
        if not navn or not isinstance(indhold, (bytes, bytearray)) or not indhold:
            raise ValueError("Hvert bilag skal have «filnavn» og «indhold» (bytes).")
        if len(indhold) > _MAKS_BILAG_BYTES:
            raise ValueError(f"Bilaget «{navn}» er større end 5 MB.")
        i_alt += len(indhold)
        ud.append({"filnavn": navn, "fil_base64": base64.b64encode(bytes(indhold)).decode("ascii")})
    if i_alt > _MAKS_BILAG_I_ALT:
        raise ValueError("Bilagene fylder mere end 10 MB i alt.")
    return ud
