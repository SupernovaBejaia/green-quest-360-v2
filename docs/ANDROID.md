# Green Quest 360 — app Android native (Samsung S24 Ultra)

Code : dossier `android/` (branche `native`). L'APK de test se trouve dans `android/app/build/outputs/apk/debug/app-debug.apk`.

## Ce que fait l'app native de plus que la web app

| | Web app | App native |
|---|---|---|
| Objectif | principal (1x), image tirée de la vidéo | **ultra grand-angle 0,6x**, choisi automatiquement |
| Qualité | 2 à 4 Mpx, plus bruité | **vraies photos pleine résolution** (12 Mpx), traitement Samsung, déformation du 0,6x corrigée |
| Lumière et couleurs | recalculées à chaque photo | **figées dès la première photo** et réappliquées à l'identique en cas de reprise |
| Nombre de photos | 30 | **22** (8 à l'horizon, 6 en haut, 6 en bas, ciel, sol) |
| Méthode | tourner autour du téléphone | **tourner sur soi-même, pieds ancrés**, téléphone près du visage |
| Assemblage | sur le téléphone | sur le téléphone, en 6144 px, couleurs corrigées canal par canal, fondu en deux bandes |

Le reste est la même app que la V2 : conseils, contrôle qualité, reprise ciblée, envoi vers le Drive par participant, robot HD.

## Installer l'app sur le téléphone

### Option A — par câble (le plus simple pour les mises à jour)
1. Sur le S24 Ultra : *Paramètres*, *À propos du téléphone*, *Informations sur le logiciel*. Touche **7 fois** « Numéro de version ». Le mode développeur est activé.
2. *Paramètres*, *Options de développement* : active **Débogage USB**.
3. Branche le téléphone au PC en USB, puis accepte « Autoriser le débogage USB » sur le téléphone.
4. Sur le PC, dans le dossier du projet :
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r android\app\build\outputs\apk\debug\app-debug.apk
   ```

### Option B — sans câble
Copie `app-debug.apk` dans ton Drive, ouvre-le depuis le téléphone, puis autorise « Installer des applis inconnues » pour Drive quand Android le demande.

## Recompiler après une modification
```powershell
cd android
.\gradlew.bat assembleDebug
```
La web app (`app/`) est recopiée automatiquement dans l'APK à chaque compilation.
