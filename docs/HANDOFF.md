# AK VOD Unify — document de predare pentru alt AI

_Stare la 30.11.2026, versiunea publicată **v0.3.52** (vc75). Scris pentru un asistent AI (Codex, Antigravity, Claude etc.) care preia proiectul._

Citește tot documentul înainte de prima modificare. Secțiunea 2 („Regulile lui Radu”) e obligatorie: încălcarea ei a produs în trecut regresii și frustrare.

---

## 1. Ce este proiectul

**AK VOD Unify** e o aplicație Android TV (merge și pe telefon, cu touch) care adună într-un singur loc tot ce vede Radu, din orice aplicație de streaming, și îi arată catalogul, calendarul și „Continuă vizionarea”.

Repo-uri:
- `radumariusi/ak_vod_unify` — **principalul** (public). Toată munca se face aici, pe `main`.
- `radumariusi/ak_vod_calendar` — proiectul vechi de calendar, **deja integrat** în Unify (etapa 8). Nu mai lucra acolo.

APK-uri publicate (GitHub Releases, ambele din același build, aceeași semnătură):
- `ak-vod-unify-<ver>-vc<code>.apk` — aplicația principală (`ro.ak.vodunify`).
- `ak-scrobbler-<ver>-vc<code>.apk` — aplicația însoțitoare care urmărește ce redă TV-ul (`ro.ak.vodscrobbler`).

> Istoric: au existat și APK-urile separate „AK Import RO” / „AK Import US” (flavors). Acum `importer/` e un **modul library** inclus în Unify (`implementation(project(":importer"))`); nu se mai publică separat.

### Direcția autoritară (Radu, 20.11.2026) — nu o schimba
1. **AK Scrobbler e singura sursă de adevăr** pentru „Continuă vizionarea” și pentru marcarea „văzut”. Trakt / SIMKL / WeTrakr **nu** sunt surse (codul există, dar e ascuns: `core/connector/ExternalTrackers.kt`).
2. Scrobblerul citește **toate** aplicațiile: oficiale (Netflix, Prime, HBO Max, Disney+, SkyShowtime, Peacock, Apple TV…) și tip Stremio (DebridStream, Stremio, Nuvio, Wuplay…).
3. O singură aplicație arată tot ce s-a pornit oriunde + istoricul importat.
4. Peste X% (configurabil 80–95%) prin scrobbler → văzut, mutat în istoric.
5. Calendarul rămâne.
6. **Baza de date locală (Room) e sursa de adevăr**; backup automat în cloud (Google Drive, implementat în `core/backup`).
7. Catalog cu disponibilitate pe piață (RO / US) per serviciu; dacă serviciul nu e deținut, arată unde e și oferă un player tip Stremio.
8. Importul istoricului vechi (t0) e **în așteptare**: se face o singură dată, mai târziu, ca bază.

**Focusul curent:** scrobbling perfect, complet automat, fără alegere manuală de titlu. Catalog/căutare/import vin după.

---

## 2. Regulile lui Radu (obligatorii)

- **Limba:** Radu scrie în română; răspunde-i în română. Textele din UI sunt în română. Identificatorii din cod pot fi în engleză; comentariile și mesajele de commit din repo sunt în română.
- **Are doar telefon** (fără PC). TV = **TCL Android TV, Android 11 (API 30)**, care omoară agresiv aplicațiile din fundal. ADB doar de pe telefon, cu **Bugjaeger** (comenzile se dau fără prefixul `adb shell`).
- **Automatizează tot.** Radu NU vrea să ruleze comenzi ADB pentru fiecare lucru. Nu-i cere pași ADB; construiește automatizarea în aplicații. (Excepție istorică, deja făcută: dezactivarea Google TTS, vezi mai jos.)
- **Cercetează și verifică înainte de a publica.** Nu trimite versiune după versiune care nu merge. Găsește cauza reală din jurnal, nu încerca la noroc.
- **Scrobbling din orice punct de pornire.** Ordinea de importanță: 1) iconița aplicației pe TV (apoi navigare în aplicație), 2) din Unify, 3) cardul Google TV (rar). „Deschide-o din Unify” **NU** e o soluție acceptată.
- **Ce trimite Unify către Scrobbler e doar un indiciu** (`LaunchHints`). Fără deep link, Radu poate alege altceva în aplicație. Indiciul se folosește doar dacă playerul îl confirmă (durata ±3 min față de TMDb, niciun text care îl contrazice). Identificarea trebuie să meargă și fără el.
- **TV-ul nu trebuie să vorbească niciodată.** Niciun efect de tip TalkBack. Google TTS a fost dezactivat de Radu prin ADB (`pm disable-user --user 0 com.google.android.tts`); **nu-l reactiva și nu face nimic care l-ar reactiva**.
- **Funcționează cu D-pad și touch.** Focus vizibil pe TV.
- **Release (APK) doar când cere Radu.** Excepție: release-uri de test pentru Scrobbler sunt permise liber.
- **Flux de lucru:** câte un fir/subiect pe etapă; fiecare lucru = branch → PR → CI verde → merge (squash) automat. Fără push direct pe `main`.
- **Room:** adaugă **migrare** (`core/db/Migrations.kt`) înainte de orice schimbare de schemă. DB e acum la versiunea 8 (migrări 5→6→7→8). `fallbackToDestructiveMigration()` e încă activ în `di/AppModule.kt`, deci o schemă fără migrare **șterge datele lui Radu**.

---

## 3. Arhitectura

```
ak_vod_unify/
├── app/        Unify (ro.ak.vodunify) — Kotlin, Jetpack Compose (TV + telefon), Hilt, Room, WorkManager, OkHttp
├── scrobbler/  AK Scrobbler (ro.ak.vodscrobbler) — fără INTERNET
├── importer/   library: login WebView + scripturi de import (Netflix, Prime, Trakt), folosită de app
├── signing/    release.jks.enc (keystore criptat)
├── tools/      refresh-home-popularity.py (rulat la release)
└── .github/workflows/  ci.yml, release.yml, generate-signing-key.yml
```

### app/ — pachete importante (`app/src/main/java/ro/ak/vodunify/`)
| Pachet | Rol |
|---|---|
| `core/scrobble` | **Inima proiectului.** `ScrobbleProvider` (ContentProvider primit de la Scrobbler), `ScrobblePuller` (trage coada Scrobblerului când Unify vine în prim-plan, `MainActivity.onResume`), `TitleParser`, `ScrobbleMatcher` (potrivire exactă TMDb; `episodeOnly` prin Wikidata), `ScrobbleRepository` (salvează poziții sursă „Local”, văzut peste prag), `ServiceTitleResolver` (Prime GTI → primevideo.com, Netflix id), `NetflixActivity`/`NetflixMatchWorker`/`NetflixRecentWorker` (titlu Netflix după ora pornirii), `LaunchHints`, `TitleCorrection` („Titlu greșit”), `ScrobbleRules` |
| `core/imports` | Coadă de istoric importat (Netflix, Prime, Trakt, CSV), potrivire TMDb în fundal |
| `core/db` | Room `VodDatabase` v8, `Migrations.kt` |
| `core/tmdb`, `core/catalog`, `core/imdb` | Catalog TMDb + disponibilitate RO/US (JustWatch prin TMDb) |
| `core/playback` | `AppCatalog.kt`: registrul serviciilor/playerelor (piață RO/US, roluri OFFICIAL/PLAYER/IPTV, deep link-uri) |
| `core/calendar` | Calendarul portat din ak_vod_calendar (motor pur + `android/`) |
| `core/backup` | Backup Google Drive (device-code OAuth, `drive.file`, zip DB + prefs, 10 copii, zilnic) |
| `core/update` | Self-update din GitHub Releases (parsează `vc<N>` din numele asset-ului) |
| `core/diagnostics` | `AppDiagLog`, `GitHubLogUploader` (încarcă jurnalul ca **Gist privat** cu tokenul pus de Radu în Setări → Diagnostice) |
| `core/trakt`, `core/simkl`, `core/wetrakr`, `core/publish`, `core/reconcile`, `core/tracking` | Integrări cu trackere — **ascunse**, nu sunt sursă |
| `ui/*` | Compose: home, details, search, discover, library („Lista mea”), calendar, settings, diagnostics, watch („Alege unde vezi”) |

### scrobbler/ (`scrobbler/src/main/java/ro/ak/vodscrobbler/`)
- `MediaListenerService` — NotificationListenerService + MediaSessionManager: titlu, poziție, durată, play/pause din sesiunile media.
- `ScreenReaderService` — AccessibilityService: citește textele playerului de pe ecran (titlu, episod, timpi, seekbar). Conține `READER_PREFIXES`, `ARM_HOSTS`, `IGNORED`.
- `ScreenState` (`KNOWN_VIDEO_PREFIXES` = aplicații video citite chiar fără sesiune media), `ScreenText`, `ScreenPlayback` (playere fără sesiune media: Nuvio, DebridStream…), `ScreenTimeResolver` (minut vs. durată vs. timp rămas).
- `SessionTracker`, `Forwarder` (coadă locală → Unify prin ContentProvider), `KeepAliveService` (FGS) + bulină overlay, `BootReceiver`, `LogcatIds`/`LogcatProbe` (id-uri din logcat cu READ_LOGS), `NetflixRecovery`, `DiagLog`/`LogExport` (jurnal, max 2000 linii), `ScrobbleDiagProvider`, `StatusActivity` („Ce văd acum”).
- Comunicare: ContentProvider `<mainId>.scrobble` protejat de permisiune **signature** `<mainId>.permission.SCROBBLE` → ambele APK-uri trebuie semnate cu aceeași cheie (același release).

### Modul cititor de ecran („reader mode”) — capcane știute
- Unele aplicații (Apple TV) dau texte prin accesibilitate **doar dacă la pornire există un serviciu de accesibilitate cu feedback vorbit**. Netflix și Prime dau 0 texte oricum.
- Cu Google TTS activ, modul vorbitor făcea TV-ul să vorbească (regresia v0.3.36). Acum: dacă nu există motor TTS activ, modul `FEEDBACK_SPOKEN` e pornit peste tot (fără touch exploration → fără chenarul alb/verde). Dacă TTS e activ, gardă: nu pornește.
- **Nu** comuta niciodată modul din lansator (v0.3.37: Apple TV se închidea imediat). `ARM_HOSTS` = doar Unify.
- Prime Video & co.: fără mod vorbitor (chenarul verde) — PR #65.

### Build, CI, semnare
- **Nu există Android SDK în containerul cloud** (dl.google.com blocat). Build-ul se verifică **doar prin GitHub Actions**: `ci.yml` rulează `assembleDebug :app:assembleRelease lintDebug testDebugUnitTest` (lint cu abortOnError). Teste unitare în `scrobbler/src/test` și `app/src/test`.
- Chei API ca secrete GitHub → BuildConfig: `TMDB_API_KEY`, `TRAKT_CLIENT_ID`, `SIMKL_CLIENT_ID`, `OMDB_API_KEY`, `GOOGLE_CLIENT_ID`/`GOOGLE_CLIENT_SECRET` (backup Drive) etc.
- **Semnare:** keystore criptat în `signing/release.jks.enc` (openssl aes-256-cbc, pbkdf2, 200000 iterații). Release-ul are nevoie doar de secretul **`SIGNING_STORE_PASSWORD`** (alias `akvod`, parola cheii = parola store). **Nu rula niciodată „Generate signing key” din nou** — ar schimba semnătura și update-urile n-ar mai merge.

### Procesul de release
1. Doar când cere Radu (Scrobbler de test: liber).
2. Actions → **Release APK** (`release.yml`, `workflow_dispatch`) cu `version_name` (ex. `0.3.53`). `versionCode` = `run_number`. Opțiuni: `prerelease`, `apk_only` (doar artefact de test, fără release).
3. Produce tag `v<ver>` cu cele 2 APK-uri. Pe TV, Unify se actualizează singur (self-update), iar Setări → „Verifică aplicațiile AK” actualizează Scrobblerul.
4. Release-ul se face **de pe `main`**, după merge.

---

## 4. De unde vin jurnalele

- Radu apasă în Unify → Setări → **Diagnostice** → încarcă jurnalul (Unify + Scrobbler). Se creează un **Gist privat** și Radu trimite **linkul Gist** în chat (uneori lipește fișierul).
- Jurnalul conține: rânduri `SESIUNE`, ce a citit Scrobblerul de pe ecran / din sesiune, ce a deschis Unify, titlul găsit, minutul, rezultatul potrivirii. Folosește-l ca sursă principală pentru diagnostic.
- PR **#46** (draft, **PAUZAT** de Radu): jurnalul într-un repo privat `radumariusi/ak_vod_logs` (`latest.txt`). Nu-l reactiva fără acordul lui Radu. Repo-ul `ak_vod_logs` nu există încă. Nu pune jurnale în repo-urile publice (conțin titlurile vizionate).

---

## 5. Starea scrobblerului pe aplicații (v0.3.52)

| Aplicație | Stare | Cum |
|---|---|---|
| Prime Video | OK | metadata `MEDIA_ID=amzn1.dv.gti.*` → pagina primevideo.com; fără mod vorbitor |
| HBO Max, Disney+, SkyShowtime | OK (Disney+ netestat recent) | sesiune media; Sky: episod întâi, după DATE (= data apariției pe Sky, până la 400 zile după premieră); Radu a trecut Sky pe engleză |
| Peacock | OK | metadata are doar numele episodului → `episodeOnly` (dată apariție, apoi Wikidata) ; reclamă la pauză ignorată |
| Apple TV | OK, inclusiv din iconiță | texte prin modul vorbitor fără TTS; filme „2026, Titlu” → „Titlu (2026)” |
| **Netflix** | **minut OK, titlu indirect** | Netflix nu expune nimic (fără metadata/accesibilitate/logcat). Titlul vine din activitatea Netflix (graphql `/settings/viewed`, sesiune login în Unify/importer), potrivire după **ora pornirii** (`event.at − poziție` vs `watchedAt`, ±90 s) |
| Tubi, Plex, Fawesome, Sling, CuriosityStream, Xumo, Pluto, Fandango, VOYO | OK cu reparațiile din v0.3.47–0.3.51 | citire de pe ecran; VOYO→TMDb remapare sezoane Las Fierbinți |
| Nuvio, DebridStream, Wuplay, Stremio, RealStream | OK (jurnal 30.11) | `ScreenPlayback` (fără sesiune media) |
| **FlowVid** (`com.flowvid.tv`), **DodoStream** (`app.dodora.dodostream`), **Alder** (`dev.alder`) | **de retestat** | adăugate în `KNOWN_VIDEO_PREFIXES` în v0.3.52 (PR #73); conținutul ecranului încă necunoscut |
| **ARVIO** | **de retestat** | lua butoanele playerului ca titlu; test: Ted Lasso S1E1 (trimitea „Pilot S1E1” fără serial) |
| **Debrify** | **de retestat** | „Serial — Episod” + „S01 · E06” separate în `TitleParser` (PR #73) |

Renunțate de Radu: MagellanTV, PBS.

---

## 6. PR-uri deschise

- **#46** (draft, pauzat) — jurnal în repo privat `ak_vod_logs`. Nu-l atinge fără cerere explicită.
- Nimic altceva deschis. `main` = `bb3d863` (PR #73) = v0.3.52.

---

## 7. Pașii următori

1. **Așteaptă jurnalul lui Radu** pe v0.3.52 pentru FlowVid, DodoStream, Alder, ARVIO (Ted Lasso S1E1) și Debrify. Analizează-l, repară cauza reală, apoi un singur release când e verificat.
2. Verifică Disney+ (netestat de la v0.3.51 din cauza unei probleme temporare la Radu).
3. Regresii de urmărit după fiecare schimbare la cititor: TV-ul tăcut; fără chenar alb/verde în HBO/Prime; Apple TV din iconiță tot dă titlu.
4. Mai târziu, doar când cere Radu: importul t0 (Netflix tot istoricul, Prime, Trakt o singură dată), catalog/descoperire, migrarea de pe `fallbackToDestructiveMigration`.

## 8. Cum să lucrezi bine cu Radu
- Răspunsuri scurte, în română, cu rezultatul întâi.
- Fiecare versiune nouă: spune exact ce s-a reparat și ce să testeze (ce aplicație, din iconiță, ce să trimită).
- Nu-i cere să aleagă titluri manual, să ruleze ADB sau să deschidă aplicațiile din Unify ca ocolire.
- Dacă nu ești sigur de cauză, cere jurnalul / un test precis înainte să publici.
