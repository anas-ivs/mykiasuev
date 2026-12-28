<img src="docs/icon.png" width="96" alt="myKiasuEV icon">

# myKiasuEV

[![Downloads](https://img.shields.io/github/downloads/anas-ivs/mykiasuev/mykiasuev.apk?displayAssetName=false&label=downloads&color=34d18f)](https://github.com/anas-ivs/mykiasuev/releases/latest)

**Semua nak tahu.** Live car data for EVs on the E-GMP platform, on an Android phone, tablet, car screen or AI box.

![Drive screen with sample data](docs/drive.png)

It reads the car through a Bluetooth OBD adapter. It only asks for readings and has no controls for the car.

## Download

Get `mykiasuev.apk` from the [latest release](https://github.com/anas-ivs/mykiasuev/releases/latest). After that, the app can update itself: **Car, Settings, Update, Check**.

It isn't on the Play Store, so Android will ask you to allow the install.

## What you need

- **Kia EV6 or Hyundai Ioniq 5.** Proven on one EV6 AWD. The Ioniq 5 shares its platform but is not confirmed yet. EV9 and Ioniq 6 can be selected but are untested.
- **Android 8 or newer.** There is no iPhone version.
- **A Bluetooth OBD adapter.** OBDLink CX is proven. Other ELM327 types, Bluetooth LE or Classic, may work.

## Set up

Do this with the car parked and switched on.

1. Plug the adapter into the car's OBD port. Close other apps that use it, such as Torque or Car Scanner.
2. Install the app, agree to the terms, then allow Location. On Android 12 or newer, also allow Nearby devices. Android needs these to find the adapter.
3. Go to **Car, Settings, Adapter**, press Search, then Use beside your adapter.
4. Go to **Car, Settings, General** and pick your car.
5. Optional, on a car screen or AI box: allow **Display over other apps** in the device's settings, so the app can open at power-on.

> [!WARNING]
> **Test auto-close before you rely on it.** In 0.2 it has not been tested in a car yet. Switch the car off, stay nearby and watch. The app should count down and close after about five minutes. If it doesn't, unplug the adapter. An app that keeps talking to a parked car can drain the 12 V battery.

## What it shows

- **Drive:** power, torque and efficiency, live and over the last five minutes
- **Charge:** power, pack voltage and current, with a saved curve for every session
- **Trips:** energy use, battery on arrival, and what is lost while parked
- **Car:** tyres, 12 V battery, cells, temperature and battery health, each with its own graph
- **Split screen** beside another app, on car screens
- **Phone view:** scan a code to see the car on a phone on the same Wi-Fi

## Home Assistant

Uploads are off until you enter your own address in **Car, Settings, Upload**. The app then sends readings every 20 seconds as a web request, in the same form as Torque Pro's web upload. Use an `https://` address if it leaves your home network, because the request includes your location.

## Report a result

Use **Car, Settings, Adapter, Share result** in the app and paste it into a [new issue](https://github.com/anas-ivs/mykiasuev/issues). It holds no location, addresses, VIN or odometer reading. Issues are public.

## Build it yourself

You need Windows, PowerShell 7, JDK 17 and the Android SDK (platform 30 and build-tools 34).

```powershell
pwsh app/build.ps1
```

The first build makes its own signing key in `app/signing`. An app signed with your key can't update one downloaded from here, so uninstall that one first.

## Privacy, licence and credits

- [Privacy](PRIVACY.md)
- [Credits and licences](CREDITS.md)

Hobby project, given as it is, with no warranty. Not made or endorsed by Kia or Hyundai. Built with Claude Code.
