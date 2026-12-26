using System;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace Rishah;

/// <summary>
/// Tjek signaturen på en besked til jeres webhook: headeren «X-Rishah-Signatur: sha256=&lt;hex&gt;» er
/// HMAC-SHA256 af hele indholdet med hemmeligheden fra <see cref="RishahClient.WebhookAsync"/>.
/// Brug det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen.
/// </summary>
public static class Webhook
{
    private static readonly Regex Form = new("^sha256=([0-9a-f]{64})$", RegexOptions.Compiled);

    public static bool TjekSignatur(byte[] indhold, string signatur, string hemmelighed)
    {
        var m = Form.Match((signatur ?? "").Trim());
        if (!m.Success || string.IsNullOrEmpty(hemmelighed) || indhold is null) return false;
        var mac = HMACSHA256.HashData(Encoding.UTF8.GetBytes(hemmelighed), indhold);
        var hex = Encoding.ASCII.GetBytes(Convert.ToHexString(mac).ToLowerInvariant());
        return CryptographicOperations.FixedTimeEquals(hex, Encoding.ASCII.GetBytes(m.Groups[1].Value));
    }

    public static bool TjekSignatur(string indhold, string signatur, string hemmelighed) =>
        TjekSignatur(Encoding.UTF8.GetBytes(indhold ?? ""), signatur, hemmelighed);
}
