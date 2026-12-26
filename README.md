# DT Messages

A free SMS app for Android that sorts your messages on the phone. No ads, no account, no tracking.

- Tabs for personal messages, transactions, codes, bills, travel, orders and offers
- One-time codes with a copy button, and warnings about scam messages
- Reminders for bills and trips, and a small page with your account balances
- Two SIMs, scheduled messages, picture messages, blocking, a recycle bin and an app lock
- Ten languages: English, Hindi, Marathi, Gujarati, Tamil, Telugu, Bengali, Kannada, Malayalam and Punjabi
- Backup to a file on your phone, with a password if you want one

Rules written in Kotlin and a small AI model read the messages. Both run on the phone. See the [privacy policy](PRIVACY.md).

## Build

You need JDK 21 or newer to start Gradle, and the Android SDK 37.1. Gradle downloads the JDKs it uses itself.

```sh
./gradlew :app:assembleDebug
./gradlew :core:intel:test :core:ai:testDebugUnitTest
```

`-Pmessages.model=off` builds the app without the AI model. The backup to Google Drive needs your own Google Cloud client: put `drive.clientId=…` in `local.properties`. Without it the app does not offer that backup and has no internet permission.

Some comments point to working notes and scripts that are not in this repository. All messages, names and numbers in the tests are invented.

## Licence

The code is under the [GNU General Public License 3.0](LICENSE), with this additional permission under its section 7: you may combine the app with Google Play services libraries and with the AI model in this repository, and pass on the result. The terms of the GPL apply to everything else in it.

Google Play services (`play-services-auth`) is not free software. Only the optional Google Drive backup uses it.

The AI model in `ml/v10/pack` and `ml/v10/pack-test` is not under the GPL. It is a changed version of Gemma 3 270M, and Google's Gemma Terms of Use apply to it: see `Notice`, `Modifications.txt` and `Gemma-Terms.html` in those folders. Gemma is provided under and subject to the Gemma Terms of Use found at gemma.ai/resources/terms.

Fonts and the symbols of the settings have their own licences: see `core/design/src/main/res/raw`. The category pictures come from Dhananjay Tech's own app SpendSense and are under the GPL here.
