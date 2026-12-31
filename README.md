# OWO DROP

**Send files offline at full speed: phone to phone, phone to iPhone, phone to laptop. No data, no ads, no account, and the other side doesn't even need the app.**

Part of the **OWO** family, alongside [OWO Planner](https://github.com/StarScientist7/owo-planner), [OWO TIK](https://github.com/StarScientist7/owo-tik), [OWO Buzz](https://github.com/StarScientist7/owo-buzz), [OWO Volt](https://github.com/StarScientist7/owo-volt), [OWO Sentinel](https://github.com/StarScientist7/owo-sentinel), and the desktop [OWO Match Centre](https://github.com/StarScientist7/DLS-match-centre).

<p align="center">
  <img src="docs/screens/home.png" width="30%">&nbsp;&nbsp;<img src="docs/screens/radar.png" width="30%">&nbsp;&nbsp;<img src="docs/screens/night.png" width="30%">
</p>

## What it does

### 📦 Drop
Tap **Drop** and a radar shows who nearby has OWO DROP open. Tap them, pick photos, videos, music, documents or whole apps, and they fly once the other person says yes. OWO DROP makes a private Wi-Fi network straight from your phone (5 GHz when your phone can).

- **From any app:** select files in your gallery, WhatsApp or Files, tap **Share**, then **OWO DROP**. You land on the radar with them in hand. Links and text go as a note. Whatever doesn't land waits on the home screen for up to a day, until you drop it or tap ✕.
- **Another phone with OWO DROP:** open it or tap **Catch**, then say yes. Not on the radar? Scan the QR code instead.
- **iPhone, laptop or any phone without the app:** scan the QR with the camera to join the network, then open the page it shows. Files download in the browser, one by one or all in one zip. They can send files back to you from that same page.
- Your phone stays on its normal Wi-Fi while dropping, and no mobile data is used.
- Big files pick up where they stopped if the connection drops.

### 🕘 History
Everything you sent and caught, by person and day. Search it, open it, or tick files to drop them again. It stays on your phone.

### 🎉 Party Drop
Everyone at the party, wedding or trip throws their pictures into **one shared album**, at full quality and with no internet. Guests join with the app or just a browser, see everyone's pictures as they land, and tap **Get all** to take the whole album home. The host gets every picture in `Pictures/OWO DROP/<party name>`.

### ✈️ Send the app itself
Your friend doesn't have OWO DROP? Android visitors to the sharing page get a **Get app** button that downloads it from your phone, with no internet. The paper plane on the home screen can also send the app itself, so nobody has to burn data downloading it.

### 🛩 Meet OWO
A little pilot in goggles and a red scarf flies around the sky on the home screen. He skywrites, loops, drops crates on the Drop card, refuels on the Catch card, tows a banner and naps on a cloud at night. He flies faster the faster your files move. Tap him to make him loop, or grab him and fly him yourself.

### Also
- **Widgets:** *Catch* (one tap opens the scanner) and *Data saved* (how much OWO DROP has moved without touching your bundle)
- **Day flight / night flight:** follows your phone's light or dark mode (a starry night sky, with OWO's nav lights on)
- **A short tour** on first open
- **Updates itself:** when a new version is out, it offers it in the app. On free Wi-Fi it downloads it in the background, so installing is one tap
- **Back up & restore** your stats to a new phone

## Why it's fast and private

The two devices talk directly over a **Wi-Fi Direct** network that OWO DROP creates, protected with a WPA2 password. Tap a friend on the radar and that password is random, and only their phone gets it. Joining by code uses an easy one you can say out loud (owo-drop plus your phone's name), so DROP asks you **Let them in?** before anyone sees even a file name. Files never go through the internet or any server, and the sharing page only answers on that private network. On 5 GHz, a phone-to-laptop test moved a 500 MB file in about 25 seconds (~20 MB/s).

## Install

1. Download the APK from **[Releases](../../releases)**. Android 10+.
2. Open OWO DROP and allow **Nearby devices** (or Location on Android 10–12; Android needs it to make Wi-Fi networks, OWO DROP never reads your location), **Camera** (to scan QR codes) and **Notifications**. The first time you pick photos, videos or music it asks to see those too, so the picker works offline.

## Build

```bash
git clone https://github.com/StarScientist7/owo-drop && cd owo-drop
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
JAVA_HOME=/path/to/jdk-17 ./gradlew assembleDebug
```

## Credits & notices

- **Font:** [Fredoka](https://github.com/hafontia/Fredoka-One) by the Fredoka Project Authors (SIL Open Font Licence 1.1, see `app/src/main/assets/fonts/OFL.txt`).
- **QR scanning:** [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded) (Apache 2.0).

## Privacy

Your files go straight from your phone to the other device and nowhere else. No account, no ads, no location tracking.

So the developer can see how many phones use OWO DROP (right now, and ever), the app sends a few **anonymous** numbers to the OWO stats server (Google Firebase):

- a random ID made on first launch (not linked to your name, number, Google account or phone serial)
- once a day: the app version, your country (from the mobile network or SIM, not GPS), phone model, Android version, how many times you opened the app, and how many drops finished that day
- while the app is on screen: a tiny "I'm here" ping every 3 seconds, so the live count stays accurate (nothing when the app is closed)

File names and file contents are never sent. Only the developer can read these numbers.

## Support OWO ♥

OWO apps are free, with no ads, made by one person. If one of them made your day easier, a small tip helps keep them coming.

A worldwide tip jar is on its way ☕ Until then, the kindest tip is free: share OWO with a friend.

## Licence

**GNU GPL v3.0**. See [LICENSE](LICENSE).
