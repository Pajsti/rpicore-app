# Uživatelská příručka: telefon a hodinky

*English: [user-guide.en.md](user-guide.en.md)*

Aplikace ovládá domácí server **RPIcore** na Raspberry Pi. Na hodinkách funguje samostatně i přes
telefon. Server a jeho webový panel popisuje repozitář [rpicore-server](https://github.com/Pajsti/rpicore-server/tree/main/docs).

Na obrázcích je ukázkový server s vymyšlenými daty.

**Obsah:** [První spuštění](#první-spuštění) · [Přehled](#přehled) · [Krmítko](#krmítko) · [Kamera](#kamera) ·
[Záznamy](#záznamy) · [Média](#média) · [Více](#více) · [Automatizace](#automatizace) · [Přístup](#přístup) ·
[WLED a Pi-hole](#wled-a-pi-hole) · [Oznámení](#oznámení) · [Widgety](#widgety) ·
[Hodinky](#hodinky-wear-os) · [Řešení potíží](#řešení-potíží)

## První spuštění

1. Zadej adresu serveru, např. `http://192.168.1.50:8888`, a heslo k panelu.
2. Ve **Více › Nastavení › Servery a připojení** můžeš přidat druhou adresu na ven, třeba Tailscale.
   Aplikace sama použije tu, která právě odpovídá: doma místní síť, jinde Tailscale. Štítek v horní liště ukazuje, která to je a jak
   rychle odpovídá.
3. Povol oznámení, když se na ně aplikace zeptá.

Aplikace je česky a anglicky a řídí se jazykem systému. Změníš ho ve
**Více › Nastavení › Vzhled a média › Jazyk / Language**, na hodinkách v jejich nastavení. Widgety, dlaždice a komplikace
používají stejný jazyk.

Nabídka je dole. Když telefon otočíš na šířku, přesune se doleva, aby zbylo víc místa na obsah. Co zařízení
nesmí, je zašedlé, viz [Přístup](#přístup).

## Přehled

<table><tr>
<td align="center"><img src="images/cs/overview.webp" width="240" alt="Přehled se stavem serveru"><br><sub>Stav serveru a místnosti</sub></td>
<td align="center"><img src="images/cs/climate.webp" width="240" alt="Grafy klimatu s kartou hodnot"><br><sub>Grafy: klepnutím nebo tažením zobrazíš hodnoty</sub></td>
</tr></table>

Stav Pi (procesor, teplota, paměť, karta), klima v místnosti, krmítko s tlačítkem **Nakrmit teď**,
poslední snímek kamery a právě hrající hudba. U Spotify Connect se ukáže obal ze Spotify.

Karta **Klima** má dva pohledy:

- **Hodnoty**: současná teplota, vlhkost a tlak, jak rychle se mění a jejich rozsah za poslední den.
- **Grafy** za **6 h**, **24 h** nebo **Jiné**, tedy libovolný úsek uložené historie. Klepnutím nebo tažením
  po grafu zobrazíš všechny tři hodnoty v daném okamžiku. U **Jiné** posouváš horním posuvníkem úsek v čase
  a dolním měníš jeho délku, od 3 hodin po celou historii. Dlouhé úseky ukazují průměry. Vyžaduje server
  z 30. 12. 2026 nebo novější.

## Krmítko

<table><tr>
<td align="center"><img src="images/cs/feeder.webp" width="240" alt="Krmítko s příštím krmením a plánem"><br><sub>Příští krmení a plán</sub></td>
</tr></table>

- **Nakrmit teď** se nejdřív zeptá a pak ukazuje průběh.
- **Plán krmení**: **Každý den stejně**, nebo **Cyklus dnů**, kde má každý den vlastní časy. Po posledním dni
  se začíná znovu prvním.
- Délka krmení a časování pulzů relé.
- Historie krmení včetně vynechaných. Krmení, které se vynechalo, protože Pi neběželo, se samo nedožene, jen o něm
  přijde oznámení.

## Kamera

<table><tr>
<td align="center"><img src="images/cs/camera.webp" width="240" alt="Živý obraz kamery"><br><sub>Živý obraz a ovládání pod ním</sub></td>
<td align="center"><img src="images/cs/timeline.webp" width="240" alt="Časová osa záznamů"><br><sub>Záznamy jednoho dne</sub></td>
<td align="center"><img src="images/cs/clip.webp" width="240" alt="Klip s vyznačeným pohybem"><br><sub>Klip s vyznačeným místem pohybu</sub></td>
</tr></table>

### Živý obraz

- **Doma / Pryč**: *Doma* znamená soukromí, kamera neposílá obraz a nic nehlídá.
- Dvojklep nebo roztažení dvěma prsty obraz přiblíží až 8×, přiblížený ho posouváš tažením. Klepnutí na obraz
  nebo **Celá obrazovka** ho ukáže na šířku přes celý displej. Zpět ho zavře.
- **Snímek** vyfotí obraz. **Uložit klip** uloží posledních pár vteřin a pár dalších. **Nahrávat** nahrává,
  dokud ho nezastavíš.
- **Poslech** pustí mikrofon kamery.
- **Mluvit** (interkom): podrž tlačítko a mluv, nebo na něj klepni a mluv do dalšího klepnutí. Hlas hraje
  z reproduktoru připojeného k Pi, kamera sama reproduktor nemá. Aplikace se při prvním stisku zeptá na mikrofon; mimo
  obrazovku kamery ho nikdy nezapíná. Poslech kamery je po tu dobu ztlumený.
- **Čas v obraze** vypíná a zapíná datum a čas vlevo dole v živém obraze, pro všechny, kdo se dívají. Tlačítko
  vidí jen Admin.
- Na mobilních datech se pod obrazem ukáže krátké nastavení, na začátku je obojí zapnuté:
  - **Šetřit data**: obraz a záznamy v trochu nižší kvalitě, asi čtvrtina dat.
  - **Přednačítat záznamy**: předem stáhne 2 předchozí a 2 další záznamy, vždy až po tom, který si pustíš.

### Záznamy

Nahoře vyber den. Modré úseky na časové ose jsou záznamy, žluté tečky snímky.

- Roztažením prstů osu přiblížíš z celého dne až na 2 minuty a tažením ji posouváš. Jde to i tlačítky nad osou.
- Klepnutí na úsek nebo na řádek v seznamu klip přehraje, hraje už během stahování. Přiblížení a celý displej fungují
  jako u živého obrazu, i u snímků.
- Po dohrání začne sám další záznam téhož dne. Když si dvakrát po sobě pustíš starší, budou pokračovat
  starší, po dvou novějších zase novější. Směr poznáš podle barevné šipky pod videem.
- **Ukázat pohyb** vyznačí místa, kde se něco hýbe, a na posuvníku chvíle, kdy se to stalo. Hledá už
  během stahování a začíná tam, kde se zrovna díváš. Kreslí to jen aplikace, soubor se nemění. Počítá se podle současných
  oblastí a citlivosti.
- **Stáhnout** uloží záznam do galerie telefonu (složka RPIcore), **Sdílet** ho pošle do jiné aplikace. Telefon
  ho převede na běžné MP4 se zvukem, protože formát kamery jiné aplikace nepřehrají. Snímky se uloží rovnou,
  u videa se aplikace nejdřív zeptá na kvalitu:

<table><tr>
<td align="center"><img src="images/cs/quality.webp" width="240" alt="Výběr kvality"><br><sub>Výběr kvality před stažením nebo sdílením</sub></td>
</tr></table>

| Kvalita | Obraz | Soubor |
|---|---|---|
| **Původní** | jak se nahrál | největší |
| **Střední** | stejně velký | asi poloviční |
| **Malá** | menší | nejmenší, hodí se do zpráv |

Klipy, které si aplikace stáhne k přehrání, jsou jen dočasné: smažou se asi 15 minut po odchodu z aplikace a nezaberou
víc než 150 MB.

### Nastavení kamery

- **Detekce pohybu**: citlivost, prodleva mezi upozorněními a kolik vteřin před pohybem a po něm klip má.
- **Oblasti detekce › Upravit**: obtáhni místa, která se mají **Hlídat** nebo **Nehlídat**. Záclona nebo strom za oknem
  pak nic nespustí.
- **Zvuk**: citlivost mikrofonu a pod ní **Reproduktor pro interkom**. S výstupem hudby v Médiích nemá nic
  společného. **Vyzkoušet** v něm zahraje krátký zvuk.
- **Obraz**: ostření, expozice, jas, kontrast a frekvence sítě (v Evropě 50 Hz). **Datum a čas v záznamech**
  přidá štítek vlevo dolů do snímků, klipů a nahrávek. Mění ho jen Admin.
- **Rozlišení**: doporučené je 640×480. Na Pi Zero 2 W může vyšší rozlišení Pi zamrazit, proto ho zkoušej jen
  doma; kamera se pak sama vrátí na 640×480.

## Média

<table><tr>
<td align="center"><img src="images/cs/media.webp" width="240" alt="Přehrávač"><br><sub>Přehrávač</sub></td>
</tr></table>

- Přehrávač s obalem, ovládáním a hlasitostí. Hlasitost jde měnit i hardwarovými tlačítky telefonu,
  z oznámení a ze zamykací obrazovky.
- **Pokračovat knihovnou** hraje po poslední skladbě fronty dál.
- Fronta, internetová rádia a knihovna. Přidání do fronty nic nespustí, hudbu pustí ▶.
- **Nahrát vlastní** uloží k písničce z knihovny vlastní obal.
- **Nastavení přehrávání**: výstup zvuku (USB zvukovka, Bluetooth reproduktor), Spotify Connect a **Program pro Spotify Connect**.
  V něm vybíráš librespot, neoficiální Mix nebo Spotify Soloist, ukládáš Soloist API klíč a stahuješ nebo
  aktualizuješ Soloist.
- Když hraje Spotify Connect, ovládej přehrávání v aplikaci Spotify.

Přehrávač je i v oznámení. Když hraje Spotify Connect, schová se, aby nepřekážel ovládání ze Spotify. Volba
**Zobrazovat i při Spotify Connect** ve **Více › Nastavení › Vzhled a média** ho vrátí.

## Více

<table><tr>
<td align="center"><img src="images/cs/more.webp" width="240" alt="Nabídka Více"><br><sub>Všechny ostatní stránky</sub></td>
</tr></table>

| Stránka | K čemu je |
|---|---|
| **LED pásek** | ovládání WLED přímo v aplikaci |
| **Chytrá domácnost** | Home Assistant, čidla na Pi, MQTT a jejich pravidla |
| **Automatizace** | pravidla, fyzická tlačítka, GPIO piny |
| **Google Cast** | Chromecasty a reproduktory Google Home |
| **Síť** | Pi-hole, WireGuard, Wi-Fi hotspot, Wake-on-LAN |
| **Pi-hole** | administrace Pi-hole přímo v aplikaci |
| **Úložiště** | sdílení v síti (Samba) a USB disky |
| **Tunel** | přístup z internetu přes Cloudflare, ngrok nebo bore |
| **Tailscale** | soukromá síť a její zařízení |
| **Monitor** | statistiky, zpomalení při zátěži, plánované úlohy |
| **Vývoj** | souborový server, skripty, procesy |
| **Logy**, **Terminál** | živý log a příkazy na Pi |
| **Systém** | restart, hesla, ventilátor, zvuková karta, nastavení modulů |
| **Přístup** | co smí které zařízení |
| **Historie událostí** | co server ohlásil a jestli na to aplikace upozornila |
| **Nastavení** | adresy, oznámení, vzhled a jazyk |

Stránky modulů, které zařízení nesmí vidět, v nabídce nejsou. Pi-hole chybí, když není na Pi nainstalovaný,
a LED pásek, když není nastavená jeho adresa.

Na stránce **Systém**:

- Restart nebo zastavení RPIcore, restart nebo vypnutí Pi. Každá akce se nejdřív zeptá.
- **Ventilátor (rpifan)** a **Tailscale (mytail)** s přepínači Funnel, LAN access a Exit node. Před riskantní
  změnou se aplikace zeptá.
- **USB / DAC**: stav zvukové karty. **Opravit** ji obnoví bez restartu Pi. Když karta na USB vůbec není, vytáhni
  konektor a pevně ho zasuň zpět; teprve potom restartuj Pi.
- **Zabezpečení**: změna hesla RPIcore, nebo zvlášť hesla pro vstup z internetu.

## Automatizace

<table><tr>
<td align="center"><img src="images/cs/rule.webp" width="240" alt="Úprava pravidla"><br><sub>Pravidlo: v noci při pohybu ulož klip</sub></td>
</tr></table>

Pravidlo říká: když se něco stane, udělej něco.

1. Začni z **Předvoleb**, klepni na hotové pravidlo a uprav ho, nebo vyplň nové.
2. Pod **Když** vyber podmínku. Začni psát, co chceš, třeba `pohyb` nebo `noc`, a vyber z nabídky pod polem, nebo si
   celý seznam otevři šipkou. Řádek pod polem říká slovy, co to znamená.
3. **Přidat podmínku** přidá další. Pak vyber, jestli musí platit všechny, nebo stačí jedna.
4. Pod **Pak** vyber stejně akci. Víc akcí se spustí po sobě.
5. **Uložit pravidlo**. Přepínač v seznamu pravidlo vypne, aniž by se smazalo.

Stejné akce jdou dát i **Fyzickým tlačítkům** připojeným k Pi: jeden, dva a tři stisky a podržení.

## Přístup

<table><tr>
<td align="center"><img src="images/cs/access.webp" width="240" alt="Stránka Přístup"><br><sub>Role a co smějí</sub></td>
</tr></table>

**Více › Přístup** určuje, co smí které zařízení. Nastavuje to jen Admin a platí to stejně v aplikaci, na hodinkách
i v panelu.

| Role | Co smí |
|---|---|
| **Čtení** | jen se dívat |
| **Editor** | i měnit nastavení a číst logy, ale nic nespustí, nevypne a nenahraje |
| **Admin** | všechno |
| **Výchozí** | pro zařízení, kterým zatím nikdo roli nedal |
| **Vlastní** | oprávnění jen pro jedno zařízení |

Co role smí, jde změnit pro všechny moduly najednou, nebo pro každý zvlášť: **Vidět**, **Nastavení** a **Ovládat**.
Čtení tak může třeba měnit nastavení jen u kamery. **Obnovit výchozí** vrátí původní oprávnění.

Co zařízení nesmí, je zašedlé se štítkem **Jen čtení**.

## WLED a Pi-hole

<table><tr>
<td align="center"><img src="images/cs/services.webp" width="240" alt="Karta Další služby"><br><sub>Adresa WLED uložená na serveru</sub></td>
</tr></table>

Adresa LED pásku s [WLED](https://kno.wled.ge/) je uložená na serveru, takže ji zadáš jen jednou: ve
**Více › Nastavení › Servery a připojení › Další služby**, v panelu, nebo příkazem `rpicore portal wled ADRESA`.
V aplikaci pak je stránka **LED pásek** a v horní liště žárovka, která pásek vypíná a zapíná.

- **Uložit na server** zapnuté: adresa platí i pro rozcestník serveru a ostatní telefony. Přepínač vidí jen Admin.
- Vypnuté: adresa platí jen v tomhle telefonu, třeba když se k pásku dostává jinudy. Prázdné pole se vrátí
  k adrese ze serveru.
- Když není adresa nikde, stránka i žárovka zmizí.

Pi-hole nastavovat nemusíš, aplikace ho na serveru najde. Obě pole jsou pro případ, že běží jinde.

## Oznámení

Server posílá události okamžitě: krmení, pohyb se snímkem, potíže modulů a zátěž. Klepnutí na oznámení
o pohybu otevře záznam.

- **Tiché hodiny**, **Jen důležité** a **Ztlumené moduly** omezují, co a kdy přijde.
- Okamžité doručení potřebuje trvalé oznámení *RPIcore hlídá události*; jinak Android službu na
  pozadí ukončí. Máš dvě možnosti:
  - Nechat **Okamžitá upozornění (trvalé oznámení)** zapnutá a oznámení jen skrýt. Tlačítko
    **Skrýt** otevře systémové nastavení tohoto kanálu. Upozornění chodí dál hned. Tuhle možnost doporučuju.
  - Volbu vypnout. Trvalé oznámení zmizí, ale události chodí jen zhruba každých 15 minut a bez
    živého průběhu krmení a nahrávání.

## Widgety

Na plochu jdou přidat widgety přehledu, klimatu, krmítka, médií a LED pásku. Jak který vypadá, uvidíš
už při výběru.

## Hodinky (Wear OS)

Vyzkoušeno na Galaxy Watch 6 Classic; potřeba Wear OS 4 nebo novější.

- **Spojení**: přímo přes Wi-Fi nebo LTE hodinek (místní adresa nebo Tailscale), jinak přes telefon.
  Při prvním spuštění si hodinky převezmou z telefonu adresy, WLED a heslo. Převzetí jde zopakovat
  v jejich nastavení.
- **Přehled**, **Krmítko** (s potvrzením), **Klima**, **WLED**.
- **Kamera**: náhled, režim Doma / Pryč, snímek, klip, nahrávání a záznamy. Klip se smaže hodinu po
  zavření; hodinky drží nejvíc 60 MB.
- **Média**: obal, ovládání, hlasitost otočnou lunetou, knihovna a rádio.
- **Systém**: ventilátor, USB / DAC, restart nebo zastavení služby, restart nebo vypnutí Pi. Každá akce se nejdřív zeptá.
- **Síť**: přepínače Tailscale, Wake-on-LAN uložených zařízení a pozastavení Pi-hole (když běží
  modul sítě).
- **Log pohybu**: posledních 5 událostí a **Zobrazit více**.
- **Dlaždice** (klima, krmení, co hraje) a **komplikace** (teplota, příští krmení).

Přes telefon hodinky nemají přístup ke konzoli, heslům, přístupům ani mazání souborů. Na serveru
používají jen pevně dané příkazy.

## Instalace a aktualizace

Sestavení a instalace přes `adb` jsou popsané v [README](../README.md#install). Na telefonech Samsung se Zabezpečenou
složkou instaluj s `--user 0`, aby se aplikace nedostala do ní. Hodinky se párují přes
**Možnosti pro vývojáře › Bezdrátové ladění › Spárovat nové zařízení**.

## Řešení potíží

| Problém | Co udělat |
|---|---|
| Aplikace píše, že server neodpovídá | Zkontroluj adresy ve **Více › Nastavení › Servery a připojení**. Venku musí běžet Tailscale na telefonu. |
| Oznámení chodí pozdě | Zapni **Okamžitá upozornění (trvalé oznámení)**. |
| Hlasitost v aplikaci nesedí se skutečností | Pohni posuvníkem; server po restartu hlasitost zvukové karty do minuty obnoví sám. |
| Nehraje zvuk | **Více › Systém › USB / DAC**. |
| Chybí stránka LED pásek | Nastav adresu, viz [WLED a Pi-hole](#wled-a-pi-hole). |
| Tlačítko je zašedlé | Role tohoto zařízení ho nedovoluje, viz [Přístup](#přístup). |
| Hodinky se nepřipojí | Hodinky musí být na stejné Wi-Fi nebo spárované s telefonem, na kterém je aplikace přihlášená. |
