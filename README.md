# PC Remote

Control a Windows PC from an Android phone over Wi-Fi, the phone's hotspot or Bluetooth.
Mouse, keyboard, number pad, media keys, live screen with touch control, full file access, shared
clipboard, power controls, custom buttons and a notification bar with quick buttons.
File transfers and screen streaming stay on the local link (no mobile data).

## Install
1. **PC:** download `PCRemote.exe` from [the latest release](https://github.com/edward25m/pc-remote/releases/latest) and run it once.
   It installs itself, starts with Windows and sits in the system tray. Click **Yes** on the Windows prompt (it opens the firewall for the app).
   If Windows says "Windows protected your PC", click **More info → Run anyway**.
2. **Phone:** download `PCRemote.apk` from the same page and open it. Allow "install unknown apps" when asked.
3. Put both on the same Wi-Fi (or connect the PC to the phone's hotspot) and open the app. Click **Allow** on the PC the first time.
4. **Bluetooth:** pair the phone with the PC once in Windows Settings → Bluetooth & devices, then pick the PC under Bluetooth in **Switch PC**.

## PotPlayer
While PotPlayer is open on the PC, the Mouse page shows subtitle buttons (search, on/off, slower, faster) in
place of the website buttons. They press PotPlayer's own shortcuts, so set them to match
PotPlayer → Preferences (F5) → Hotkeys, in the phone app under Settings → PotPlayer buttons.

## Website buttons
Left of the ← key on the Mouse page: tap one to open the site in Chrome on the PC, hold it to edit, add, move or
remove. Up to 3 show their names; 4 or 5 become circles with the sites' logos.

## Automatic keyboard
Tapping a text box on the PC with the Mouse page's touchpad opens the phone keyboard; tapping outside it or pressing
Enter closes it. Apps that don't tell Windows about their text boxes (some games) need the keyboard button. Turn it
off in Settings → Keyboard.

## TV remote (Hisense VIDAA)
The **TV remote** tile controls a Hisense VIDAA TV straight from the phone over Wi-Fi (the PC isn't needed):
power, arrows/OK, Home, Back, Menu, volume, channels, playback, numbers, colour keys, inputs and apps.
**⇄ TV** on the Mouse page opens it, and **⇄ PC** on the remote goes back to the laptop; **Mouse** opens a touchpad for the TV.
1. Put the phone on the same Wi-Fi as the TV, open **TV remote** and tap your TV.
2. Type the code the TV shows (only the first time).
3. Newer VIDAA TVs also need Hisense's certificate: install the free **VIDAA** app from the Play Store, then
   **⋮ → TV settings → Get it from the VIDAA app**. Older TVs don't need it.
4. To switch the TV on from the phone, turn on **Wake on LAN / Wake on Wireless Network** in the TV's settings.

## Updates
The phone app: Settings → Update this app (shows the size first) or the blue banner on the home screen.
The PC program: tray icon → Check for updates, or from the phone: Settings → Update the PC program.

Every push to `main` builds both apps on GitHub Actions and publishes a new release.
