using System;
using System.Text.Json;

namespace Rishah;

/// <summary>
/// Kastes, når et kald til Rishah ikke lykkes. Læs den faste kode i <see cref="Fejlkode"/>.
/// Fra Rishah fx: mangler_noegle, ugyldig_noegle, tilbagekaldt, pause, konto_laast, ingen_api_adgang,
/// ugyldig_fil, dublet, kan_ikke_sende, kan_ikke_levere, ikke_fundet, udloebet, ukendt_virksomhed,
/// ingen_partneradgang, intern_fejl – alle står i API-vejledningen.
/// Fra klienten: forbindelse, ugyldigt_svar.
/// </summary>
public sealed class RishahException : Exception
{
    public RishahException(string fejlkode, string besked, int httpStatus = 0, int? retryAfter = null, JsonElement? data = null, Exception? indre = null)
        : base(besked, indre)
    {
        Fejlkode = fejlkode;
        HttpStatus = httpStatus;
        RetryAfter = retryAfter;
        Svar = data;
    }

    /// <summary>Den faste fejlkode, fx «ugyldig_noegle».</summary>
    public string Fejlkode { get; }

    /// <summary>HTTP-status fra Rishah. 0, hvis der aldrig kom et svar.</summary>
    public int HttpStatus { get; }

    /// <summary>Sekunder, der skal ventes før næste forsøg (kun ved 429).</summary>
    public int? RetryAfter { get; }

    /// <summary>Hele fejlsvaret fra Rishah, fx med «id» ved en dublet.</summary>
    public JsonElement? Svar { get; }

    /// <summary>Kan det betale sig at prøve igen om lidt?</summary>
    public bool ErMidlertidig => Fejlkode is "pause" or "intern_fejl" or "cvr_utilgaengelig" or "forbindelse";
}
