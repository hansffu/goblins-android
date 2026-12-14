# Goblins

A Kotlin Android starter with one activity and an XML layout. It targets API 35
and supports Android 8.0 and newer. Replace the placeholder package
`com.example.goblins` before publishing.

## Run on an emulator

Use x86_64 Linux with Nix flakes enabled, a graphical session and access to
`/dev/kvm` for the emulator. The flake enables unfree packages and accepts the
Android SDK license. The first run downloads several GB including the Google
APIs image. Gradle also needs network access on the first build.

Start the emulator in one terminal from the project root.

```sh
nix develop -c ./emulator.sh
```

The script creates a Pixel 6 virtual device named `Goblins_API_35` on first use.
It requires KVM by default (`-accel on`). Check availability with
`nix develop -c emulator -accel-check`. An explicit `-accel` option overrides the default.

Once the home screen appears, run these commands in a second terminal with
only one emulator running.

```sh
nix develop
./gradlew assembleDebug
adb -e install -r app/build/outputs/apk/debug/app-debug.apk
adb -e shell am start -n com.example.goblins/.MainActivity
```

Repeat the last three commands after editing the app. Close the emulator
window to stop it.

## Build without the emulator

```sh
nix develop .#build -c ./gradlew assembleDebug
```

Both shells provide JDK 21, the Android SDK and a Nix-compatible AAPT2.
The Gradle wrapper pins Gradle and checks its distribution checksum.
