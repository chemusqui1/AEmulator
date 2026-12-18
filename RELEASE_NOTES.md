# OneAEmu 0.0.0.3.22

The first release of OneAEmu: AEmulator Plus with a One UI interface and fixes for running
Samsung firmware on the Galaxy S25+. It is based on AEmulator Plus `0.0.0.3.22`, uses the
package `app.aemu.one` and installs next to AEmulator Plus.

**Download:** `OneAEmu-app.aemu.one.apk` below. Needs a 64-bit ARM phone (arm64-v8a) on
Android 8.0 or newer. It is developed and tested on the Galaxy S25+ only.

## What's new compared with AEmulator Plus

- **One UI interface.** The library, app and machine settings, ROM catalog, About page and
  dialogs use the One UI libraries (SESL), with light and dark mode. The VM window keeps the
  Plus design.
- **Samsung imports that set themselves up.** The CSC is read from the firmware's `cache.img`,
  and a new machine takes the model's own screen (up to 1080p), Wi-Fi, Bluetooth, GPS, NFC,
  mobile network, one or two SIMs (asking on dual-SIM models), and your phone's language and
  time zone. A switch in the app settings turns it off.
- **Smoother 32-bit firmware.** App frames stay on the phone's GPU on Android 4.x and 5.x
  (Galaxy S5 5.0 home screen from 22 to over 100 fps), and the Galaxy S6 5.0 screen is drawn
  on the GPU too.
- **Hardware video decoding.** H.264 in the guest is decoded by the phone's own decoder, so
  1080p plays in real time on the Galaxy S6 and A5.
- **Picture-in-picture, external display and controller vibration.**
- **Safer data handling.** A running machine can't be deleted or reset, the card folder
  follows a rename, logs are bounded, and there is a free-space check before importing.
- **Fixes for Samsung firmware on the S25+:** an open-source binder daemon for the 32-bit
  engine, recents thumbnails that are no longer black, signal bars, SIM and Wi-Fi state that
  Samsung's firmware understands, the Galaxy S6 camera (lens switching and the front camera's
  beauty filter), setup wizards from 5.x to 7.0 that get past Samsung's Terms, and crash fixes
  in libgui, Knox, Smart Manager and System UI.
- **Spanish translation** of the whole app, including everything new in Plus 0.0.0.3.22.

From AEmulator Plus 0.0.0.3.22 it also brings the editable on-screen controls with profiles,
"Save to a virtual machine" from the share menu, a per-machine proxy (SOCKS5, HTTP or HTTPS),
firmware failure scenarios, and Samsung DeX, VR headset and desktop mode emulation.

## Firmware tested on the S25+

Galaxy S6 (5.0.2, 6.0.1, 7.0), Galaxy A5 2017 (6.0.1), Galaxy S5
(4.4.2, 5.0, 6.0.1), Galaxy A5 2015 (5.1.1), Galaxy S III Neo (4.4.4), Galaxy Grand Neo Plus
(4.4.4), Galaxy J1 (4.4.4), Galaxy S4 (4.2.2, 4.4.2), Galaxy S III (4.3), Galaxy S III Mini
(4.1.2) and Galaxy Trend (4.0.4). The README has the result for each one.

## Known issues

- **The external display has not been tested with a real monitor**, only with Android's
  simulated secondary display. Controller vibration has not been tested with a real
  controller either.
- The Galaxy S5 on 6.0.1 stays at about 23 fps: the GPU frame path is turned off for
  Android 6.0 because it leaves full-screen windows black there.
- The Galaxy S6 on 5.0.2 crashed once on its first boot after install; starting it again
  worked, and it has not happened since.
- Samsung DeX, VR headset and desktop mode emulation come from Plus and have not been checked
  on this phone.

## Credits

OneAEmu stands on the work of others, and code ported from other forks keeps its authors:

- The original author ([t.me/istratiit_ech](https://t.me/istratiit_ech)), whose emulators are
  the engine of this whole family of projects.
- [uxazu/AEmulator](https://github.com/uxazu/AEmulator), the original AEmulator.
- [drel4/AEmulator-Sunset](https://github.com/drel4/AEmulator-Sunset), the fork AEmulator Plus
  is based on.
- [somerandomusernam2/AEmulator-Plus](https://github.com/somerandomusernam2/AEmulator-Plus) by
  somerandomusername2 and its contributors, the direct base of OneAEmu.
- [afonsocarolas/AEmulator-X](https://github.com/afonsocarolas/AEmulator-X) by carolasa62:
  picture-in-picture, external display and controller vibration.
- [ylh440104/AEmulator-CE](https://github.com/ylh440104/AEmulator-CE) by ylh440104: the data
  guards.
- [poohpiggy/RedMagicEMU](https://github.com/poohpiggy/RedMagicEMU) by poohpiggy: the video
  bridge behind hardware video decoding.
- [dhava-gautama/AEmulator-Plus](https://github.com/dhava-gautama/AEmulator-Plus) by Dhava: the
  GitHub Actions workflow and test fixes.
- [tribalfs](https://github.com/tribalfs) for the One UI libraries, and the
  [OneUIProject icons](https://github.com/OneUIProject/oneui-icons).

The full list of credits is in the README. OneAEmu is licensed under the GPL-3.0.
