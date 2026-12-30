# «ابعتها» — Ibaatha

**نقل ملفات دون إنترنت بين الهواتف، مع استكمال حقيقي وموافقة المستقبل قبل أي بايت**

تطبيق عربي/إنجليزي لنقل الملفات محليًا: نفس الشبكة، Wi-Fi Direct، نقطة
اتصال خاصة، بلوتوث، أو وضع متصفح لأي جهاز. الاسم والأيقونة والكود خاصة
بالمشروع، ولا علاقة له بتطبيقات النقل المعروفة. التفاصيل بالإنجليزية تحت.

Offline file transfer for Android 7+ (minSdk 24, target 34), Arabic RTL +
English, light/dark, no accounts, no ads, no internet needed.

Original app — not affiliated with SHAREit / Zapya / Quick Share. Own name,
icon, UI, and code; only the general function is shared.

## Connection layers (with explicit fallbacks)
1. Same Wi-Fi network (LAN): NSD/mDNS discovery, manual IP, QR with
   address + port + 6-digit pairing code.
2. Wi-Fi Direct (P2P): peer discovery + connect, TCP to group owner
   (whoever is not owner dials; protocol roles are independent of dialer).
3. Private hotspot: receiver creates LocalOnlyHotspot (API 26+) showing
   SSID/password/QR; sender joins via WifiNetworkSpecifier (API 29+) or
   manual join guidance on older Android.
4. Bluetooth RFCOMM: last resort for small files / no Wi-Fi.
5. Browser mode: embedded local HTTP server + QR link; any phone/iPhone/
   computer downloads and uploads (multipart streaming, Range downloads).
   Plain HTTP = not encrypted; the app warns and uses a random URL token.
6. Receives ACTION_SEND / SEND_MULTIPLE shares from other apps.

## Transfer protocol
- Pairing code (HMAC-bound) + receiver approval of the whole batch
  (sender, file count, total size, list) before any byte moves.
  Optional trusted devices (off by default) for auto-accept.
- True resume: visible `.part` file in the receive folder; on reconnect
  the receiver reports each file's received offset and the sender
  continues from there. Received bytes are never deleted on failure.
  Pause/resume/cancel from either side, automatic reconnect with backoff,
  foreground service + progress notification + WifiLock/WakeLock.
- Integrity: CRC32 per 256 KB chunk + full-file SHA-256 verified before
  the `.part` is renamed to its final name. Mismatch is shown, never
  reported as success; a stale prefix triggers resend-from-zero.
- Speed: large buffers, up to 3 files interleaved on one connection
  (small files don't wait for one big file, no per-file handshake),
  live speed + ETA per file and per batch.
- Encryption app-to-app: ECDH P-256 + AES-256-GCM per frame, pairing
  code binds the handshake via HMAC. If a peer can't do EC, transfer
  continues labelled "not encrypted" in the UI.

## Content
Files (SAF, no storage permission), whole folders with structure,
images/video/audio (MediaStore, split permissions API 33+), installed
apps (base APK + splits as a group; receiver installs via
PackageInstaller session), contacts as VCF, text/link/clipboard.
Receives into `Download/ابعتها/` type folders (فيديوهات/صور/صوت/تطبيقات/ملفات),
free-space check before accepting, name conflicts keep-both by default
(replace/skip optional). History (sent/received/incomplete) with
open/share/delete/resend/install/copy/import actions, recent + favorite
devices.

## Build
Pure Java, no Gradle: `./build.sh` (aapt2 + javac + d8 + zipalign +
apksigner, JDK 17 + Android SDK build-tools 34). This repository is
text-only: the ZXing core 3.5.3 jar (Apache-2.0, see
`assets/notices.txt`) is not stored in `libs/`; `./build.sh` runs
`./fetch-deps.sh` first, which downloads it from Maven Central
(`com.google.zxing:core:3.5.3`) and verifies its pinned SHA-256.
Launcher icons are vector/adaptive XML (no PNGs). First build
generates your own signing key
(`ibaatha-release.p12` + `signing.properties`); keep both out of Git.

Host tests: `tests/run-tests.sh` — protocol over loopback streams
(full transfer, wrong code, rejection, interrupt + resume from exact
offset, already-complete skip, corrupt chunk CRC, stale-prefix SHA
resend, pause/resume) + HTTP share (page, download, Range, multipart
upload) + crypto roundtrip.

Not device-tested in the build environment; two-phone trial decides
each connection layer, real speed, resume after Wi-Fi off, split install.

## المطور والتواصل / Developer & contact

**Dev Mishari** — واتساب [WhatsApp](https://wa.me/967784419191) · تيليغرام [@TheLoneSpider](https://t.me/TheLoneSpider) · [قناة تيليغرام / Telegram channel](https://t.me/TheLoneSpiderDev) · إنستغرام [@dev_mishari](https://instagram.com/dev_mishari) · يوتيوب [@thelonespiderdev](https://youtube.com/@thelonespiderdev) · GitHub [devmishari2007/Ibaatha](https://github.com/devmishari2007/Ibaatha)
