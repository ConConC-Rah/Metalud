# Metalud

Metalud is an unofficial app store for Meta Quest VR headsets. It reads `catalog.json` from this repo.
The store updates itself automatically when a new build is published.

Official website: [metalud.com](https://metalud.com/) · [Store](https://metalud.com/store/) · [Account](https://metalud.com/account) · [Publish](https://metalud.com/publish) · [Download Metalud APK](https://metalud.com/store-download).

## Add an app
1. Make a Release (untick "Set as latest release") and attach the `.apk`.
2. Put a square icon PNG in `icons/`.
3. Add an entry to `apps` in `catalog.json`:
```json
{ "name": "My App", "package": "com.example.myapp", "developer": "Me",
  "tagline": "Short headline for the banner", "description": "...",
  "category": "game", "genre": "Shooter", "badge": "", "featured": false,
  "version_code": 1, "version_name": "1.0",
  "icon_url": "https://raw.githubusercontent.com/ConConC-Rah/Metalud/main/icons/myapp.png",
  "banner_url": "", "screenshots": [],
  "apk_url": "https://github.com/ConConC-Rah/Metalud/releases/download/<tag>/MyApp.apk" }
```
- `category`: `game` or `app`
- `genre`: optional. Apps that share a genre get their own row on Home.
- `badge`: optional short label on the card, such as `New and hot`
- `banner_url`: wide art for the banner and cards. Without it the first screenshot is used, then the icon on a blurred copy of itself.
- `package` and `version_code` must match the APK. Raise `version_code` to push an update.

## Updating the store itself
Push code to `main`. Actions builds `Metalud.apk`, releases it, and updates the `com.conconc.metalud`
entry in the catalog (hidden inside Metalud itself), so every installed store updates itself next time it opens.

`store` in the catalog is only for the old `com.conconc.queststore` app. Leave it on build 10:
Android can't update an app to a different package name, so old stores offer Metalud as a new install.
