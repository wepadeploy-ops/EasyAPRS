# EasyAPRS

An Android APRS client. It connects to your radio in one of four ways:

- **USB sound card (CM108)**: the phone does the 1200-baud AFSK modem itself, and PTT goes through
  the CM108's GPIO pin. No hardware TNC is needed.
- **Bluetooth KISS TNC**: a Mobilinkd TNC, or a radio with a built-in KISS TNC (for example BTECH
  UV-Pro / VR-N76), over classic Bluetooth
  (Serial Port Profile), or any TNC that follows the [Bluetooth LE KISS standard](https://github.com/hessu/aprs-specs/blob/master/BLE-KISS-API.md).
- **USB KISS TNC**: a TNC or radio with a KISS TNC on USB, or a serial TNC on a USB adapter (CDC-ACM,
  FTDI, CP210x, CH34x or Prolific).
- **KISS over TCP/IP**: Direwolf (KISS port 8001 by default), a network TNC, or a radio that offers
  KISS over Wi-Fi.

| Activity | Messages | Conversation |
|---|---|---|
| <img src="docs/screenshots/activity.png" width="240" alt="Activity tab: radio status, map of heard stations and the station list"> | <img src="docs/screenshots/messages.png" width="240" alt="Messages tab: list of conversations with one unread"> | <img src="docs/screenshots/conversation.png" width="240" alt="A conversation: sent messages marked Delivered, and the replies"> |

| Contacts | Groups | Settings |
|---|---|---|
| <img src="docs/screenshots/contacts.png" width="240" alt="Contacts: saved callsigns and APRS service shortcuts"> | <img src="docs/screenshots/groups.png" width="240" alt="Groups: ANSRVR group with Post and Leave buttons"> | <img src="docs/screenshots/settings.png" width="240" alt="Settings: collapsible sections with the radio interface open"> |

Callsigns, positions and messages in the screenshots are made up. Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors.

```
Android phone ── USB-C OTG ── CM108 interface ──┬─ speaker out → radio mic in   (TX audio)
                                                ├─ mic in      ← radio spkr out (RX audio)
                                                └─ GPIO3 (HID) → PTT
```

Supported sound-card interfaces: anything built on the C-Media CM108/CM108AH/CM119 (USB VID
`0x0D8C`), such as the DMK URI, Digirig Lite and homebrew boards, plus the AIOC (`1209:7388`). For
interfaces without GPIO PTT, choose **VOX / none** in Settings.

## Features

| Tab | What it does |
|---|---|
| **Activity** | Radio status (start/stop, RX level meter, RX/TX indicators, beacon now), an OpenStreetMap view of heard stations and your own position, a station list with distance and bearing (kept for a period you choose), and a raw packet log |
| **Messages** | One-to-one APRS messages with ids, automatic acks, retries with backoff and delivery status. **Contacts**: saved callsigns with name, note, "match any SSID", last heard/distance, show on map, and a notification when a contact is heard. Ready-made contacts for common APRS services. **Groups**: ANSRVR groups with one-tap join/leave/send buttons. Bulletins (BLN0–9): receive and send |
| **Settings** | Collapsible sections: station (callsign/SSID, symbol, comment, path), position beacon (SmartBeaconing, fixed interval, or a fixed position), radio interface (sound card PTT/GPIO, TX delay/tail/level and test TX, or KISS TNC), automatic start, heard-station retention, message retries, and the web page |

Other features:
- **Web page**: manage activity, messages and bulletins from a browser on the same Wi-Fi. It is off
  by default and protected by an 8-digit access code shown in Settings.
- **Automatic start**: when the app opens, when the interface is plugged in, or (through a
  notification) after the phone restarts. Optionally stops when the interface is unplugged.
- Message and contact notifications.

Under the hood:
- **Modem** (`modem/`): Bell 202 AFSK. The demodulator uses windowed correlators, AGC and 7 parallel
  slicers with different mark/space gains (to cope with radio de-emphasis), each with its own DPLL
  and HDLC decoder. The TX side uses NRZI, bit stuffing and CRC-16/X-25.
- **KISS** (`kiss/`): KISS framing, and a TNC connection over Bluetooth SPP, USB serial or TCP that
  reconnects on its own. USB serial uses
  [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android).
- **APRS** (`aprs/`): position reports (uncompressed, compressed, Mic-E), objects, items, status,
  messages, acks/rejs, bulletins and third-party packets. Also the encoder and SmartBeaconing.
- **Radio** (`radio/RadioController.kt`): USB HID PTT, USB audio routing, p-persistent CSMA using
  the demodulator's carrier detect, a 10 s PTT watchdog, beacon scheduling and message delivery.
- **Service**: a foreground service (microphone or connected device, plus location) with a wake
  lock, so the radio keeps running with the screen off.
- **Web** (`web/`, `assets/web/`): a small NanoHTTPD server and a single-page app.

## Download

Test builds are on the [Releases](https://github.com/wepadeploy-ops/EasyAPRS/releases) page. On the
phone, download the `.apk`, open it, and allow your browser to install unknown apps when Android
asks. Android 8.0 or newer is required. Transmitting requires an amateur radio licence.

## Building

Requirements: JDK 17 and Android SDK 35.

```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.21.103-hotspot"   # or your JDK 17
.\gradlew.bat :app:assembleDebug         # APK: app/build/outputs/apk/debug/app-debug.apk
.\gradlew.bat :app:testDebugUnitTest     # unit tests
```

## First use

1. In **Settings → Station**, enter your callsign. Without one, the app is receive-only.
2. In **Settings → Radio interface**, choose how the radio is connected.
3. **Sound card**: plug in the interface and accept the "open EasyAPRS" / USB permission prompt. On
   **Activity**, press **Start**. The status line should show the USB device and "PTT ready". Set
   the radio volume so the level bar peaks around 50–70 % on packets, and never in the red. Use
   **Test TX** to check that PTT keys the radio, and adjust the TX audio level for about 3.5 kHz
   deviation.
4. **Bluetooth KISS**: pair a classic Bluetooth TNC or radio in Android's Bluetooth settings first, then pick
   it from the list. For a Bluetooth LE TNC, tap **Scan for Bluetooth LE** instead; pairing is usually not needed. **USB KISS**: turn on KISS mode on the TNC or radio, plug it in, choose its baud rate and
   accept the USB permission prompt. **KISS over TCP/IP**: enter the host and port. With KISS, the TNC keys the radio and
   sets audio levels itself.

## Status and known limits

- The sound-card path has been used on a phone with a CM108 interface and a radio. KISS over
  USB, classic Bluetooth and TCP/IP is tested with unit tests only so far.
- Bluetooth LE KISS has connected and transmitted with one ESP32-based TNC; receiving is
  not confirmed yet. Devices with their own (non-KISS) Bluetooth LE protocol don't work.
- USB KISS expects the TNC to be in KISS mode already: the app sends no commands to switch it. Don't
  use it with sound-card interfaces that have a serial port (such as the Digirig), because opening
  the port can key the radio.
- The CM108 HID report layout follows Direwolf's (`[0, data, direction mask, 0]`). If PTT does not
  key, try the other GPIO pins.
- When USB audio is plugged in, Android sends *all* phone audio to it. With CM108 PTT that is
  harmless (nothing is transmitted unless PTT is keyed). With VOX, notification sounds can key the
  radio.
- The destination `APZEAP` is in the experimental APZ range. Register a proper tocall before
  public release.
- Map tiles come from openstreetmap.org. Heavy use should switch to a tile provider that allows it.
- The web page uses plain HTTP; only use it on a network you trust.

## Licence

GNU General Public License v3.0 or later. See [LICENSE](LICENSE).
