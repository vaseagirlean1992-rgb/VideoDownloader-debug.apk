# Video Downloader (Android)

Aplicație Android pentru descărcarea videoclipurilor (MP4) și a fișierelor audio (MP3 / M4A), cu browser integrat de capturare a fluxurilor, manager multi-conexiune de descărcare, bibliotecă media cu player încorporat și suport multilingv în Setări.

## Construire automată APK și descărcare prin GitHub Releases

Proiectul include fluxul GitHub Actions `.github/workflows/build-debug-apk.yml`, care:

1. Decodează sau generează automat `debug.keystore`.
2. Rulează `./gradlew :app:assembleDebug`.
3. Încarcă **`VideoDownloader-debug.apk`** în:
   - **GitHub Actions → Artifacts** (`VideoDownloader-debug-apk`)
   - **GitHub Releases** (sub eticheta `latest-debug` la fiecare push pe `main`/`master` sau rulare manuală `workflow_dispatch`, ori sub eticheta tag-ului pentru push pe `v*`).

### Descărcare directă APK după push pe GitHub
După finalizarea rulării workflow-ului în tab-ul **Actions**, fișierul APK poate fi descărcat direct din secțiunea **Releases** a depozitului GitHub (`VideoDownloader-debug.apk`).
