# Uživatelská příručka – telefon a hodinky

*English: [user-guide.en.md](user-guide.en.md)*

Aplikace ovládá domácí server **RPIcore** na Raspberry Pi. Na hodinkách funguje samostatně i přes
telefon. Serverová část je popsaná v repozitáři [rpicore-server](https://github.com/Pajsti/rpicore-server/tree/main/docs).

## První spuštění (telefon)

1. Zadej adresu serveru, např. `http://192.168.1.50:8888`, a heslo k panelu.
2. V **Více › Servery a připojení** můžeš přidat další adresy, třeba Tailscale nebo tunel. Aplikace
   sama použije tu, která právě odpovídá: doma místní síť, venku Tailscale.
3. Povol oznámení, když se na ně aplikace zeptá.

## Telefon

Nabídka je dole. Když telefon otočíš na šířku, přesune se doleva, aby zbylo víc místa na obsah.

### Přehled
Stav serveru (procesor, teplota, paměť, karta), klima v místnosti, krmítko s tlačítkem
**Nakrmit teď**, poslední snímek kamery a právě hrající hudba. U Spotify Connect se ukáže obal
písničky ze Spotify.

Karta **Klima** umí místo hodnot ukázat **Grafy** za **6 h**, **24 h** nebo **Jiné**, tedy libovolný
úsek uložené historie. Klepnutím nebo tažením po grafu zobrazíš hodnoty v daném okamžiku. U **Jiné**
posouváš horním posuvníkem úsek v čase a dolním měníš jeho délku, od 3 hodin po celou historii.
Vyžaduje server s ukládáním historie (od 30. 12. 2026).

### Krmítko
Krmení teď (s potvrzením), plán krmení (každý den stejně nebo cyklus dnů), časování pulzů relé
a historie krmení.

### Kamera
- **Živý obraz**, přepnutí **Doma / Pryč** (Doma = soukromí, kamera neposílá obraz), snímek, uložení
  klipu, nahrávání.
  - Dvojklep nebo roztažení dvěma prsty obraz přiblíží až 8×, přiblížený ho posouváš tažením.
  - Klepnutí na obraz nebo **Celá obrazovka** ho ukáže na šířku přes celý displej. Zpět ho zavře.
  - **Čas v obraze** vypíná a zapíná datum a čas vlevo dole v živém obraze, pro všechny, kdo se dívají. Tlačítko
    vidí jen Admin.
- **Mluvit** (interkom): podrž tlačítko a mluv, nebo na něj klepni a mluv do dalšího klepnutí. Hlas hraje z reproduktoru
  připojeného k Pi, kamera sama reproduktor nemá. Aplikace se při prvním stisku zeptá na mikrofon; mimo obrazovku
  kamery ho nikdy nezapíná. Poslech kamery je po tu dobu ztlumený. Potřebuje server z konce prosince 2026 nebo novější.
- **Zvuk → Reproduktor pro interkom** (pod citlivostí mikrofonu): odkud hlas hraje. S výstupem hudby v Médiích nemá nic
  společného. **Vyzkoušet** v něm zahraje krátký zvuk.
- **Na mobilních datech** se hned pod obrazem ukáže krátké nastavení, na začátku je obojí zapnuté:
  - **Šetřit data**: obraz a záznamy v trochu nižší kvalitě, asi čtvrtina dat (potřebuje server z prosince 2026
    nebo novější).
  - **Přednačítat záznamy**: předem stáhne 2 předchozí a 2 další záznamy, vždy až po tom, který si pustíš.
- **Detekce pohybu → Oblasti detekce**: v obraze kamery obtáhni místa, která se mají hlídat, nebo naopak vynechat.
- **Obraz**: ostření, expozice, jas, kontrast a frekvence sítě (v Evropě 50 Hz). **Datum a čas v záznamech** přidá
  štítek vlevo dolů přímo do obrazu snímků, klipů a nahrávek. Mění ho jen Admin.
- **Časová osa záznamů**: vyber den. Na ose jsou úseky s pohybem a snímky.
  - Přiblížení prsty (od celého dne až po 2 minuty), posun tažením, tlačítka **+**, **−** a
    **celý den**.
  - Klepnutí na úsek přehraje klip přímo v aplikaci, hraje už během stahování. Přiblížit a otevřít
    přes celý displej jde stejně jako živý obraz, i snímky. Přes celý displej pokračují i další záznamy.
  - Po dohrání začne sám další záznam téhož dne. Když si dvakrát po sobě pustíš starší, budou samy pokračovat
    starší, po dvou novějších zase novější. Směr poznáš podle barevné šipky pod videem.
  - **Ukázat pohyb** pod videem vyznačí v obraze místa, kde se něco hýbe, a na posuvníku chvíle, kdy se to
    stalo. Hledá už během stahování a začíná tam, kde se zrovna díváš. Kreslí to jen aplikace, soubor se nemění.
    Počítá se podle současných oblastí a citlivosti detekce.
  - **Stáhnout** uloží záznam do galerie telefonu (složka RPIcore), **Sdílet** ho pošle do jiné aplikace. Telefon ho přitom
    převede na běžné MP4 se zvukem, protože formát kamery jiné aplikace nepřehrají. U videa se nejdřív
    zeptá na kvalitu: **Původní**, **Střední** (asi poloviční soubor), nebo **Malá** (menší obraz, hodí se do zpráv).
    Jde to i se snímky, ty se uloží rovnou.
  - Až je puštěný klip stažený, připraví se na pozadí 2 předchozí a 2 další, takže přepnutí je hned.
  - Stažené klipy jsou jen dočasné: smažou se asi 15 minut po odchodu z aplikace a nezaberou víc než 150 MB.
- **Log pohybu** ukazuje posledních 5 událostí; **Zobrazit více** načte další.

### Média
- Přehrávač s obalem, ovládáním a hlasitostí. Hlasitost jde měnit i hardwarovými tlačítky telefonu,
  z oznámení a ze zamykací obrazovky.
- Fronta, internetová rádia a knihovna. Přidání do fronty nic nespustí, hudbu pustí ▶. U písničky z knihovny můžeš nahrát vlastní obal.
- **Nastavení přehrávání**: výstup zvuku (USB DAC, Bluetooth reproduktor), Spotify Connect a karta
  **Program pro Spotify Connect**. V ní vybíráš librespot, neoficiální Mix nebo Spotify Soloist,
  ukládáš Soloist API klíč a stahuješ nebo aktualizuješ Soloist.
- Když hraje Spotify Connect, ovládej přehrávání v aplikaci Spotify.

### Více
- **Domácnost / Síť / Nástroje**: automatizace a fyzická tlačítka, Pi-hole, úložiště, tunel,
  Tailscale, logy, terminál.
- **Domácnost → Automatizace**: pravidlo může mít víc podmínek a víc akcí. Začni psát, co chceš (třeba `pohyb`
  nebo `klip`), a vyber z nabídky pod polem, nebo si celý seznam otevři šipkou. Klepnutím pravidlo upravíš.
- **Server**:
  - Restart nebo zastavení RPIcore, restart nebo vypnutí RPi. Každá akce se nejdřív zeptá.
  - **Ventilátor (rpifan)**.
  - **Tailscale (mytail)**: Funnel, LAN access, Exit node. Před riskantní změnou se aplikace zeptá.
  - **USB / DAC**: stav zvukové karty. **Opravit** ji obnoví bez restartu RPi. Když DAC na USB
    vůbec není, vytáhni konektor a pevně ho zasuň zpět; teprve potom restartuj RPi.
- **Správa → Přístup**: co smí které zařízení. Nastavuje to jen Admin a platí to stejně v aplikaci, na hodinkách i v panelu.
  - Role **Čtení** se jen dívá, **Editor** mění i nastavení, ale nic nespouští, nevypíná a nenahrává, **Admin** může
    všechno. **Výchozí** mají zařízení, kterým zatím nikdo roli nedal, a **Vlastní** jsou oprávnění jen pro jedno zařízení.
  - Co role smí, jde změnit: pro všechny moduly najednou, nebo pro každý zvlášť (**Vidět**, **Nastavení**, **Ovládat**).
    Čtení tak může třeba měnit nastavení jen u kamery. **Obnovit výchozí** vrátí původní oprávnění.
  - Co zařízení nesmí, je zašedlé se štítkem **Jen čtení**, a moduly, které nesmí ani vidět, v nabídce nejsou.
- **WLED**: webové ovládání LED pásku v aplikaci a rychlý vypínač žárovky v horní liště.

### Oznámení
Server posílá události okamžitě: krmení, pohyb se snímkem, moduly a zátěž. Klepnutí na oznámení
o pohybu otevře záznam na časové ose.

- **Tiché hodiny**, **Jen důležité** a **Ztlumené moduly** omezují, co a kdy přijde.
- Okamžité doručení potřebuje trvalé oznámení *RPIcore hlídá události*; jinak Android službu na
  pozadí ukončí. Máš dvě možnosti:
  - Ponechat **Okamžitá upozornění (trvalé oznámení)** zapnutá a oznámení jen skrýt. Tlačítko
    **Skrýt** otevře systémové nastavení tohoto kanálu. Služba běží dál a upozornění chodí hned.
    Tuhle možnost doporučuju.
  - Volbu vypnout. Trvalé oznámení zmizí, ale události chodí jen zhruba každých 15 minut a bez
    živého průběhu krmení a nahrávání.

### Ovládání hudby z telefonu
Aplikace ukazuje přehrávač v oznámení a v Live notifications. Když hraje Spotify Connect, přehrávač
se schová, aby nepřekážel ovládání ze Spotify. Volba **Zobrazovat i při Spotify Connect** ho vrátí.

### Widgety
Na plochu jdou přidat widgety přehledu, klimatu, krmítka, médií a LED pásku.

## Hodinky (Wear OS)

Vyzkoušeno na Galaxy Watch 6 Classic; potřeba Wear OS 4 nebo novější.

- **Spojení**: přímo přes Wi-Fi nebo LTE hodinek (místní adresa nebo Tailscale), jinak přes telefon.
  Při prvním spuštění si hodinky převezmou z telefonu adresy, WLED a heslo. Převzetí jde zopakovat
  v Nastavení.
- **Přehled**, **Krmítko** (s potvrzením), **Klima**, **WLED**.
- **Kamera**: náhled, režim Doma / Pryč, snímek, klip, nahrávání a záznamy. Klip se smaže hodinu po
  zavření; hodinky drží nejvíc 60 MB.
- **Média**: obal (u Spotify ze Spotify), ovládání, hlasitost otočnou lunetou, knihovna a rádio.
- **Systém**:
  - Ventilátor, **USB / DAC**.
  - Restart nebo zastavení služby, restart nebo vypnutí RPi. Každá akce se nejdřív zeptá.
- **Síť**: přepínače Tailscale, Wake-on-LAN uložených zařízení a pozastavení Pi-hole (když běží
  modul sítě).
- **Log pohybu**: posledních 5 událostí a **Zobrazit více**.
- **Dlaždice** (klima, krmení, co hraje) a **komplikace** (teplota, příští krmení).

Přes telefon hodinky nemají přístup ke konzoli, heslům, přístupům ani mazání souborů. Na serveru
používají jen pevně dané příkazy.

## Instalace a aktualizace

Sestavení a instalace přes `adb` jsou popsané v [README](../README.md#install). Na telefonu
instaluj s `--user 0`, aby se aplikace nedostala do Zabezpečené složky. Hodinky se párují přes
**Možnosti pro vývojáře › Bezdrátové ladění › Spárovat nové zařízení**.

## Řešení potíží

| Problém | Co udělat |
|---|---|
| Aplikace píše, že server neodpovídá | Zkontroluj adresy ve **Více › Servery a připojení**. Venku musí běžet Tailscale na telefonu. |
| Oznámení chodí pozdě | Zapni **Okamžitá upozornění (trvalé oznámení)**. |
| Hlasitost v aplikaci nesedí se skutečností | Pohni posuvníkem; server po restartu hlasitost DACu do minuty obnoví sám. |
| Nehraje zvuk | **Více › Server › USB / DAC**. |
| Hodinky se nepřipojí | Hodinky musí být na stejné Wi-Fi nebo spárované s telefonem, na kterém je aplikace přihlášená. |
