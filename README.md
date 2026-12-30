# Guest Wi-Fi Login for Shevery

A [Shevery](https://github.com/HmnDev-Tech/shevery) module that signs your phone in to a guest Wi-Fi when its login page comes back, for example once a day. No root and no extra app.

**It works with one kind of login page:** the Ruckus guest pass page that asks for a single password and nothing else, over plain HTTP. On any other page it stops and doesn't send the password. It only sends a password you already have. Check that whoever runs the network allows automatic login.

## Install
1. In Shevery, find **Guest Wi-Fi Login** in the module catalog, or install `guest-wifi-login.zip` from [Releases](../../releases). Turn it on.
2. In Shevery's module settings, set access mode to **Full access** and turn on **Allow background actions**. That second setting applies to every module you have installed.
3. Connect to the guest Wi-Fi while it is asking for a login, and open the module's page. Tap **Find the login page**, check the details, type the password and save.

After the phone restarts, start Shevery and open its home screen once. Shevery starts modules only from there.

**Before you delete the module**, tap **Turn off and delete password** on its page. Shevery removes only the module's own files, so otherwise the watcher runs until the phone restarts and the saved password stays.

## Updates
Shevery offers an update when `versionCode` in this repository is higher than the one installed. It can take up to 6 hours to notice, unless you refresh the **Catalog** tab. Your setup is kept. Open the module's page once afterwards, so the new version takes over.

## Your password
- It is encrypted with an Android Keystore key and stored in `/data/local/tmp/guest-wifi-login`, which only the shell user and root can read. Anything with shell access (adb, or an app you allow in Shizuku) could still have it decrypted.
- It is sent only to the address you approved, and only over that Wi-Fi. Every redirect is checked first.
- **The login page is not encrypted.** People nearby could read the password when it is sent, and a fake Wi-Fi that copies the name and address could collect it. Don't use the password anywhere else.
- It is never written to the log.

## How it works
`ctl.sh` starts, stops and talks to a small background watcher, `login.dex`, built from `src/`. The watcher sleeps until Android reports a Wi-Fi change or a needed login. It also checks every 15 minutes while the phone is awake, and more often around the expected expiry. It assumes a login lasts 24 hours, but signs in whenever the page returns.

A rejected password isn't sent again until you change it or tap **Log in now**. The password is sent at most five times an hour.

## Tested on
Pixel 9 Pro, Android 17, Shevery 15.0.r1190. It needs Android 12 or later. Other phones are untested.

## Build
`./build.sh` runs the tests, rebuilds `module/login.dex` and writes `dist/guest-wifi-login.zip`. It needs JDK 17 and Android SDK 36, and downloads nothing. `tests/phone.sh` then checks the scripts on a phone connected with adb.

## Licence
[MIT](LICENSE)
