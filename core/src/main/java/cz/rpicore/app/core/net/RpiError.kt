package cz.rpicore.app.core.net

import cz.rpicore.app.core.model.Perm

/** Chybový model (ARCHITECTURE §5.3). Server vrací chyby modulů s HTTP 200 + {"ok":false}. */
sealed class RpiError(message: String) : Exception(message) {
    /** Žádný endpoint není dostupný / spojení selhalo před odesláním. */
    class Unreachable(detail: String = "Server neodpovídá") : RpiError(detail)

    /** Spojení spadlo. [sent] = požadavek už mohl dorazit na server (UNSAFE se pak neopakuje). */
    class Timeout(val sent: Boolean) : RpiError(if (sent) "Výsledek neznámý – server neodpověděl" else "Vypršel čas připojení")

    /** Chybí session a tichý login nepomohl / heslo není uložené. */
    class Unauthorized : RpiError("Je nutné přihlášení")

    /** Uložené heslo server odmítl – nic dalšího nezkoušet (ochrana proti zámku 5/300 s). */
    class InvalidPassword : RpiError("Server odmítl heslo")

    class Forbidden(val perm: String?) : RpiError("Nemáš oprávnění${perm?.let { ": " + (Perm.LABELS[it] ?: it) } ?: ""}")

    class Locked(val untilMs: Long) : RpiError("Přihlášení dočasně zablokováno (příliš mnoho pokusů)")

    class NotFound(val path: String) : RpiError("Nenalezeno: $path")

    /** {"ok":false,"error":…} s HTTP 200. */
    class Module(val error: String) : RpiError(error)

    class Protocol(detail: String) : RpiError("Neplatná odpověď serveru: $detail")

    class Server(val code: Int) : RpiError("Chyba serveru HTTP $code")
}

/** Uživatelsky čitelná hláška pro libovolnou výjimku. */
fun Throwable.userMessage(): String = when (this) {
    is RpiError -> message ?: "Chyba"
    is kotlinx.coroutines.CancellationException -> "Zrušeno"
    else -> message ?: javaClass.simpleName
}
