# FinPilot for Android

Uses the same server, Google account and data as the website.

## Run it on your phone
1. Start FinPilot on your Mac (Docker, or Spring Boot and Python).
2. On the phone, turn on Developer options and USB debugging, connect the cable and accept the prompt.
3. Open this folder in Android Studio and wait for the sync to finish.
4. In Terminal, let the phone reach your Mac. Repeat this after reconnecting the cable:
   ```sh
   ~/Library/Android/sdk/platform-tools/adb reverse tcp:8080 tcp:8080
   ```
5. Press Run.

The same steps work with an emulator.

## Good to know
- `finpilot.server` in `gradle.properties` is the server address. Anything except localhost must use https.
- Bank SMS is off until you turn it on in Settings. `Sms.kt` decides on the phone which messages may be sent.
- Messages wait on the phone while the server cannot be reached, and are sent later.
- Gmail is off for new users. An administrator allows it per user in the admin portal (`/admin`), then Connect Gmail appears in Settings.
- To sign a phone out remotely, remove it from the list of phones on the website.
