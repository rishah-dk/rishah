/**
 * Klient til Rishah — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget system.
 *
 *   import { Rishah } from 'rishah';
 *   const rishah = new Rishah({ noegle: process.env.RISHAH_NOEGLE! });
 *   const o = await rishah.opslag('5798009169556');
 *   if (o.kan_modtage) {
 *     const s = await rishah.send(xml);   // Peppol BIS 3 eller OIOUBL
 *     console.log(s.id, s.status);
 *   }
 *
 * Alle kald er POST med JSON til samme adresse og nøglen i «Authorization: Bearer».
 * Systemer, der sender for mange virksomheder, giver virksomhedens id med i `virksomhed`.
 *
 * Nøglen hører hjemme på serveren. Send den aldrig ud til en browser eller en app.
 */

export const VERSION = '1.0.0';
export const STANDARD_ADRESSE = 'https://rishah.dk';
export const STI = '/platform/api/v1.php';

/** Koderne til svar på en modtaget faktura (Peppol Invoice Response). */
export const SVARKODER = ['AB', 'IP', 'UQ', 'CA', 'RE', 'AP', 'PD'] as const;
/** Grundene, der kan gives med et svar. */
export const SVARGRUNDE = ['REF', 'LEG', 'REC', 'QUA', 'DEL', 'PRI', 'QTY', 'ITM', 'PAY', 'UNR', 'FIN', 'OTH'] as const;
/** Felterne, en virksomhed kan oprettes med. */
export const OPRET_FELTER = ['land', 'nummer', 'navn', 'adresse', 'postnr', 'by', 'email', 'telefon', 'ean', 'ekstern_id', 'fuldmagt_givet_af'] as const;

const MAKS_BILAG = 20;
const MAKS_BILAG_BYTES = 5 * 1024 * 1024;
const MAKS_BILAG_I_ALT = 10 * 1024 * 1024;

/** Et svar fra Rishah, som det kom. Har altid `ok: true`. */
export type Svar = Record<string, any> & { ok: true };

export type Format = 'original' | 'peppol' | 'oioubl';

export interface Bilag {
  filnavn: string;
  /** Filens indhold, fx fra fs.readFileSync eller await fil.arrayBuffer(). */
  indhold: Uint8Array | ArrayBuffer;
}

export interface Indstillinger {
  /** API-nøglen (rsh_…) fra Indstillinger → API på rishah.dk. */
  noegle: string;
  /** Kun til prøver: en anden adresse end https://rishah.dk. */
  adresse?: string;
  /** Hvor længe der højst ventes på et svar. Standard 60. */
  sekunder?: number;
  /** Så mange gange prøves et kald igen, når Rishah beder om at vente højst 5 sekunder (429). Standard 1. 0 slår det fra. */
  forsoegVed429?: number;
}

/**
 * Kastes, når et kald ikke lykkes. Læs den faste kode i `fejlkode`.
 *
 * Fra Rishah fx: mangler_noegle, ugyldig_noegle, tilbagekaldt, pause, konto_laast, ingen_api_adgang,
 * ugyldig_fil, dublet, kan_ikke_sende, kan_ikke_levere, ikke_fundet, udloebet, ukendt_virksomhed,
 * ingen_partneradgang, intern_fejl – alle står i API-vejledningen.
 * Fra klienten: forbindelse, ugyldigt_svar.
 */
export class RishahFejl extends Error {
  readonly fejlkode: string;
  readonly httpStatus: number;
  readonly retryAfter: number | null;
  /** Hele fejlsvaret fra Rishah, fx med `id` ved en dublet. */
  readonly data: Record<string, unknown>;

  constructor(fejlkode: string, besked: string, httpStatus = 0, retryAfter: number | null = null, data: Record<string, unknown> = {}) {
    super(besked);
    this.name = 'RishahFejl';
    this.fejlkode = fejlkode;
    this.httpStatus = httpStatus;
    this.retryAfter = retryAfter;
    this.data = data;
  }

  /** Kan det betale sig at prøve igen om lidt? */
  get erMidlertidig(): boolean {
    return ['pause', 'intern_fejl', 'cvr_utilgaengelig', 'forbindelse'].includes(this.fejlkode);
  }
}

export class Rishah {
  readonly #noegle: string;
  readonly adresse: string;
  readonly sekunder: number;
  readonly forsoegVed429: number;

  constructor(ind: Indstillinger) {
    const { noegle, adresse = STANDARD_ADRESSE, sekunder = 60, forsoegVed429 = 1 } = ind ?? ({} as Indstillinger);
    if (typeof noegle !== 'string' || noegle.trim() === '' || /\s/.test(noegle)) {
      throw new TypeError('API-nøglen er tom eller indeholder mellemrum.');
    }
    let u: URL;
    try {
      u = new URL(adresse);
    } catch {
      throw new TypeError('Adressen skal begynde med https://.');
    }
    const lokal = ['127.0.0.1', 'localhost', '[::1]', '::1'].includes(u.hostname);
    if (u.protocol !== 'https:' && !(u.protocol === 'http:' && lokal)) {
      // Nøglen sendes aldrig ukrypteret ud over nettet.
      throw new TypeError('Adressen skal begynde med https://.');
    }
    this.#noegle = noegle;
    this.adresse = adresse.replace(/\/+$/, '');
    this.sekunder = sekunder;
    this.forsoegVed429 = forsoegVed429;
  }

  /** Nøglen vises aldrig. */
  toJSON(): Record<string, unknown> {
    return { adresse: this.adresse, sekunder: this.sekunder, forsoegVed429: this.forsoegVed429 };
  }

  /** Prøv nøglen. Svarer med kontoens navn, nummer og pakke. */
  test(virksomhed?: string): Promise<Svar> {
    return this.kald('test', {}, virksomhed);
  }

  /** Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel? Nummeret er CVR-, EAN-, moms- eller organisationsnummer. */
  opslag(nummer: string, land = 'DK', virksomhed?: string): Promise<Svar> {
    const n = String(nummer ?? '').trim();
    if (n === '' || n.length > 50) throw new TypeError('Modtagerens nummer skal være 1–50 tegn.');
    return this.kald('opslag', { land: tjekLand(land), nummer: n }, virksomhed);
  }

  /** Send en faktura eller kreditnota (Peppol BIS 3 eller OIOUBL). Bilag lægges ind i e-fakturaen: højst 20 filer, 5 MB pr. fil, 10 MB i alt. */
  send(xml: string, bilag: Bilag[] = [], virksomhed?: string): Promise<Svar> {
    if (typeof xml !== 'string' || !xml.replace(/^[\uFEFF\s]+/, '').startsWith('<')) {
      throw new TypeError('E-fakturaen skal være XML (Peppol BIS 3 eller OIOUBL).');
    }
    const felter: Record<string, unknown> = { xml };
    if (bilag.length > 0) felter.bilag = tjekBilag(bilag);
    return this.kald('send', felter, virksomhed);
  }

  /** Status for en sendt faktura. */
  status(id: string, virksomhed?: string): Promise<Svar> {
    return this.kald('status', { id: tjekId(id) }, virksomhed);
  }

  /** En sendt faktura med filen og en PDF. */
  hent(id: string, format?: Format, virksomhed?: string): Promise<Svar> {
    return this.kald('hent', { id: tjekId(id), ...tjekFormat(format) }, virksomhed);
  }

  /** Sendte fakturaer, nyeste først. `siden` (fx «2026-12-01T00:00:00+01:00») giver kun de nye. */
  sendte(max = 50, siden?: string, virksomhed?: string): Promise<Svar> {
    return this.kald('sendte', { ...tjekMax(max, 200), ...tjekSiden(siden) }, virksomhed);
  }

  /** Modtagne fakturaer, nyeste først. */
  modtagne(max = 50, siden?: string, virksomhed?: string): Promise<Svar> {
    return this.kald('modtagne', { ...tjekMax(max, 200), ...tjekSiden(siden) }, virksomhed);
  }

  /** Én modtaget faktura med filen og en PDF. */
  modtaget(id: string, format?: Format, virksomhed?: string): Promise<Svar> {
    return this.kald('modtaget', { id: tjekId(id), ...tjekFormat(format) }, virksomhed);
  }

  /**
   * Svar leverandøren på en modtaget faktura. Kode: AB modtaget, IP under behandling, UQ spørgsmål,
   * CA godkendt med forbehold, RE afvist, AP godkendt, PD betalt.
   */
  svar(id: string, kode: string, valg: { grund?: string; tekst?: string; virksomhed?: string } = {}): Promise<Svar> {
    const k = String(kode ?? '').trim().toUpperCase();
    if (!(SVARKODER as readonly string[]).includes(k)) throw new TypeError('Koden skal være en af ' + SVARKODER.join(', ') + '.');
    const felter: Record<string, unknown> = { id: tjekId(id), kode: k };
    if (valg.grund !== undefined) {
      const g = String(valg.grund).trim().toUpperCase();
      if (!(SVARGRUNDE as readonly string[]).includes(g)) throw new TypeError('Grunden skal være en af ' + SVARGRUNDE.join(', ') + '.');
      felter.grund = g;
    }
    if (valg.tekst !== undefined) {
      if (String(valg.tekst).length > 1000) throw new TypeError('Teksten må højst være 1000 tegn.');
      felter.tekst = String(valg.tekst);
    }
    return this.kald('svar', felter, valg.virksomhed);
  }

  /**
   * Opret en virksomhed, I sender og modtager for (Enterprise med partneraftalen godkendt).
   * Svaret har id'et i `virksomhed.id` – giv det med i `virksomhed` på de andre kald.
   */
  virksomhedOpret(felter: Partial<Record<(typeof OPRET_FELTER)[number], string | string[]>>): Promise<Svar> {
    for (const navn of Object.keys(felter ?? {})) {
      if (!(OPRET_FELTER as readonly string[]).includes(navn)) throw new TypeError('Ukendt felt: ' + navn);
    }
    if (String(felter.nummer ?? '').trim() === '') throw new TypeError('Virksomhedens nummer mangler.');
    const land = tjekLand(String(felter.land ?? ''));
    if (!['DK', 'SE', 'NO', 'DE', 'BE', 'CH'].includes(land)) throw new TypeError('Landet skal være DK, SE, NO, DE, BE eller CH.');
    return this.kald('virksomhed_opret', { ...felter, land });
  }

  /** Jeres virksomheder, nyeste først. */
  virksomheder(max = 100, fra = 0): Promise<Svar> {
    if (!Number.isInteger(fra) || fra < 0) throw new TypeError('«fra» skal være et helt tal, 0 eller større.');
    return this.kald('virksomheder', { ...tjekMax(max, 500), fra });
  }

  /** Én af jeres virksomheder. */
  virksomhed(id: string): Promise<Svar> {
    return this.kald('virksomhed', { id: tjekId(id) });
  }

  /** Luk en virksomhed 30 dage efter udgangen af måneden – eller straks, når tilladelsen til jer er ophørt. */
  virksomhedLuk(id: string, tilladelseOphoert = false): Promise<Svar> {
    return this.kald('virksomhed_luk', { id: tjekId(id), ...(tilladelseOphoert ? { tilladelse_ophoert: true } : {}) });
  }

  /** Adressen, Rishah giver besked til. Svaret har `hemmelighed`, som tjekSignatur skal bruge. '' slår det fra. */
  webhook(url: string): Promise<Svar> {
    const u = String(url ?? '').trim();
    if (u !== '' && !u.toLowerCase().startsWith('https://')) throw new TypeError('Webhook-adressen skal begynde med https://.');
    return this.kald('webhook', { url: u });
  }

  /** Ethvert andet kald i API-vejledningen, fx kald('send_dokument', { xml }). */
  kald(handling: string, felter: Record<string, unknown> = {}, virksomhed?: string): Promise<Svar> {
    if (!/^[a-z_]{2,40}$/.test(handling)) throw new TypeError('Ukendt handling: ' + handling);
    if ('handling' in felter || 'virksomhed' in felter) throw new TypeError('«handling» og «virksomhed» gives som egne argumenter.');
    const krop = { handling, ...(virksomhed !== undefined ? { virksomhed: tjekId(virksomhed, 'Virksomhedens id') } : {}), ...felter };
    return this.#post(krop);
  }

  async #post(krop: Record<string, unknown>): Promise<Svar> {
    const json = JSON.stringify(krop);
    for (let forsoeg = 0; ; forsoeg++) {
      let svar: Response;
      try {
        svar = await fetch(this.adresse + STI, {
          method: 'POST',
          redirect: 'manual',
          headers: {
            Authorization: 'Bearer ' + this.#noegle,
            'Content-Type': 'application/json; charset=utf-8',
            Accept: 'application/json',
            'User-Agent': 'rishah-js/' + VERSION,
          },
          body: json,
          signal: AbortSignal.timeout(this.sekunder * 1000),
        });
      } catch (e) {
        throw new RishahFejl('forbindelse', 'Rishah kunne ikke nås: ' + (e instanceof Error ? e.message : String(e)));
      }

      const tekst = await svar.text();
      let data: any;
      try {
        data = JSON.parse(tekst);
      } catch {
        data = undefined;
      }
      const ra = Number.parseInt(svar.headers.get('Retry-After') ?? '', 10);
      const vent = Number.isFinite(ra) ? ra : Number.isInteger(data?.sekunder) ? (data.sekunder as number) : null;

      if (svar.status === 429 && forsoeg < this.forsoegVed429 && vent !== null && vent <= 5) {
        await new Promise((r) => setTimeout(r, Math.max(1, vent) * 1000));
        continue;
      }

      if (svar.status >= 200 && svar.status < 300) {
        if (data === null || typeof data !== 'object' || data.ok !== true) {
          throw new RishahFejl('ugyldigt_svar', 'Svaret fra Rishah kunne ikke læses.', svar.status);
        }
        return data as Svar;
      }

      const d = data !== null && typeof data === 'object' ? (data as Record<string, unknown>) : {};
      throw new RishahFejl(
        typeof d.fejl === 'string' ? d.fejl : 'ugyldigt_svar',
        typeof d.besked === 'string' ? d.besked : 'Rishah svarede ' + svar.status + '.',
        svar.status,
        svar.status === 429 ? vent ?? 1 : null,
        d,
      );
    }
  }
}

/**
 * Tjek signaturen på en besked til jeres webhook: headeren «X-Rishah-Signatur: sha256=<hex>» er
 * HMAC-SHA256 af hele indholdet med hemmeligheden. Brug det indhold, der kom ind – ikke en udgave,
 * der er læst og skrevet igen.
 */
export async function tjekSignatur(indhold: string | Uint8Array, signatur: string, hemmelighed: string): Promise<boolean> {
  const m = /^sha256=([0-9a-f]{64})$/.exec(String(signatur ?? '').trim());
  if (!m || !hemmelighed) return false;
  const kodet = new TextEncoder();
  const noegle = await crypto.subtle.importKey('raw', kodet.encode(hemmelighed), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const data = typeof indhold === 'string' ? kodet.encode(indhold) : indhold;
  const mac = new Uint8Array(await crypto.subtle.sign('HMAC', noegle, data as BufferSource));
  const hex = Array.from(mac, (b) => b.toString(16).padStart(2, '0')).join('');
  let forskel = 0;
  for (let i = 0; i < 64; i++) forskel |= hex.charCodeAt(i) ^ m[1].charCodeAt(i);
  return forskel === 0;
}

/* ------------------------------------------------------------------ */

function tjekId(id: string, navn = 'Id'): string {
  const v = String(id ?? '').trim();
  if (v === '' || v.length > 200 || /\s/.test(v)) throw new TypeError(navn + ' skal være 1–200 tegn uden mellemrum.');
  return v;
}

function tjekLand(land: string): string {
  const l = String(land ?? '').trim().toUpperCase();
  if (!/^[A-Z]{2}$/.test(l)) throw new TypeError('Landet skal være to bogstaver, fx «DK».');
  return l;
}

function tjekFormat(format?: Format): Record<string, string> {
  if (format === undefined) return {};
  if (!['original', 'peppol', 'oioubl'].includes(format)) throw new TypeError('Formatet skal være «original», «peppol» eller «oioubl».');
  return { format };
}

function tjekMax(max: number, hoejst: number): Record<string, number> {
  if (!Number.isInteger(max) || max < 1 || max > hoejst) throw new TypeError('«max» skal være mellem 1 og ' + hoejst + '.');
  return { max };
}

function tjekSiden(siden?: string): Record<string, string> {
  if (siden === undefined) return {};
  if (!/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?(Z|[+-]\d\d:\d\d)$/.test(siden)) {
    throw new TypeError('«siden» skal være et tidspunkt som 2026-12-01T00:00:00+01:00.');
  }
  return { siden };
}

function base64(b: Uint8Array): string {
  let s = '';
  for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode(...b.subarray(i, i + 0x8000));
  return btoa(s);
}

function tjekBilag(bilag: Bilag[]): Array<{ filnavn: string; fil_base64: string }> {
  if (!Array.isArray(bilag) || bilag.length > MAKS_BILAG) throw new TypeError('Højst ' + MAKS_BILAG + ' bilag.');
  let iAlt = 0;
  return bilag.map((b) => {
    const navn = String(b?.filnavn ?? '').trim();
    const raa = b?.indhold instanceof ArrayBuffer ? new Uint8Array(b.indhold) : b?.indhold;
    if (navn === '' || !(raa instanceof Uint8Array) || raa.length === 0) throw new TypeError('Hvert bilag skal have «filnavn» og «indhold».');
    if (raa.length > MAKS_BILAG_BYTES) throw new TypeError('Bilaget «' + navn + '» er større end 5 MB.');
    iAlt += raa.length;
    if (iAlt > MAKS_BILAG_I_ALT) throw new TypeError('Bilagene fylder mere end 10 MB i alt.');
    return { filnavn: navn, fil_base64: base64(raa) };
  });
}
