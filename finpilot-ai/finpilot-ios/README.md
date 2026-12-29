# FinPilot for iPhone

Uses the same server, Google account and data as the website. Needs iOS 17.4 or later.

## Run it in the simulator
1. Start FinPilot on your Mac (Docker, or Spring Boot and Python).
2. Open `FinPilot.xcodeproj` in Xcode.
3. Choose an iPhone simulator at the top and press Run. The simulator reaches `localhost:8080` by itself.

## Run it on your iPhone
An iPhone cannot reach `localhost` on your Mac, so this needs an https address. [docker/ONLINE.md](../docker/ONLINE.md) shows how to get one.
1. Set that address in `Config.xcconfig`, keeping the `$()`: `FINPILOT_SERVER = https:/$()/your-address`
2. In Xcode, open Settings > Accounts and add your Apple Account.
3. Select the FinPilot project, then Signing & Capabilities, and choose your team. If the bundle identifier is taken, change it.
4. Connect the iPhone, turn on Developer Mode when asked, and press Run.

With a free Apple Account the app stops opening after 7 days. Press Run again to renew it.

## Share it with friends
Apple does not let an iPhone app be passed on as a file. There are two ways:

**Free: Home Screen website.** Your friend opens your address in Safari, then Share > Add to Home Screen. It has everything the website has. Bank messages can be pasted, or sent by a shortcut:
1. On the website, under Bank messages (SMS), add a phone and copy its token.
2. In the Shortcuts app, open Automation, add one for Message, and set "Message Contains" to a word your bank uses, such as `debited`. Choose Run Immediately.
3. Add the action "Get Contents of URL" with the address `https://your-address/api/v1/ingest/sms`, method POST.
4. Under Headers, add `Authorization` with the value `Bearer ` followed by the token.
5. Under Request Body, choose JSON and add a text field `body` with the value Shortcut Input.

**The app, with TestFlight.** This needs the paid Apple Developer Program.
1. In Xcode, choose your paid team, then Any iOS Device at the top.
2. Product > Archive, then Distribute App > TestFlight & App Store.
3. In App Store Connect, open TestFlight and add your friends. They install Apple's TestFlight app and accept the invitation.
4. A build stops working after 90 days. Upload a new one before that, with a higher build number.

## Bank messages
iOS does not let apps read messages. There are two ways to add them, both in Settings:
- Paste one.
- Let the Shortcuts app pass them on with the "Add bank message" action. The steps are in the app.

`BankMessages.swift` decides on the phone which messages may be sent. Messages that could not be sent wait on the phone.

## Good to know
- Gmail is off for new users. An administrator allows it per user in the admin portal (`/admin`).
- To sign an iPhone out remotely, remove it from the list of phones on the website.
