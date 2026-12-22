# Building LanFrame

Plain Java 8 (no lambdas), Android Gradle Plugin 8.5, Gradle 8.7, JDK 17.
`minSdk 19` (Android 4.4), `targetSdk 28`, `compileSdk 34`.
Dependencies: [jcifs-ng](https://github.com/AgNO3/jcifs-ng) (SMB), androidx.multidex and
[Conscrypt](https://github.com/google/conscrypt) (TLS). Conscrypt stays at 2.5.3: newer releases dropped Android 4.4.

`app/src/main/assets/cacert.pem` holds the root certificates used on Android below 10. Refresh it now
and then from a current `certifi` package.

## Linux or WSL (Ubuntu)
```sh
bash scripts/wsl-setup.sh     # JDK 17, Android SDK, Gradle (once)
bash scripts/build.sh         # -> dist/lanframe-debug.apk
```

On Windows a separate, disposable WSL distribution keeps the toolchain isolated:
```powershell
wsl --install -d Ubuntu-24.04 --name lanframe-build   # create
wsl -d lanframe-build                                 # open a shell, then run the commands above
wsl --unregister lanframe-build                       # delete everything
```

## Install on a device
```sh
adb install -r dist/lanframe-debug.apk
adb shell am start -n app.lanframe/.MainActivity
```
On Windows: `scripts\deploy.cmd` (uses `C:\platform-tools\adb.exe`, override with `set ADB=...`).

Logs: `adb logcat -s lanframe` (also written to the app's files directory, `lanframe.log`).

## Release builds
Release APKs must always be signed with the **same key**, otherwise users cannot update.
Create the key once and keep it (and its passwords) backed up outside the repository:
```sh
keytool -genkeypair -v -keystore ~/keys/lanframe-release.jks -alias lanframe \
        -keyalg RSA -keysize 4096 -validity 10000
```
Then create `keystore.properties` in the project root (ignored by git):
```properties
storeFile=/home/you/keys/lanframe-release.jks
storePassword=...
keyAlias=lanframe
keyPassword=...
```
and build:
```sh
bash scripts/build.sh release   # -> dist/lanframe-<version>.apk
```

## Project layout
| Path | Content |
|---|---|
| `app/src/main/java/app/lanframe/` | all code (`MainActivity` = frame, `SettingsActivity` = settings) |
| `app/src/main/res/values/` | English texts (default) |
| `app/src/main/res/values-ro/` | Romanian texts |
| `scripts/` | setup, build and deploy scripts |
| `docs/` | this documentation and the GitHub Pages site |

New user-visible texts go into both `values/strings.xml` and `values-ro/strings.xml` with the same key.
