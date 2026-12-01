# Maily

A minimal, Notion Mail–style email client for Android (Kotlin + Jetpack Compose).

- **Multiple accounts**: Gmail via Google sign-in (OAuth), or any IMAP/SMTP server (Gmail app password, iCloud, Yahoo, Fastmail, custom). There's a unified inbox with a filter chip per account.
- **Triage mode**: one email per card. **Swipe left = delete** (moves it to Trash), **swipe right = skip**, **swipe up = move to a folder** (colored folder chips; on Gmail, folders are labels, and you can create a new one from the sheet). Buttons do the same, and every delete can be undone for 4 seconds.
- **Inbox list**: swipe left to delete, swipe right to toggle read/unread.
- **One-tap unsubscribe**: reads the `List-Unsubscribe` header and opens the link in your browser. If the sender only offers email unsubscribe, the app asks, then sends it for you. If there's no header, it looks for an "unsubscribe" link in the body.
- Reader (HTML, with links opening in the browser), reply and compose over SMTP. Passwords are encrypted with the Android Keystore.

## 0. Install with Obtainium

In Obtainium, tap **Add App**, enter `https://github.com/bara-bba/maily` and install. Every push to `main` publishes a new release, which Obtainium offers as an update.

## 1. Build the APK (GitHub Actions)

```bash
gh run watch -R bara-bba/maily                    # wait for "Build APK"
gh run download -R bara-bba/maily -n Maily-apk    # → app-release.apk
adb install app-release.apk       # or copy it to the phone
```

The workflow log also prints the APK's signing **SHA-1**.

Local build (Android Studio, or a machine with the Android SDK): `./gradlew assembleRelease`.

## 2. IMAP/SMTP accounts: nothing to set up

In the app, go to **Accounts → Add IMAP / SMTP account**, pick a preset, then enter your email and password.
For Gmail without OAuth, turn on 2-Step Verification and use an app password from <https://myaccount.google.com/apppasswords>.

## 3. Gmail with Google sign-in: one-time Google Cloud setup

Android OAuth needs a client registered with this app's package name and signing key. There is no client secret.

1. Go to <https://console.cloud.google.com/>, create a project (for example, "Maily").
2. **APIs & Services → Library → Gmail API → Enable**.
3. **OAuth consent screen** (Google Auth Platform):
   - User type: **External**. Fill in the app name and your email.
   - **Data access / Scopes**: add `https://mail.google.com/`.
   - **Audience → Test users**: add every Gmail address you'll sign in with.
   - Leave it in **Testing**, which is fine for personal use.
4. **Clients → Create client → Android**:
   - Package name: `app.swipemail`
   - SHA-1: `0A:06:A0:B8:43:CD:E5:D6:D7:13:25:03:A9:E3:8B:85:CA:B2:DD:9D`
     (the release key stored in the repo's `SIGNING_*` secrets. The workflow log prints it on every build.)
5. In the app, go to **Accounts → Add Gmail with Google sign-in**. Pick the account and allow access.

Notes:
- While the consent screen is in Testing, Google may ask you to approve again every ~7 days. The app shows "Google needs you to sign in again" and opens the consent screen.
- Error `DEVELOPER_ERROR` / code 10 means the package name or SHA-1 doesn't match the Android client.

## Signing key

The repo includes a dev keystore (`app/swipemail-dev.jks`, password `swipemail`) so that every CI build has the same SHA-1. **If the repo is public**, replace it with your own key and add these repository secrets:

```bash
keytool -genkeypair -keystore my.jks -alias swipemail -keyalg RSA -keysize 2048 -validity 10000
gh secret set SIGNING_KEYSTORE_B64 < <(base64 -w0 my.jks)
gh secret set SIGNING_PASSWORD     # store + key password
gh secret set SIGNING_ALIAS --body swipemail
```

Then register the new SHA-1 (`keytool -list -v -keystore my.jks`) in the Android OAuth client.

## Project layout

```
app/src/main/java/app/swipemail/
  MainActivity.kt          navigation, snackbar/undo, Google consent launcher
  data/Account.kt          account model, colors, server presets
  data/AccountStore.kt     JSON accounts + Keystore-encrypted secrets
  mail/MailClient.kt       IMAP fetch/body/delete-to-Trash, SMTP send (XOAUTH2 or password)
  mail/GoogleAuth.kt       Play services AuthorizationClient → access token
  mail/Unsubscribe.kt      List-Unsubscribe + body-link parsing
  ui/                      Inbox, Triage (swipe deck), Reader, Compose, Accounts
```

## Known limits (v0.1)

- Inbox only, latest 60 messages per account, refreshed on pull. There's no push or background sync yet.
- "Skip" only lasts for the current session. Restarting the app brings skipped mail back into the deck.
- Attachments aren't shown. Inline `cid:` images are.
