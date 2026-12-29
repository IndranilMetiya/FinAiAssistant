# FinPilot Local for iPhone

FinPilot without a server. It reads bank messages and PDF statements on the iPhone and keeps everything there: no account, no internet, no hosting. Needs iOS 17.4 or later.

It is a separate app from [finpilot-ios](../finpilot-ios/README.md), which shows the same data as the website. Both can be installed. They do not share data.

## Put it on your iPhone (free)
1. Open `FinPilotLocal.xcodeproj` in Xcode.
2. In Xcode, open Settings > Accounts and add your Apple Account.
3. Select the FinPilotLocal project, the FinPilotLocal target, then Signing & Capabilities. Choose your team. If the bundle identifier is taken, change it once, for example to `com.yourname.finpilotlocal`, and keep it.
4. Connect the iPhone, choose it at the top and press Run. Turn on Developer Mode on the iPhone when asked.
5. If the iPhone says the developer is not trusted: Settings > General > VPN & Device Management > your Apple Account > Trust.

With a free Apple Account the app stops opening after 7 days. Connect the iPhone and press Run again. Your payments stay, as long as you do not delete the app or change the bundle identifier.

## Add bank messages
iOS does not let apps read messages. Both ways are in the app's Settings:
- Paste one.
- Let the Shortcuts app pass them on with the "Add bank message" action. The steps are in the app.

## Add a statement
For accounts without SMS, or for older payments: Settings > PDF statement > Choose PDF. If the file is locked, enter the password the bank gives in its email.
- Bank account rows are added only when the running balance confirms them. The others are listed so that you can add them by hand.
- Payments you already have from an SMS or an earlier statement are not added again.
- The file, its password and its text are not kept. Scanned images cannot be read.

## Good to know
- Deleting the app deletes your payments. Save a backup in Settings now and then. The backup file is not encrypted.
- Gmail needs the server, so it is not in this app.
- `SmsReader.swift` and `StatementReader.swift` are the Swift copies of the rules in `ai-service/sms_parser.py`, `statement_parser.py` and `card_statement_parser.py`. After changing one, change the other, run `make-examples.py` and run the tests in Xcode (Product > Test).
