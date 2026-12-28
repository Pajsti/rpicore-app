plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Verze = datum posledního commitu (název 2026.12.28, kód yyMMddHH), ať je v telefonu i na hodinkách vidět, co je
// nainstalované. Mimo git (stažený archiv) zůstane 1.0.0.
val lastCommit = runCatching {
    providers.exec {
        workingDir = rootDir; isIgnoreExitValue = true
        commandLine("git", "log", "-1", "--format=%cd", "--date=format:%Y.%m.%d %y%m%d%H")
    }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { Regex("""\d{4}\.\d\d\.\d\d \d{8}""").matches(it) }
extra["versionName"] = lastCommit?.substringBefore(' ') ?: "1.0.0"
extra["versionCode"] = lastCommit?.substringAfter(' ')?.toInt() ?: 1
