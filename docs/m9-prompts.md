# PcRemote M9 · Másolható feladatpromptok

Egyszerre egy blokkot adj a következő munkamenetnek. Az induló ág `origin/codex/window-tv-research`. Folytatáskor a tervet és a szükséges előzményeket már tartalmazó legfrissebb ágból indulj. A [terv](../IMPLEMENTATION_PLAN.md#m9) tartalmazza a részletes feltételeket, a [kutatás](../research/WINDOW_MANAGEMENT_AND_TV_RESEARCH.md) az indoklást.

- Az ablakkezelés sorrendje A → B → C. A kapcsolati javítások ettől függetlenül indulhatnak G → H → I sorrendben.
- A tévénél D az első. E az időzítőkről dönt. F csak megfelelő D3 döntés után indulhat.
- A [mockup](mockups/pcremote-m9-interactive.html) forrása a `codex/m9-interactive-mockup` ág, a referencia `f784060`. A tervben leírt böngészős ellenőrzés része az Apps, Windows, Controls, TCL TV, Sleep timer, Scenario és TCL capabilities kipróbálása.

## M9.1 · A · Közös ablaklista

```text
PcRemote · M9.1 · A · Közös ablaklista
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

Készítsd el az A1–A4 feladatokat sorrendben. Reprodukálható tesztekkel kezdd a W1–W6 eseteket. Az Apps és Windows ugyanazt a korlátozott, csak olvasható listát kapja. Legyen külön PC-s engedély az ablakcímekhez. Teszteld a több azonos ablakot, az elavult azonosítókat és a 120 Hz-es bemenetet. Az ablakműveleteket hagyd B-re.

UI-változásnál olvasd be és próbáld ki böngészőben az M9 mockupot a terv szerint (codex/m9-interactive-mockup, f784060). Kövesd a kinézetét és működését. Futtasd a terv szerinti teszteket. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.2 · B · Apps és Windows

```text
PcRemote · M9.2 · B · Apps és Windows
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

Az A4-re építve valósítsd meg a B1–B4 feladatokat. Az Apps normál indítása és váltása maradjon gyors. Külön gombbal lehessen kiválasztani egy ablakot. A Windows Active és By display nézete ugyanazt a részletpanelt használja. A kiválasztott ablakot előzetes aktiválás nélkül lehessen áthelyezni. Próbáld ki két Brave-ablakkal, lejárt kijelöléssel és megtagadott fókusszal.

UI-változásnál olvasd be és próbáld ki böngészőben az M9 mockupot a terv szerint (codex/m9-interactive-mockup, f784060). Kövesd a kinézetét és működését. Futtasd a terv szerinti teszteket. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.3 · C · Állapotváltás és bezárás

```text
PcRemote · M9.3 · C · Állapotváltás és bezárás
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

B4 után készítsd el a C1–C4 feladatokat. A közös részletpanelen csak az adott ablaknál támogatott műveleteket ajánld fel. Teszteld a kicsinyítést, maximalizálást, visszaállítást és monitorváltást eltérő DPI mellett. Bezárás előtt erősíttesd meg a pontos célt, a mentési kérdést hagyd az alkalmazásra. Ellenőrizd a bizonytalan eredményt és az akadálymentességet is.

UI-változásnál olvasd be és próbáld ki böngészőben az M9 mockupot a terv szerint (codex/m9-interactive-mockup, f784060). Kövesd a kinézetét és működését. Futtasd a terv szerinti teszteket. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.4 · D · TCL 55C6K bemenet és energia

```text
PcRemote · M9.4 · D · TCL 55C6K bemenet és energia
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

Végezd el a D1–D3 vizsgálatot a meglévő eszközökkel, kódmódosítás nélkül. Ellenőrizd külön a PC HDMI → Google TV Home és a Home → tényleges PC-port irányt. Válaszd szét a közvetlen váltást, a bemenetmenüt, a készenlétet és az ébresztést. A próba eredményeit rögzítsd az R9-T-ben. Ha nincs hozzáférésed a tévéhez, adj rövid helyszíni próbalistát, és hagyd nyitva a döntést.

A felület értékeléséhez próbáld ki böngészőben az M9 mockup TCL TV és Sleep timer forgatókönyveit. A demót külön kezeld a mért eredményektől. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.4 · E · Időzítők

```text
PcRemote · M9.4 · E · Időzítők
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

D2 és D3 eredményeivel értékeld az E1–E2 feladatokat. Vesd össze a PC Good Night és a TCL saját időzítőjének működését telefon nélkül is. A közös módhoz igazolt, külön készenléti parancs és a telefontól független vezérlő szükséges. Vizsgáld meg a megszakítást és a bizonytalan TV-választ. Dokumentáld a döntést. Ebben a csomagban ne implementálj közös időzítőt.

A felület értékeléséhez próbáld ki böngészőben az M9 mockup TCL TV és Sleep timer forgatókönyveit. A demót külön kezeld a mért eredményektől. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.5 · F · Feltételes TV-vezérlés

```text
PcRemote · M9.5 · F · Feltételes TV-vezérlés
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

Először ellenőrizd a D3 döntését és az engedélyezett hatókört. Ha a meglévő külső vezérlés elég, maradjon változatlan az app. Egyébként kizárólag a jóváhagyott utat valósítsd meg, F1-et vagy F2–F3-at. Közvetlen vezérlésnél csak az igazolt bemeneteket és energiagombokat mutasd. Próbáld ki a PC nélküli és bizonytalan állapotokat. Hiányzó bizonyítéknál dokumentáld az akadályt.

UI-változásnál olvasd be és próbáld ki böngészőben az M9 mockupot a terv szerint (codex/m9-interactive-mockup, f784060). Kövesd a kinézetét és működését. Futtasd a terv szerinti teszteket. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.6 · G · Forget PC

```text
PcRemote · M9.6 · G · Forget PC
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

Készítsd el a G1–G2 feladatokat Androidon. A Connect to PC panel minden mentett gépénél legyen offline is elérhető Forget PC. Megerősítés után csak a kiválasztott kapcsolat adatait és PIN-jét töröld. Az aktív gép elfelejtése állítsa le az újracsatlakozást. Teszteld az azonos nevű gépeket, a késői bejelentkezést, a megszakítást és az újraindítást.

UI-változásnál olvasd be és próbáld ki böngészőben az M9 mockupot a terv szerint (codex/m9-interactive-mockup, f784060). Kövesd a kinézetét és működését. A hiányzó állapotokhoz a feladatleírást használd. Futtasd a terv szerinti teszteket. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.7 · H · Három próbálkozás és Cancel

```text
PcRemote · M9.7 · H · Három próbálkozás és Cancel
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

G2 után valósítsd meg a H1–H3 feladatokat. Az automatikus kapcsolódás maradjon, az első kísérlet már 1/3. Legyen végig Cancel, három sikertelen próbálkozás után pedig Retry és Switch PC. Új helyi IP-t csak megerősítésre ajánlj fel. Virtuális idővel bizonyítsd, hogy nincs negyedik kapcsolat, és a késői siker sem írja felül a megszakítást.

UI-változásnál olvasd be és próbáld ki böngészőben az M9 mockupot a terv szerint (codex/m9-interactive-mockup, f784060). Kövesd a kinézetét és működését. A hiányzó állapotokhoz a feladatleírást használd. Futtasd a terv szerinti teszteket. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```

## M9.8 · I · Két telefon felváltva

```text
PcRemote · M9.8 · I · Két telefon felváltva
Futtass git fetch origin parancsot. A codex/window-tv-research tervét és az előzményeket tartalmazó friss ágon olvasd el az AGENTS.md-t, a CONTEXT.md §5–6-ot és az IMPLEMENTATION_PLAN.md érintett részét.

H3 után az I1–I4 szerint először rögzítsd a kompatibilitási és vezérlési szabályokat. Az opcionális, PIN-es helyi módban két telefon maradjon kapcsolatban. Az első bemenet foglalja le a vezérlést. A másik telefon jelezze a foglaltságot és ne gyűjtsön parancsokat. Kezdetben 1,5 másodperc tétlenség után oldj fel automatikusan, húzás közben tartsd meg a vezérlést. Teszteld az oda-vissza átadást, kapcsolatvesztést és a régi 4002-es viselkedést.

UI-változásnál olvasd be és próbáld ki böngészőben az M9 mockupot a terv szerint (codex/m9-interactive-mockup, f784060). Kövesd a kinézetét és működését. A hiányzó állapotokhoz a feladatleírást használd. Futtasd a terv szerinti teszteket. Frissítsd a dokumentációt, a nem ellenőrzött tételeket hagyd nyitva. Magyarul válaszolj.
```
