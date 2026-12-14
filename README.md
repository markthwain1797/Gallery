# Fossify Gallery – WebDAV remote fork

<img alt="Logo" src="graphics/icon.webp" width="120" />

A fork of [Fossify Gallery](https://github.com/FossifyOrg/Gallery) that shows photos and videos from a **WebDAV server**
next to the ones on the phone. Local features are unchanged; everything remote stays inert until an account is added.
Works with any plain WebDAV server (FileBrowser Quantum, Nextcloud, nginx, `rclone serve webdav`, ...), no server-specific API is used.

This fork is not on Google Play or F-Droid. Releases are on the [Releases page](../../releases).

## What the fork adds

**Browsing**
- Remote folders appear as albums, including subfolders; local folders are listed first, remote ones after them.
- "All media" can include remote files. Server copies of photos that also exist locally can be hidden (match by name and size, or name only).
- Incremental sync: a file is only re-read when its ETag changed. Syncing runs in a foreground service so large libraries are not cut off by Android.
- Thumbnails are cached locally (about 512 px WebP, bounded). Originals are downloaded on demand into an LRU cache.
- Videos stream over authenticated range requests, with seeking; they are never downloaded up front.

**Metadata**
- Date taken from EXIF (JPEG and HEIC/HEIF, read from the first bytes of the file only), then from the file name (`IMG_2019…`, WhatsApp, Pixel, Unix-millisecond names), then from the server's creation date, then from the modification time.
- GPS data is read the same way; the info dialog and "show on map" work for remote files.

**Editing and file operations**
- Crop, rotate, draw and filters on remote images. Saving always asks whether to replace the original or save a copy next to it.
- Replacing is safe: the ETag is checked, the upload goes to a temporary name and is moved into place. If the file changed on the server in the meantime, nothing is overwritten.
- Rotation from the viewer can be stored on the server (JPEGs losslessly via the EXIF orientation tag).
- Delete on the server (permanent, no recycle bin).
- When a local photo has a server copy, deleting or editing asks: this device, the server, or both.

**Upload**
- Optional automatic upload of new local photos and videos (selected folders, unmetered networks only, daily job). Files that already exist on the server are not uploaded again; name clashes get ` (1)`, ` (2)`.

**Settings and tools**
- Remote account setup and "Sync now" in the settings; passwords are encrypted with the Android Keystore and left out of the settings export.
- "Remote diagnostics" shows recent errors and examples of files without a date, so problems can be read on the phone.

## Not (yet) available
- Moving files between remote folders and editing EXIF fields of remote files exist as code but have no entry in the UI yet.
- No map view of all remote photos, no face grouping.
- The account dialog is plain and English only.

## Setup
1. Install the APK from Releases (the fork has the same package name as upstream; uninstall the original first, or use the debug build, which has a `.debug` suffix).
2. Settings → Remote (WebDAV) → add an account: name, endpoint URL (`https://host/dav`), user, password and the root folders to show.
3. Open the app; the first sync lists folders quickly, dates and GPS follow in the background.

## Building
```
./gradlew assembleFossDebug
```
Release builds are signed in CI, see `.github/workflows/release-fork.yml`.

## Keeping up with upstream
The remote code lives mostly in `app/src/main/kotlin/org/fossify/gallery/remote/`, the changes to upstream files are small, so
upstream stays mergeable. `.github/workflows/sync-upstream.yml` merges `FossifyOrg/Gallery` into `webdav-remote` every week, builds it and publishes a release when it succeeds.

## About Fossify Gallery (upstream)

<img alt="Logo" src="graphics/icon.webp" width="120" />

Unleash memories, not personal data. Fossify Gallery is the ultimate photo and video app that's as powerful as it is private. No ads, no unnecessary permissions – just a seamless experience tailored for you.

**🖼️ PHOTO EDITING AT YOUR FINGERTIPS:**  
Enhance your photos with our basic yet powerful photo editor. Crop, resize, rotate, flip, draw, and apply stunning filters, all without compromising your privacy. Take control of your memories like never before.

**🌐 PRIVACY FIRST, ALWAYS:**  
Your privacy matters. Ditch the data-hungry giants. Fossify Gallery puts you in control. Strip away EXIF metadata like GPS coordinates and camera details, keeping your memories yours, and yours alone.

**🔒 SUPERIOR SECURITY:**  
Lock down your memories with pin, pattern, or fingerprint protection. Secure specific photos, videos, or the entire app – you decide who gets access. Peace of mind, guaranteed.

**🔄 RECOVER WITH EASE:**  
Breathe easy, accidents happen! Fossify Gallery's built-in recycle bin lets you recover deleted photos and videos in seconds. No more lost treasures, just pure relief.

**🎨 YOUR GALLERY, YOUR STYLE:**  
Customize the look, feel, and functionality to match your style. From UI themes to function buttons, Fossify Gallery gives you the creative freedom you crave.

**📷 UNIVERSAL FORMAT FREEDOM:**  
JPEG, JPEG XL, PNG, MP4, MKV, RAW, SVG, GIF, AVIF, videos, and more – we've got your memories covered, in any format you choose. No restrictions, just limitless possibilities.

**✨ MATERIAL DESIGN WITH DYNAMIC THEMES:**  
Experience the beauty of intuitive material design with dynamic themes. Want more? Dive into custom themes and make your gallery truly unique.

➡️ Explore more Fossify apps: https://www.fossify.org<br>
➡️ Open-Source Code: https://www.github.com/FossifyOrg<br>
➡️ Join the community on Reddit: https://www.reddit.com/r/Fossify<br>
➡️ Connect on Telegram: https://t.me/Fossify

<div align="center">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_en-US.png" width="30%">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_en-US.png" width="30%">
<img alt="App image" src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_en-US.png" width="30%">
</div>
