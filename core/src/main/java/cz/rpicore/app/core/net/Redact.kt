package cz.rpicore.app.core.net

import android.util.Log
import cz.rpicore.core.BuildConfig

/** Redakce citlivých údajů z čehokoli, co může skončit v logu (ROADMAP §5 bod 5). */
object Redact {
    private val patterns = listOf(
        Regex("(\"password\"\\s*:\\s*\")[^\"]*") to "$1***",
        Regex("(\"old\"\\s*:\\s*\")[^\"]*") to "$1***",
        Regex("(\"new\"\\s*:\\s*\")[^\"]*") to "$1***",
        Regex("(\"stream_token\"\\s*:\\s*\")[^\"]*") to "$1***",
        Regex("(rpicore_sess=)[0-9a-fA-F]+") to "$1***",
        Regex("((?i)cookie:\\s*).*") to "$1***",
        Regex("([?&](?:token|stream_token|password)=)[^&\\s]+") to "$1***",
    )

    fun apply(s: String): String = patterns.fold(s) { acc, (re, rep) -> re.replace(acc, rep) }

    fun d(tag: String, msg: String) {
        if (BuildConfig.DEBUG) Log.d(tag, apply(msg))
    }

    fun w(tag: String, msg: String, t: Throwable? = null) {
        Log.w(tag, apply(msg) + (t?.let { " (" + apply(it.javaClass.simpleName + ": " + (it.message ?: "")) + ")" } ?: ""))
    }
}
