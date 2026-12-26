<?php

declare(strict_types=1);

namespace Rishah;

/**
 * Når Rishah giver besked til jeres webhook, står signaturen i headeren
 * «X-Rishah-Signatur: sha256=<hex>» – HMAC-SHA256 af hele indholdet med hemmeligheden,
 * I fik fra Client::webhook().
 *
 *     $indhold = file_get_contents('php://input');
 *     if (!\Rishah\Webhook::tjekSignatur($indhold, $_SERVER['HTTP_X_RISHAH_SIGNATUR'] ?? '', $hemmelighed)) {
 *         http_response_code(401);
 *         exit;
 *     }
 *     $besked = json_decode($indhold, true);   // ['haendelse' => 'modtaget', 'data' => […], 'tid' => '…']
 *
 * Tjek altid det indhold, der kom ind – ikke en udgave, der er læst og skrevet igen.
 */
final class Webhook
{
    public static function tjekSignatur(string $indhold, string $signatur, #[\SensitiveParameter] string $hemmelighed): bool
    {
        if ($hemmelighed === '' || !preg_match('/^sha256=([0-9a-f]{64})$/', trim($signatur), $m)) {
            return false;
        }

        return hash_equals(hash_hmac('sha256', $indhold, $hemmelighed), $m[1]);
    }
}
