package cz.rpicore.app.core.net

/**
 * Třídy požadavků a pravidla automatického opakování (ARCHITECTURE §5.4).
 *
 * | Třída            | Opakuje se po chybě PŘED odesláním | Opakuje se po chybě PO odeslání |
 * |------------------|-------------------------------------|---------------------------------|
 * | READ             | ano (max 3×, backoff)               | ano                             |
 * | IDEMPOTENT_WRITE | ano                                 | ano (absolutní hodnota)         |
 * | TOGGLE           | ano                                 | **ne** – ověřit stav            |
 * | UNSAFE           | ano                                 | **ne** – nikdy (krmení, shell…) |
 *
 * 401 znamená, že server požadavek neprovedl → po tichém přihlášení se opakuje u všech tříd.
 */
enum class RequestClass(val retryAfterSend: Boolean) {
    READ(true),
    IDEMPOTENT_WRITE(true),
    TOGGLE(false),
    UNSAFE(false);

    companion object {
        /** Zpoždění před n-tým opakováním (0 = první opakování). */
        val BACKOFF_MS = longArrayOf(200, 600, 1800)
        const val MAX_ATTEMPTS = 3
    }
}

/** Rozhodnutí o opakování – čistá funkce kvůli testům. */
object RetryPolicy {
    fun shouldRetry(cls: RequestClass, error: Throwable, attempt: Int): Boolean {
        if (attempt + 1 >= RequestClass.MAX_ATTEMPTS) return false
        return when (error) {
            is RpiError.Unreachable -> true                     // nic neodešlo
            is RpiError.Timeout -> !error.sent || cls.retryAfterSend
            is RpiError.Server -> cls.retryAfterSend && error.code in 500..599
            else -> false                                      // aplikační chyby, auth, 403, 404…
        }
    }
}
