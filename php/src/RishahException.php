<?php

declare(strict_types=1);

namespace Rishah;

use RuntimeException;

/**
 * Kastes, når et kald til Rishah ikke lykkes.
 *
 * Læs fejlkoden med getFejlkode(). Den er fast og skifter ikke, og det er den, jeres
 * program skal reagere på. getMessage() er en forklaring til et menneske på kontoens sprog.
 *
 * De vigtigste fejlkoder fra Rishah (alle står i API-vejledningen):
 *   mangler_noegle / ugyldig_noegle / tilbagekaldt   401  nøglen mangler, er ukendt eller tilbagekaldt
 *   pause                  429  nøglen er sat på pause – vent getRetryAfter() sekunder
 *   konto_laast            403  kontoen er låst
 *   ingen_api_adgang       403  pakken har ikke API (20, 100, 250 og Enterprise har)
 *   ugyldig_json / ukendt_handling / mangler_fil / mangler_nummer   400
 *   ugyldig_fil            422  e-fakturaen kunne ikke læses eller sendes
 *   dublet                 409  fakturanummeret er sendt før – getData()['id'] er den første
 *   kan_ikke_sende         402  pakken eller saldoen er brugt
 *   kan_ikke_levere        422  modtageren kan ikke modtage e-fakturaer
 *   ikke_fundet / ukendt_virksomhed   404
 *   udloebet               410  ældre end pakkens opbevaring
 *   ingen_partneradgang / partneraftale_mangler   403  virksomheder kræver Enterprise
 *   intern_fejl            500  uventet fejl hos Rishah – support får besked af sig selv
 *
 * Og to, som klienten selv laver:
 *   forbindelse            0    Rishah kunne ikke nås (netværk, DNS, timeout)
 *   ugyldigt_svar          …    svaret kunne ikke læses som JSON
 */
final class RishahException extends RuntimeException
{
    /** @param array<string, mixed> $data */
    public function __construct(
        private readonly string $fejlkode,
        string $besked,
        private readonly int $httpStatus = 0,
        private readonly ?int $retryAfter = null,
        private readonly array $data = [],
    ) {
        parent::__construct($besked, $httpStatus);
    }

    /** Den faste fejlkode, fx «ugyldig_noegle». */
    public function getFejlkode(): string
    {
        return $this->fejlkode;
    }

    /** HTTP-status fra Rishah. 0, hvis der aldrig kom et svar. */
    public function getHttpStatus(): int
    {
        return $this->httpStatus;
    }

    /** Sekunder, der skal ventes før næste forsøg (kun ved 429), ellers null. */
    public function getRetryAfter(): ?int
    {
        return $this->retryAfter;
    }

    /** Hele fejlsvaret fra Rishah, fx med «id» ved en dublet. Tomt, hvis der ikke kom et. */
    public function getData(): array
    {
        return $this->data;
    }

    /** Kan det betale sig at prøve igen om lidt? */
    public function erMidlertidig(): bool
    {
        return in_array($this->fejlkode, ['pause', 'intern_fejl', 'cvr_utilgaengelig', 'forbindelse'], true);
    }
}
