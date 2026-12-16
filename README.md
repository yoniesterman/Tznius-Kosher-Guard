# Tznius Guard

On-device Android DNS filter, event-driven ML Kit photo shield (via Android Accessibility), WhatsApp Muse AI & Channels guard, Tznius Safe Browser, and optional Device Owner OS lockdown.

## Automated APK Builds via GitHub Actions

This repository includes `.github/workflows/build-apk.yml`, which automatically runs all unit tests and builds a sideloadable `.apk` on every push to `main`, every version tag (`v*`), or manual run from the **Actions** tab.

### 1. Set Up Permanent Release Signing (Recommended)

Before publishing to users so future updates install cleanly over older versions, create a release keystore once on your computer:

```bash
keytool -genkeypair -v -keystore my-upload-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
```

Encode it to Base64:

```bash
# macOS
base64 -i my-upload-key.jks | pbcopy

# Linux
base64 -w 0 my-upload-key.jks
```

Then in your GitHub repository go to **Settings → Secrets and variables → Actions → New repository secret** and add:

- `RELEASE_KEYSTORE_BASE64`: the Base64 string of `my-upload-key.jks`
- `STORE_PASSWORD`: your keystore password
- `KEY_PASSWORD`: your key password (usually the same as `STORE_PASSWORD`)

> Never commit `my-upload-key.jks` to GitHub (it is already ignored in `.gitignore`). If you haven't added these 3 secrets yet, the workflow still succeeds and builds a debug-signed APK you can immediately test.

### 2. Publish a Release APK

- Push a version tag (for example `git tag v2.1.1 && git push origin v2.1.1`), **or**
- Open **Actions → Build & Release Tznius Guard APK → Run workflow** (with **Publish a GitHub Release** checked).

Your downloadable `.apk` and `.sha256` checksum will appear under **Releases** and as a workflow artifact.

## Distributing via F-Droid / Obtainium

- **Public Repo:** Make your GitHub repository **Public** so users and F-Droid clients can download releases.
- **Important Note About Official F-Droid (`f-droid.org`):** The official F-Droid main repository only accepts 100% open-source libraries and rejects Google's proprietary ML Kit binaries (`com.google.mlkit:segmentation-selfie` and `face-detection`) used for on-device person/face detection.
- **Best Ways to Distribute Through F-Droid / Auto-Updating Sideload:**
  1. **Self-Hosted F-Droid Repo (Recommended for F-Droid App):** Host your own F-Droid repo for free on GitHub Pages using `fdroidserver` (this repo already includes standard `fastlane/metadata/android/en-US/` store metadata and disables Google dependency blocks via `dependenciesInfo { includeInApk = false }`). Users scan one QR code in the F-Droid app to install and auto-update Tznius Guard.
  2. **Obtainium:** Point Obtainium directly at your public GitHub repository URL (`https://github.com/<you>/<repo>`) to install and auto-update APKs straight from GitHub Releases.

## License

Licensed under the [Apache License 2.0](LICENSE).
