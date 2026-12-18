<div align="center">

<img src="docs/assets/logo.png" width="128" alt="OneAEmu logo"/>

# OneAEmu

**Old Samsung firmware, booted for real on a Galaxy S25+.** A fork of
[AEmulator Plus](https://github.com/somerandomusernam2/AEmulator-Plus) with a One UI interface,
tuned for 64-bit-only phones.

</div>

---

OneAEmu runs real Android system images (TouchWiz, AOSP and the other skins AEmulator Plus
supports) inside an ordinary app. Like Plus, it translates the old ARM code with a patched QEMU,
emulates the kernel's binder, draws with the phone's GPU and plays sound through Android's audio
stack.

This fork exists for one phone: the **Samsung Galaxy S25+** (SM-S936B, Snapdragon 8 Elite for
Galaxy, Adreno 830), whose CPU has **no AArch32 mode**, so every piece of 32-bit guest code must go
through the translator. The fixes made for it are general, and should help other 64-bit-only
phones too.

The app's package is `app.aemu.one`, so it installs next to AEmulator Plus (`app.aemu.plus`) and
the other forks without replacing them.

## What OneAEmu adds

**One UI interface.** The library, app settings, machine settings, ROM catalog, About page and the
app's dialogs are built on tribalfs' One UI libraries (SESL), so the app looks and behaves like a
Samsung app. Light and dark mode follow the app setting. The VM window itself keeps the Plus
design on purpose.

**Fixes for the S25+ and Samsung firmware**, among them:

- An **open-source binder daemon** for the 32-bit (KK) engine
  ([native/binderd_kk](native/binderd_kk)), rewritten to replace the closed prebuilt one, with
  node reference counting that follows the kernel driver.
- **Zero-copy graphics on the 32-bit engine**: app frames stay on the phone's GPU through a
  gralloc wrapper, and SurfaceFlinger's frame is shown straight from the host.
- **Recents thumbnails** that are no longer black (framebuffers drawn into an image are copied
  back), and a recents key mapped the way each firmware's key layout expects.
- **Wi-Fi, signal bars and SIM** that Samsung firmware understands: bar counts packed the way
  Samsung's modem reports them, the SIM card type Samsung's `rild` publishes, and the emulated
  Wi-Fi state kept over the framework's own on 4.x.
- **Samsung imports that set themselves up**: the CSC is read from the firmware's `cache.img`
  (asking which one when a package has several), and a new machine takes the model's own screen
  (up to 1080p), its Wi-Fi, Bluetooth, GPS and NFC, its mobile network, one or two SIMs (asking on
  dual-SIM models), and the phone's language and time zone. A switch in the app settings turns it
  off.
- **Galaxy S6 camera**: lens switching no longer ends the stream, and the front camera's beauty
  filter takes real photos.
- Fixes for crashes in Samsung's libgui (buffer handles), Knox, Smart Manager, System UI, and
  `/proc` files the translator now answers, plus a Snapdragon 8 Elite for Galaxy (SM8750) chip
  preset.

The full list, with the reasoning behind each change, is in the Git history; [NOTICE.md](NOTICE.md)
records the dated modifications.

## Firmware tested on the S25+

| Device | Android | Result |
| --- | --- | --- |
| Galaxy S6 (SM-G920F) | 7.0 | Boots and works |
| Galaxy S6 (SM-G920F) | 6.0.1 | Boots and works, camera included |
| Galaxy S6 (SM-G920F) | 5.0.2 | Boots to the setup wizard |
| Galaxy A5 2017 (SM-A520F) | 6.0.1 | Boots to the setup wizard, dual SIM |
| Galaxy S5 (SM-G900F) | 4.4.2, 5.0, 6.0.1 | Boots and works |
| Galaxy A5 (2015) | 5.1.1 | Boots and works, with sound and internet |
| Galaxy S III Neo (GT-I9300I) | 4.4.4 | Boots and works, with sound and dual SIM |
| Galaxy Grand Neo Plus (GT-I9060I) | 4.4.4 | Boots to the setup wizard |
| Galaxy J1 (SM-J100H) | 4.4.4 | Boots and works, with sound |
| Galaxy S4 (GT-I9505) | 4.2.2, 4.4.2 | Boots and works |
| Galaxy S III (GT-I9300) | 4.3 | Boots and works |
| Galaxy S III Mini (GT-I8190) | 4.1.2 | Boots to the setup wizard |
| Galaxy Trend (GT-S7560) | 4.0.4 | Boots to the TouchWiz home screen |

Other firmware that works in AEmulator Plus should still work, but these are the ones checked on
this phone.

## Features inherited from AEmulator Plus

Everything AEmulator Plus does is still here, including:

- Import of almost any firmware format: Samsung Odin `.tar.md5`, CWM/TWRP ZIP, `system.img`,
  OTA `system.new.dat.br`, sparse and EDL images, Google factory `.tgz`, Android-x86 `.iso`,
  QEMU `.qcow2`, Motorola `.sbf`, Spreadtrum `.pac`, HTC `.nbh` and `RUU.exe`, and more
- Hardware graphics through the GL bridge, sound, touch and multitouch, network with a modern
  TLS proxy
- Emulated GPS ([docs/emulated-gps.md](docs/emulated-gps.md)), camera, Bluetooth, NFC and VPN
  (see [docs](docs))
- A shared memory-card folder for APKs, music and photos
- VM screen themes with a theme editor, simulated foldable postures, and a library you can
  reorder and group into folders
- Translations into many languages

## Install

1. Download `OneAEmu-app.aemu.one.apk` from
   [Releases](https://github.com/chemusqui1/AEmulator/releases), or from the latest
   [Actions run](https://github.com/chemusqui1/AEmulator/actions) until a release is out.
2. Open OneAEmu, tap **+** and add a firmware file. The import takes a few minutes.
3. Start the machine. The first boot is slower while the system optimises its apps.

The About page checks the same Releases page for updates.

**Requirements:** a 64-bit ARM phone (arm64-v8a) on Android 8.0 or newer, and 1–3 GB of free
space per firmware. OneAEmu is developed and tested on the Galaxy S25+ only.

## Build from source

You need JDK 21 (Gradle fails with newer JDKs here), the Android SDK with platform 37.1, and
the checked-in Gradle 9.5.0 wrapper. The One UI libraries come from GitHub Packages, which asks
for a GitHub token with the `read:packages` scope even for public packages:

```bash
gh auth refresh -h github.com -s read:packages
export GITHUB_ACTOR=<your GitHub user> GITHUB_TOKEN=$(gh auth token)
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/Android/Sdk
./gradlew testDebugUnitTest assembleDebug
```

The APK build uses the engine binaries checked into the repository. To rebuild the ARM
translator (QEMU 8.2.4 plus this repository's patches), run
[native/qemu_kk_new_aemuplus/build.sh](native/qemu_kk_new_aemuplus/build.sh); it needs zig,
ninja and the NDK, as its header explains. More detail on the toolchain, signing and native
components is in [docs/build-source.md](docs/build-source.md).

**CI:** GitHub Actions ([.github/workflows/android.yml](.github/workflows/android.yml)) runs the
unit tests and builds the debug and release APKs on every push to `main` and every pull request.
Pushing a `v*` tag also publishes a GitHub Release with the APKs and their SHA-256 sums.

## Credits

OneAEmu is maintained by [chemusqui1](https://github.com/chemusqui1), with changes made with
Claude Code. It stands on the work of many others:

- **The original author** ([t.me/istratiit_ech](https://t.me/istratiit_ech)), whose HTC Desire HD
  and HTC One M7 emulators are the engine this whole family of projects grew from.
- **[uxazu/AEmulator](https://github.com/uxazu/AEmulator)**, the original AEmulator.
- **[drel4/AEmulator-Sunset](https://github.com/drel4/AEmulator-Sunset)**, the fork AEmulator Plus
  is based on, and the source of many of its features.
- **[somerandomusernam2/AEmulator-Plus](https://github.com/somerandomusernam2/AEmulator-Plus)**
  by somerandomusername2, the direct base of OneAEmu (derived from Plus `0.0.0.3.21`). In the
  words of its README, Plus was made almost entirely with Claude Sonnet 5.5, the original emulator
  with Opus 5.5, and some parts with Gemini 3.6 Flash, Gemini 4 Hydrogen and Gemini 4 Neon.
- **AEmulator Plus contributors**: co-developers @random-coder-26 and @opuadm; @RYuhMine (ZTE MMI
  images, Wear SDK build fixes, ro.hardware changer); @afonsocarolas (configurable SIM cards,
  Wi-Fi, Portuguese (Portugal) translation, `.sin`/`.ftf` importer, camera improvements, 3D UI and
  device skins); @felipevidal640-hue (microphone); @power690 (battery reporter, host resolution
  and boot card fixes); @TwrpGuy (ROM catalog); RVM on Telegram (Mali GPU support, Samsung
  Behold II fixes).
- **[afonsocarolas/AEmulator-X](https://github.com/afonsocarolas/AEmulator-X)** by carolasa62,
  whose picture-in-picture, external display and controller vibration were ported with their
  authorship kept.
- **[ylh440104/AEmulator-CE](https://github.com/ylh440104/AEmulator-CE)** by ylh440104, whose
  data guards (no delete or reset of a running machine, the card folder kept on rename, the
  recovery carried into containers, bounded logs, a free-space check before importing) were
  ported with their authorship kept.
- **[poohpiggy/RedMagicEMU](https://github.com/poohpiggy/RedMagicEMU)** by poohpiggy, whose video
  bridge (`native/videobridge`) is the host side of hardware video decoding: the guest's H.264
  goes to the phone's own decoder.
- **[dhava-gautama](https://github.com/dhava-gautama/AEmulator-Plus)** (Dhava), whose GitHub
  Actions workflow and test fixes were brought over with their authorship kept.
- **[tribalfs](https://github.com/tribalfs)** for the One UI libraries
  [sesl-androidx](https://github.com/tribalfs/sesl-androidx),
  [sesl-material-components-android](https://github.com/tribalfs/sesl-material-components-android)
  and [oneui-design](https://github.com/tribalfs/oneui-design), and the
  [OneUIProject icons](https://github.com/OneUIProject/oneui-icons).

The app's About › Credits page links to the same projects. Translations of the AEmulator Plus
README are kept in [docs/i18n](docs/i18n).

## License

GPL-3.0; see [LICENSE](LICENSE). The SESL libraries are Apache-2.0 and oneui-design and the
OneUIProject icons are MIT, both compatible with GPL-3.0. Android, trademarks and firmware belong
to their owners. "Samsung", "Galaxy" and "One UI" are trademarks of Samsung Electronics; OneAEmu
is not affiliated with Samsung.

See the [dated modification notices](NOTICE.md) (OneAEmu's and AEmulator Plus's) and the
[outstanding source/licensing audit](docs/license-audit.md). The GPL label is not a
certification that every bundled prebuilt has complete matching source.
