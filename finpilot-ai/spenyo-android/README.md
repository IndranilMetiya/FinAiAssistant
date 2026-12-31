# Spenyo for Android

The public expense tracker, planned for Google Play as `com.spenyo.app`. It works without a server: PDF statements and bank messages are read on the phone, and everything stays there. Needs Android 8 or later.

It is separate from [finpilot-android](../finpilot-android/README.md), which shows the data of the FinPilot server. Both can be installed.

## Run it
1. In Android Studio choose Open and select this `spenyo-android` folder.
2. Connect a phone with USB debugging on, or start an emulator.
3. Press Run.

## What it does now
- Asks for bank SMS and for Google sign-in on the first start. Both can be skipped and turned on later in Settings.
- Reads PDF statements of bank accounts and credit cards, also locked ones. Account rows are added only when the running balance confirms them.
- Reads bank SMS by itself once the user agrees (`Sms.kt`), also when the app is closed. It starts at the beginning of the month; the last 6 months can be read with a button. The text of a message is never kept or sent.
- Reads a pasted bank message, and takes payments added by hand.
- Review, known stores, Overview, All time, Activity and charts, as in FinPilot Local for iPhone.
- Suggests a category for well-known stores (`CommonStores.kt`).
- Saves and restores a backup file. The file is not encrypted.

- Saves by itself to a hidden folder in the user's own Google Drive (`Drive.kt`), about 10 minutes after a change and when there is internet. This is the only use of the internet. It needs the setup below.

Not built yet: ads, privacy policy, signed release.

## Google Drive setup, once
Only the owner of the app does this. Users just press Connect Google Drive and choose their Google account.

Free. Nothing from it goes into the code: Google recognises the app by its ID and signing key.

1. In [Google Cloud](https://console.cloud.google.com) make a project named Spenyo, and enable the **Google Drive API** in it.
2. Fill in the consent screen (Google Auth Platform): audience External, and under Data access add the scope `https://www.googleapis.com/auth/drive.appdata`. Then under Audience press **Publish app**, so that every Google account can connect. While it is in testing only listed test users can, and Google ends their permission after 7 days.
3. Under Clients create one of type **Android**, with package name `com.spenyo.app` and the SHA-1 of the signing key. For a build made on this computer:
   ```sh
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android | grep SHA1
   ```
4. In the app: Settings > Connect Google Drive.

Each computer that builds the app has its own debug key, and Google Play signs with another one. Each needs its own Android client.

## Before Google Play
`READ_SMS` and `RECEIVE_SMS` need Google's approval: fill in the Permissions Declaration Form in Play Console as "SMS-based money management", with a video of the feature. The store text must name it as a main feature, and the privacy policy and Data safety answers must match it. See [Google's rules](https://support.google.com/googleplay/android-developer/answer/10208820).

## Rules
`SmsReader.kt` and `StatementReader.kt` are the Kotlin copies of the rules in `ai-service`. After changing one, change the others and run `make-examples.py` in [finpilot-ios-local](../finpilot-ios-local/README.md). The tests here read the same example files.

Amounts are stored as whole paise in `spenyo.json`. Once people use the app, never change the meaning of a field in it: add a new `format` and convert the old one.

## Tests
```sh
./gradlew :app:testDebugUnitTest            # on this computer
./gradlew :app:connectedDebugAndroidTest    # on a phone or emulator, also with real PDF files. This removes the app and its data from that device.
```
