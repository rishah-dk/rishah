<?php

declare(strict_types=1);

/*
 * De 14 prøver mod den falske Rishah (proeve/server.py på port 8091).
 * Køres uden andre pakker:  python3 proeve/server.py 8091 &  php tests/proever.php
 */

require __DIR__ . '/../src/Client.php';
require __DIR__ . '/../src/RishahException.php';
require __DIR__ . '/../src/Webhook.php';

use Rishah\Client;
use Rishah\RishahException;
use Rishah\Webhook;

const ADR = 'http://127.0.0.1:8091';

function hent(string $sti): array
{
    return json_decode((string) file_get_contents(ADR . $sti), true) ?? [];
}
function sidste(): array { return hent('/_sidste'); }
function antal(): int { return (int) hent('/_antal')['antal']; }
function ens(mixed $a, mixed $b, string $hvad): void
{
    if ($a !== $b) {
        throw new RuntimeException($hvad . ': ventede ' . var_export($b, true) . ', fik ' . var_export($a, true));
    }
}
function fejl(callable $f): RishahException
{
    try {
        $f();
    } catch (RishahException $e) {
        return $e;
    }
    throw new RuntimeException('Der skulle være kastet en RishahException.');
}
function ulovlig(callable $f): void
{
    try {
        $f();
    } catch (InvalidArgumentException) {
        return;
    }
    throw new RuntimeException('Der skulle være kastet en InvalidArgumentException.');
}

$r = new Client('rsh_test_gyldig', ADR);
$proever = [];

$proever['nøglen virker, og kaldet er POST med JSON'] = function () use ($r) {
    $s = $r->test();
    ens($s['virksomhed'], 'Rishah ApS', 'virksomhed');
    $x = sidste();
    ens($x['sti'], '/platform/api/v1.php', 'sti');
    ens($x['krop'], ['handling' => 'test'], 'krop');
    ens(str_starts_with((string) $x['agent'], 'rishah-php/'), true, 'agent');
    ens(str_starts_with((string) $x['type'], 'application/json'), true, 'type');
    ens($x['accept'], 'application/json', 'accept');
};

$proever['opslag: EAN-nummer og land sendes rigtigt'] = function () use ($r) {
    $o = $r->opslag(' 5798009169556 ', 'dk');
    ens($o['kan_modtage'], true, 'kan_modtage');
    ens(sidste()['krop'], ['handling' => 'opslag', 'land' => 'DK', 'nummer' => '5798009169556'], 'krop');
    ens($r->opslag('12345678')['kan_modtage'], false, 'ukendt modtager');
};

$proever['send: XML og bilag base64-kodet'] = function () use ($r) {
    $s = $r->send('<Invoice><cbc:ID>1001</cbc:ID></Invoice>', [['filnavn' => 'faktura.pdf', 'indhold' => '%PDF-1.7 x']]);
    ens($s['id'], 's_1001', 'id');
    $k = sidste()['krop'];
    ens($k['bilag'], [['filnavn' => 'faktura.pdf', 'fil_base64' => base64_encode('%PDF-1.7 x')]], 'bilag');
};

$proever['ulovligt input sendes aldrig'] = function () use ($r) {
    $foer = antal();
    ulovlig(fn () => $r->send('ikke xml'));
    ulovlig(fn () => $r->send('<Invoice/>', array_fill(0, 21, ['filnavn' => 'a.pdf', 'indhold' => 'x'])));
    ulovlig(fn () => $r->send('<Invoice/>', [['filnavn' => '', 'indhold' => 'x']]));
    ulovlig(fn () => $r->svar('x1', 'NEJ'));
    ulovlig(fn () => $r->svar('x1', 'RE', 'XYZ'));
    ulovlig(fn () => $r->sendte(0));
    ulovlig(fn () => $r->sendte(10, '1. december'));
    ulovlig(fn () => $r->opslag(''));
    ulovlig(fn () => $r->opslag('123', 'Danmark'));
    ulovlig(fn () => $r->virksomhedOpret(['land' => 'DK', 'nummer' => '1', 'farve' => 'blå']));
    ulovlig(fn () => $r->virksomhedOpret(['land' => 'FR', 'nummer' => '1']));
    ulovlig(fn () => $r->webhook('http://eksempel.dk/hook'));
    ulovlig(fn () => $r->status('a b'));
    ulovlig(fn () => $r->kald('Send!'));
    ens(antal(), $foer, 'antal kald');
};

$proever['forkert nøgle giver ugyldig_noegle, og nøglen står ikke i fejlen'] = function () {
    $e = fejl(fn () => (new Client('rsh_forkert_hemmelig', ADR))->test());
    ens($e->getFejlkode(), 'ugyldig_noegle', 'fejlkode');
    ens($e->getHttpStatus(), 401, 'status');
    ens($e->erMidlertidig(), false, 'midlertidig');
    ens(str_contains($e->getMessage() . (string) $e, 'rsh_forkert_hemmelig'), false, 'nøgle i fejlen');
};

$proever['pakke uden API giver ingen_api_adgang'] = function () {
    $e = fejl(fn () => (new Client('rsh_test_ingenapi', ADR))->test());
    ens($e->getFejlkode(), 'ingen_api_adgang', 'fejlkode');
    ens($e->getHttpStatus(), 403, 'status');
};

$proever['429: klienten venter og prøver igen'] = function () {
    hent('/_nulstil');
    $foer = antal();
    ens((new Client('rsh_test_travl', ADR))->test()['ok'], true, 'ok');
    ens(antal(), $foer + 2, 'to kald');
};

$proever['429 uden genforsøg giver pause med ventetid'] = function () {
    hent('/_nulstil');
    $e = fejl(fn () => (new Client('rsh_test_travl', ADR, 60, 0))->test());
    ens($e?->getFejlkode(), 'pause', 'fejlkode');
    ens($e->getRetryAfter(), 1, 'ventetid');
    ens($e->erMidlertidig(), true, 'midlertidig');
};

$proever['dublet giver 409 med den førstes id'] = function () use ($r) {
    $e = fejl(fn () => $r->send('<Invoice><cbc:ID>DUBLET</cbc:ID></Invoice>'));
    ens($e->getFejlkode(), 'dublet', 'fejlkode');
    ens($e->getHttpStatus(), 409, 'status');
    ens($e->getData()['id'] ?? null, 'x1', 'id');
};

$proever['status, hent, modtagne og svar; ikke_fundet og intern_fejl'] = function () use ($r) {
    ens($r->status('x1')['status'], 'leveret', 'status');
    ens($r->hent('x1', 'oioubl')['xml'], '<Invoice/>', 'hent');
    ens(sidste()['krop'], ['handling' => 'hent', 'id' => 'x1', 'format' => 'oioubl'], 'hent-krop');
    ens(count($r->modtagne(10, '2026-12-01T00:00:00+01:00')['modtagne']), 1, 'modtagne');
    ens(sidste()['krop'], ['handling' => 'modtagne', 'max' => 10, 'siden' => '2026-12-01T00:00:00+01:00'], 'modtagne-krop');
    ens($r->svar('x1', 'ap')['status'], 'AP', 'svar');
    ens($r->modtaget('x1')['afsender'], 'Leverandør ApS', 'modtaget');
    ens(count($r->sendte()['sendte']), 1, 'sendte');
    $e = fejl(fn () => $r->status('findes-ikke'));
    ens([$e->getFejlkode(), $e->getHttpStatus()], ['ikke_fundet', 404], 'ikke_fundet');
    $e = fejl(fn () => $r->test('boom'));
    ens([$e->getFejlkode(), $e->getHttpStatus(), $e->erMidlertidig()], ['intern_fejl', 500, true], 'intern_fejl');
};

$proever['virksomheder: opret, list og send for en virksomhed'] = function () use ($r) {
    $v = $r->virksomhedOpret(['land' => 'dk', 'nummer' => '12345678', 'ekstern_id' => 'kunde-17']);
    ens(sidste()['krop'], ['handling' => 'virksomhed_opret', 'land' => 'DK', 'nummer' => '12345678', 'ekstern_id' => 'kunde-17'], 'opret-krop');
    $id = $v['virksomhed']['id'];
    ens($r->virksomheder(10, 0)['i_alt'], 1, 'virksomheder');
    ens($r->virksomhed($id)['virksomhed']['status'], 'aktiv', 'virksomhed');
    $r->send('<Invoice><cbc:ID>2002</cbc:ID></Invoice>', [], $id);
    ens(sidste()['krop']['virksomhed'], $id, 'virksomhed i send');
    ens($r->virksomhedLuk($id, true)['virksomhed']['status'], 'lukket', 'luk');
    ens(sidste()['krop'], ['handling' => 'virksomhed_luk', 'id' => $id, 'tilladelse_ophoert' => true], 'luk-krop');
};

$proever['adresse uden https og tom nøgle afvises; nøglen vises ikke'] = function () {
    ulovlig(fn () => new Client('rsh_x', 'http://rishah.dk'));
    ulovlig(fn () => new Client(' '));
    ulovlig(fn () => new Client('rsh x'));
    ens(str_contains(print_r(new Client('rsh_hemmelig_noegle', ADR), true), 'rsh_hemmelig_noegle'), false, 'print_r');
    ens(str_contains(var_export((array) json_decode((string) json_encode(new Client('rsh_hemmelig_noegle', ADR)), true), true), 'rsh_hemmelig_noegle'), false, 'json');
};

$proever['ingen server giver forbindelse, og omdirigeringer følges ikke'] = function () {
    $e = fejl(fn () => (new Client('rsh_x', 'http://127.0.0.1:1', 3))->test());
    ens([$e->getFejlkode(), $e->erMidlertidig()], ['forbindelse', true], 'forbindelse');
    $foer = antal();
    $e = fejl(fn () => (new Client('rsh_test_omdiriger', ADR))->test());
    ens([$e->getFejlkode(), $e->getHttpStatus()], ['ugyldigt_svar', 308], 'omdirigering');
    ens(antal(), $foer + 1, 'kun ét kald');
};

$proever['webhook: sæt adressen og tjek signaturen'] = function () use ($r) {
    $h = $r->webhook('https://eksempel.dk/rishah');
    $hem = $h['hemmelighed'];
    $indhold = '{"haendelse":"modtaget","data":{"id":"x1"},"tid":"2026-12-26T10:00:00+01:00"}';
    $sig = 'sha256=' . hash_hmac('sha256', $indhold, $hem);
    ens(Webhook::tjekSignatur($indhold, $sig, $hem), true, 'rigtig');
    ens(Webhook::tjekSignatur($indhold . ' ', $sig, $hem), false, 'ændret indhold');
    ens(Webhook::tjekSignatur($indhold, strtoupper($sig), $hem), false, 'forkert form');
    ens(Webhook::tjekSignatur($indhold, $sig, 'forkert'), false, 'forkert hemmelighed');
    ens(Webhook::tjekSignatur($indhold, '', $hem), false, 'tom');
    ens($r->webhook('')['webhook'], null, 'slået fra');
};

$ok = 0;
foreach ($proever as $navn => $f) {
    try {
        $f();
        $ok++;
        echo "ok  $navn\n";
    } catch (Throwable $t) {
        echo "FEJL $navn: " . $t->getMessage() . "\n";
    }
}
echo "\n$ok af " . count($proever) . " prøver bestået\n";
exit($ok === count($proever) ? 0 : 1);
