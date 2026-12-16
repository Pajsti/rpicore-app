# Vývojářské poznámky

Interní poznámky k architektuře, testům a odchylkám od původního plánu.

## Sestavení a testy
```bash
./gradlew testDebugUnitTest      # 57 JVM testů (logika, modely, MKV parser, RpiClient proti MockWebServer)
./gradlew lintDebug              # bez chyb (jen varování)
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
adb install -r --user 0 app/build/outputs/apk/debug/app-debug.apk
```
Toolchain: AGP 9.5.3, Kotlin 2.4.21, compileSdk 37.2, targetSdk 36, minSdk 34, Media3 1.11.1.

## Nástroje
```bash
python3 tools/fake_rpicore.py --port 18888 [--host 0.0.0.0] [--mode acl] [--with-s1 --with-s2 --with-s3]
python3 tools/test_fake_rpicore.py        # 19 kontraktních testů (port 18888 musí být volný)
RPICORE_URL=http://<ip-pi>:8888 RPICORE_PASSWORD=… tools/capture.sh   # reálné odpovědi → fixtures
```
Telefon na USB se k fake serveru na PC dostane takto:
1. Spusť `adb reverse tcp:18888 tcp:18888`.
2. V appce zadej adresu `http://127.0.0.1:18888` a heslo `rpicore`.

**Destruktivní akce testuj jen proti fake serveru.** Jde o krmení, restarty, mazání, shell, mount a VPN peery.

## Odchylky od původního plánu
- **Jeden modul `:app`** místo multi-module a **ruční DI** (`AppGraph`) místo Hiltu. Build je díky tomu menší
  a nepotřebuje generování kódu.
- **Historie událostí** se ukládá do JSON souboru (`EventStore`), ne do Roomu.
- **HTTP/1.0 server**: rpicore (Python `BaseHTTPServer`) po každé odpovědi zavře spojení, aniž by poslal
  `Connection: close`. OkHttp pak na znovu použitém spojení hlásí „unexpected end of stream“.
  - Řešení: `core/net/Http10.kt` posílá `Connection: close` u každého požadavku.
  - Ověřuje to test `RpiClientTest.everyRequestAsksToCloseConnection`.
- **Síť mimo hlavní vlákno**: `RpiClient.exec` a `doLogin` běží na `Dispatchers.IO`, protože čtení těla odpovědi blokuje.
- **Live Update** (promoted ongoing, Now Bar) se zapíná až od API 36.1 (podmínka `SDK_INT_FULL`).
  Na API 36.0 se krmení zobrazuje jako běžné ongoing oznámení s `ProgressStyle`.
- **Tailscale** se v appce ovládá přes shell na Pi, stejně jako ve WebUI. Server pro to nemá vlastní API.
- Serverová úprava **S-1** (SSE událostí) je v repu serveru, na Pi se musí nasadit ručně.
  Úpravy S-2 a S-3 (obal alba, pole v `status.media`) zatím nejsou. Appka bez nich funguje přes polling
  a fake server je umí simulovat (`--with-s1 …`).
- **Ikony** odpovídají WebUI: šestiúhelník v gradientu `#7C6DFA → #22D3A5` je ikona appky, bílý obrys
  je ikona v oznamovací liště, ryba je krmítko a „activity“ je monitor (`ui/components/RpIcons.kt`).
- **Starší klipy** mají časové značky videa zkrácené oproti zvuku (záznam běžel pomaleji než nastavené fps).
  Přehrávač proto roztáhne časy snímků na délku kontejneru. Nové klipy server opravuje sám (`_rescale_video`).
