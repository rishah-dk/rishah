<?php

declare(strict_types=1);

namespace Rishah;

use InvalidArgumentException;

/**
 * Klient til Rishah — send og modtag e-fakturaer gennem NemHandel og Peppol fra jeres eget system.
 *
 *     $rishah = new \Rishah\Client(getenv('RISHAH_NOEGLE'));
 *     $o = $rishah->opslag('5798009169556');          // kan modtageren tage imod e-fakturaer?
 *     if ($o['kan_modtage']) {
 *         $svar = $rishah->send($xml);                 // Peppol BIS 3 eller OIOUBL
 *         echo $svar['id'], ' ', $svar['status'];
 *     }
 *
 * Alle kald er POST med JSON til samme adresse og nøglen i «Authorization: Bearer».
 * Svarene kommer tilbage som PHP-arrays i præcis den form, Rishah sender dem. Går noget
 * galt, kastes en RishahException med en fast fejlkode.
 *
 * Systemer, der sender for mange virksomheder, giver virksomhedens id med i $virksomhed
 * (se virksomhedOpret). Uden det gælder kaldet jeres egen konto.
 *
 * Nøglen laves under Indstillinger → API på rishah.dk. Den hører hjemme på serveren og må
 * aldrig sendes ud til en browser eller en app.
 */
final class Client
{
    public const STANDARD_ADRESSE = 'https://rishah.dk';
    public const STI = '/platform/api/v1.php';
    public const VERSION = '1.0.1';

    /** Koderne til svar på en modtaget faktura (Peppol Invoice Response). */
    public const SVARKODER = ['AB', 'IP', 'UQ', 'CA', 'RE', 'AP', 'PD'];
    /** Grundene, der kan gives med et svar. */
    public const SVARGRUNDE = ['REF', 'LEG', 'REC', 'QUA', 'DEL', 'PRI', 'QTY', 'ITM', 'PAY', 'UNR', 'FIN', 'OTH'];
    /** Felterne, en virksomhed kan oprettes med. */
    public const OPRET_FELTER = ['land', 'nummer', 'navn', 'adresse', 'postnr', 'by', 'email', 'telefon', 'ean', 'ekstern_id', 'fuldmagt_givet_af'];

    private const MAKS_BILAG = 20;
    private const MAKS_BILAG_BYTES = 5 * 1024 * 1024;
    private const MAKS_BILAG_I_ALT = 10 * 1024 * 1024;

    private string $adresse;

    /**
     * @param string $noegle        API-nøglen (rsh_…) fra Indstillinger → API.
     * @param string $adresse       Kun til prøver: en anden adresse end https://rishah.dk.
     * @param int    $sekunder      Hvor længe der højst ventes på et svar. En faktura med mange sider
     *                              kan tage tid, så sæt den ikke lavere end 60.
     * @param int    $forsoegVed429 Så mange gange prøves et kald igen, hvis Rishah beder om at vente
     *                              højst 5 sekunder («pause», 429). 0 slår det fra.
     */
    public function __construct(
        #[\SensitiveParameter] private readonly string $noegle,
        string $adresse = self::STANDARD_ADRESSE,
        private readonly int $sekunder = 60,
        private readonly int $forsoegVed429 = 1,
    ) {
        if (trim($noegle) === '' || preg_match('/\s/', $noegle)) {
            throw new InvalidArgumentException('API-nøglen er tom eller indeholder mellemrum.');
        }

        $skema = strtolower((string) parse_url($adresse, PHP_URL_SCHEME));
        $vaert = strtolower(trim((string) parse_url($adresse, PHP_URL_HOST), '[]'));
        $lokal = in_array($vaert, ['127.0.0.1', 'localhost', '::1'], true);
        if ($skema !== 'https' && !($skema === 'http' && $lokal)) {
            /* Nøglen sendes aldrig ukrypteret ud over nettet. */
            throw new InvalidArgumentException('Adressen skal begynde med https://.');
        }

        $this->adresse = rtrim($adresse, '/');
    }

    /** Nøglen vises aldrig, heller ikke når klienten skrives ud. */
    public function __debugInfo(): array
    {
        return ['adresse' => $this->adresse, 'sekunder' => $this->sekunder, 'forsoegVed429' => $this->forsoegVed429];
    }

    /* ------------------------------------------------------------------
       Kaldene
       ------------------------------------------------------------------ */

    /** Prøv nøglen. Svarer med kontoens navn, nummer og pakke. */
    public function test(?string $virksomhed = null): array
    {
        return $this->kald('test', [], $virksomhed);
    }

    /**
     * Kan modtageren tage imod e-fakturaer – i Peppol og/eller NemHandel?
     *
     * @param string $nummer CVR-, EAN-, moms- eller organisationsnummer.
     * @param string $land   To bogstaver, fx «DK», «SE», «NO», «DE».
     */
    public function opslag(string $nummer, string $land = 'DK', ?string $virksomhed = null): array
    {
        $nummer = trim($nummer);
        if ($nummer === '' || mb_strlen($nummer) > 50) {
            throw new InvalidArgumentException('Modtagerens nummer skal være 1–50 tegn.');
        }

        return $this->kald('opslag', ['land' => self::land($land), 'nummer' => $nummer], $virksomhed);
    }

    /**
     * Send en faktura eller kreditnota.
     *
     * @param string $xml   E-fakturaen som XML – Peppol BIS 3 eller OIOUBL.
     * @param array<int, array{filnavn: string, indhold: string}> $bilag
     *        Fx fakturaen som PDF: [['filnavn' => 'faktura.pdf', 'indhold' => file_get_contents(…)]].
     *        Højst 20 filer, 5 MB pr. fil og 10 MB i alt. Lægges ind i e-fakturaen før afsendelse.
     */
    public function send(string $xml, array $bilag = [], ?string $virksomhed = null): array
    {
        if (!str_starts_with(ltrim($xml, "\xEF\xBB\xBF \t\r\n"), '<')) {
            throw new InvalidArgumentException('E-fakturaen skal være XML (Peppol BIS 3 eller OIOUBL).');
        }
        $felter = ['xml' => $xml];
        if ($bilag !== []) {
            $felter['bilag'] = self::bilag($bilag);
        }

        return $this->kald('send', $felter, $virksomhed);
    }

    /** Status for en sendt faktura. */
    public function status(string $id, ?string $virksomhed = null): array
    {
        return $this->kald('status', ['id' => self::id($id)], $virksomhed);
    }

    /**
     * En sendt faktura med filen og en PDF.
     *
     * @param string|null $format «original», «peppol» eller «oioubl». Udeladt: jeres standard.
     */
    public function hent(string $id, ?string $format = null, ?string $virksomhed = null): array
    {
        return $this->kald('hent', ['id' => self::id($id)] + self::format($format), $virksomhed);
    }

    /**
     * Sendte fakturaer, nyeste først.
     *
     * @param string|null $siden Fx «2026-12-01T00:00:00+01:00»: kun dem, der er sendt efter.
     */
    public function sendte(int $max = 50, ?string $siden = null, ?string $virksomhed = null): array
    {
        return $this->kald('sendte', self::side($max, 200) + self::siden($siden), $virksomhed);
    }

    /** Modtagne fakturaer, nyeste først. Brug $siden til kun at få de nye. */
    public function modtagne(int $max = 50, ?string $siden = null, ?string $virksomhed = null): array
    {
        return $this->kald('modtagne', self::side($max, 200) + self::siden($siden), $virksomhed);
    }

    /** Én modtaget faktura med filen og en PDF. */
    public function modtaget(string $id, ?string $format = null, ?string $virksomhed = null): array
    {
        return $this->kald('modtaget', ['id' => self::id($id)] + self::format($format), $virksomhed);
    }

    /**
     * Svar leverandøren på en modtaget faktura.
     *
     * @param string      $kode  AB modtaget, IP under behandling, UQ spørgsmål, CA godkendt med forbehold,
     *                           RE afvist, AP godkendt, PD betalt.
     * @param string|null $grund Fx «PRI» (pris) eller «QTY» (antal) – se SVARGRUNDE.
     */
    public function svar(string $id, string $kode, ?string $grund = null, ?string $tekst = null, ?string $virksomhed = null): array
    {
        $kode = strtoupper(trim($kode));
        if (!in_array($kode, self::SVARKODER, true)) {
            throw new InvalidArgumentException('Koden skal være en af ' . implode(', ', self::SVARKODER) . '.');
        }
        $felter = ['id' => self::id($id), 'kode' => $kode];
        if ($grund !== null) {
            $grund = strtoupper(trim($grund));
            if (!in_array($grund, self::SVARGRUNDE, true)) {
                throw new InvalidArgumentException('Grunden skal være en af ' . implode(', ', self::SVARGRUNDE) . '.');
            }
            $felter['grund'] = $grund;
        }
        if ($tekst !== null) {
            if (mb_strlen($tekst) > 1000) {
                throw new InvalidArgumentException('Teksten må højst være 1000 tegn.');
            }
            $felter['tekst'] = $tekst;
        }

        return $this->kald('svar', $felter, $virksomhed);
    }

    /**
     * Opret en virksomhed, I sender og modtager for (kræver en Enterprise-aftale med partneraftalen godkendt).
     * Svaret har virksomhedens id i ['virksomhed']['id'] – giv det med i $virksomhed på de andre kald.
     *
     * @param array<string, string|array<int, string>> $felter
     *        land og nummer skal med, fx ['land' => 'DK', 'nummer' => '12345678', 'ekstern_id' => 'kunde-17'].
     */
    public function virksomhedOpret(array $felter): array
    {
        foreach (array_keys($felter) as $navn) {
            if (!in_array($navn, self::OPRET_FELTER, true)) {
                throw new InvalidArgumentException('Ukendt felt: ' . $navn);
            }
        }
        if (trim((string) ($felter['nummer'] ?? '')) === '') {
            throw new InvalidArgumentException('Virksomhedens nummer mangler.');
        }
        $felter['land'] = self::land((string) ($felter['land'] ?? ''));
        if (!in_array($felter['land'], ['DK', 'SE', 'NO', 'DE', 'BE', 'CH'], true)) {
            throw new InvalidArgumentException('Landet skal være DK, SE, NO, DE, BE eller CH.');
        }

        return $this->kald('virksomhed_opret', $felter);
    }

    /** Jeres virksomheder, nyeste først. */
    public function virksomheder(int $max = 100, int $fra = 0): array
    {
        if ($fra < 0) {
            throw new InvalidArgumentException('«fra» må ikke være negativ.');
        }

        return $this->kald('virksomheder', self::side($max, 500) + ['fra' => $fra]);
    }

    /** Én af jeres virksomheder. */
    public function virksomhed(string $id): array
    {
        return $this->kald('virksomhed', ['id' => self::id($id)]);
    }

    /**
     * Luk en virksomhed 30 dage efter udgangen af måneden – eller med det samme, når
     * virksomhedens tilladelse til jer er ophørt.
     */
    public function virksomhedLuk(string $id, bool $tilladelseOphoert = false): array
    {
        return $this->kald('virksomhed_luk', ['id' => self::id($id)] + ($tilladelseOphoert ? ['tilladelse_ophoert' => true] : []));
    }

    /**
     * Adressen, Rishah giver besked til om modtagne dokumenter, levering og svar.
     * Svaret har ['hemmelighed'], som Webhook::tjekSignatur() skal bruge. «» slår det fra.
     */
    public function webhook(string $url): array
    {
        $url = trim($url);
        if ($url !== '' && !str_starts_with(strtolower($url), 'https://')) {
            throw new InvalidArgumentException('Webhook-adressen skal begynde med https://.');
        }

        return $this->kald('webhook', ['url' => $url]);
    }

    /**
     * Ethvert andet kald i API-vejledningen, fx kald('send_dokument', ['xml' => …]).
     *
     * @param array<string, mixed> $felter
     */
    public function kald(string $handling, array $felter = [], ?string $virksomhed = null): array
    {
        if (!preg_match('/^[a-z_]{2,40}$/', $handling)) {
            throw new InvalidArgumentException('Ukendt handling: ' . $handling);
        }
        if (array_key_exists('handling', $felter) || array_key_exists('virksomhed', $felter)) {
            throw new InvalidArgumentException('«handling» og «virksomhed» gives som egne argumenter.');
        }
        $krop = ['handling' => $handling] + ($virksomhed !== null ? ['virksomhed' => self::id($virksomhed, 'Virksomhedens id')] : []) + $felter;

        return $this->post($krop);
    }

    /* ------------------------------------------------------------------
       Selve kaldet
       ------------------------------------------------------------------ */

    /** @param array<string, mixed> $krop */
    private function post(array $krop): array
    {
        $json = json_encode($krop, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);

        for ($forsoeg = 0; ; $forsoeg++) {
            [$status, $svar, $retryAfter] = $this->http($json);
            $data = json_decode($svar, true);
            $vent = $retryAfter ?? (is_array($data) && is_int($data['sekunder'] ?? null) ? $data['sekunder'] : null);

            if ($status === 429 && $forsoeg < $this->forsoegVed429 && $vent !== null && $vent <= 5) {
                /* Rishah beder om at vente lidt. Vent det, dog mindst 1 og højst 5 sekunder. */
                sleep(max(1, $vent));
                continue;
            }

            break;
        }

        if ($status >= 200 && $status < 300) {
            if (!is_array($data) || ($data['ok'] ?? null) !== true) {
                throw new RishahException('ugyldigt_svar', 'Svaret fra Rishah kunne ikke læses.', $status);
            }
            return $data;
        }

        $fejlkode = is_array($data) && is_string($data['fejl'] ?? null) ? $data['fejl'] : 'ugyldigt_svar';
        $besked = is_array($data) && is_string($data['besked'] ?? null) ? $data['besked'] : 'Rishah svarede ' . $status . '.';

        throw new RishahException($fejlkode, $besked, $status, $status === 429 ? ($vent ?? 1) : null, is_array($data) ? $data : []);
    }

    /** @return array{0: int, 1: string, 2: int|null} */
    private function http(string $json): array
    {
        $retryAfter = null;
        $c = curl_init($this->adresse . self::STI);
        if ($c === false) {
            throw new RishahException('forbindelse', 'Rishah kunne ikke nås.');
        }

        curl_setopt_array($c, [
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_POST           => true,
            CURLOPT_POSTFIELDS     => $json,
            CURLOPT_FOLLOWLOCATION => false,
            CURLOPT_TIMEOUT        => $this->sekunder,
            CURLOPT_CONNECTTIMEOUT => 10,
            CURLOPT_SSL_VERIFYPEER => true,
            CURLOPT_SSL_VERIFYHOST => 2,
            CURLOPT_HTTPHEADER     => [
                'Authorization: Bearer ' . $this->noegle,
                'Content-Type: application/json; charset=utf-8',
                'Accept: application/json',
            ],
            CURLOPT_USERAGENT      => 'rishah-php/' . self::VERSION,
            CURLOPT_HEADERFUNCTION => static function ($c, string $linje) use (&$retryAfter): int {
                if (preg_match('/^Retry-After:\s*(\d+)/i', $linje, $m)) {
                    $retryAfter = (int) $m[1];
                }
                return strlen($linje);
            },
        ]);

        $svar = curl_exec($c);
        $status = (int) curl_getinfo($c, CURLINFO_RESPONSE_CODE);
        $fejl = curl_error($c);
        curl_close($c);

        if (!is_string($svar) || $status === 0) {
            throw new RishahException('forbindelse', 'Rishah kunne ikke nås' . ($fejl !== '' ? ': ' . $fejl : '.'));
        }

        return [$status, $svar, $retryAfter];
    }

    /* ------------------------------------------------------------------
       Kontrol af felterne, før noget sendes
       ------------------------------------------------------------------ */

    private static function id(string $id, string $navn = 'Id'): string
    {
        $id = trim($id);
        if ($id === '' || strlen($id) > 200 || preg_match('/\s/', $id)) {
            throw new InvalidArgumentException($navn . ' skal være 1–200 tegn uden mellemrum.');
        }

        return $id;
    }

    private static function land(string $land): string
    {
        $land = strtoupper(trim($land));
        if (!preg_match('/^[A-Z]{2}$/', $land)) {
            throw new InvalidArgumentException('Landet skal være to bogstaver, fx «DK».');
        }

        return $land;
    }

    /** @return array<string, string> */
    private static function format(?string $format): array
    {
        if ($format === null) {
            return [];
        }
        if (!in_array($format, ['original', 'peppol', 'oioubl'], true)) {
            throw new InvalidArgumentException('Formatet skal være «original», «peppol» eller «oioubl».');
        }

        return ['format' => $format];
    }

    /** @return array<string, int> */
    private static function side(int $max, int $hoejst): array
    {
        if ($max < 1 || $max > $hoejst) {
            throw new InvalidArgumentException('«max» skal være mellem 1 og ' . $hoejst . '.');
        }

        return ['max' => $max];
    }

    /** @return array<string, string> */
    private static function siden(?string $siden): array
    {
        if ($siden === null) {
            return [];
        }
        if (!preg_match('/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?(Z|[+-]\d\d:\d\d)$/', $siden)) {
            throw new InvalidArgumentException('«siden» skal være et tidspunkt som 2026-12-01T00:00:00+01:00.');
        }

        return ['siden' => $siden];
    }

    /**
     * @param array<int, array{filnavn: string, indhold: string}> $bilag
     * @return list<array{filnavn: string, fil_base64: string}>
     */
    private static function bilag(array $bilag): array
    {
        if (count($bilag) > self::MAKS_BILAG) {
            throw new InvalidArgumentException('Højst ' . self::MAKS_BILAG . ' bilag.');
        }
        $ud = [];
        $iAlt = 0;
        foreach ($bilag as $b) {
            $navn = is_array($b) ? trim((string) ($b['filnavn'] ?? '')) : '';
            $indhold = is_array($b) ? (string) ($b['indhold'] ?? '') : '';
            if ($navn === '' || $indhold === '') {
                throw new InvalidArgumentException('Hvert bilag skal have «filnavn» og «indhold».');
            }
            if (strlen($indhold) > self::MAKS_BILAG_BYTES) {
                throw new InvalidArgumentException('Bilaget «' . $navn . '» er større end 5 MB.');
            }
            $iAlt += strlen($indhold);
            $ud[] = ['filnavn' => $navn, 'fil_base64' => base64_encode($indhold)];
        }
        if ($iAlt > self::MAKS_BILAG_I_ALT) {
            throw new InvalidArgumentException('Bilagene fylder mere end 10 MB i alt.');
        }

        return $ud;
    }
}
