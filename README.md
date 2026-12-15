# Goblins

The Android client currently opens a single Compose screen without connecting
to a Server. It requires Android 16 (API 36) or newer and targets API 36.

## Build and run JVM tests

From the repository root on x86_64 Linux with Nix flakes enabled, run

```sh
nix develop .#build
./gradlew :app:assembleMockDebug :app:assembleRealDebug :app:assembleRealRelease
./gradlew test
```

Both development shells provide Python 3 for [Host RPC generation](protocol/README.md),
JDK 21, the Android SDK and a Nix-compatible
AAPT2. The Gradle wrapper pins Gradle and checks its distribution checksum.
Gradle needs network access on the first build.

The real application ID and Kotlin namespace are `io.github.hansffu.goblins`.
The mock app adds `.mock` to the application ID so the two debug apps can
coexist with separate data. Only mockDebug depends on `:fake-server`.
There is no mockRelease variant. The realRelease APK is unsigned.

## Run on an emulator

Use a graphical session and access to
`/dev/kvm` for the emulator. The flake enables unfree packages and accepts the
Android SDK license. The first run downloads several GB including the Google
APIs image for Android 16.

Start the emulator in one terminal from the project root.

```sh
nix develop -c ./emulator.sh
```

The script creates a Pixel 6 virtual device named `Goblins_API_36` on first use.
It requires KVM by default (`-accel on`). Check availability with
`nix develop -c emulator -accel-check`. An explicit `-accel` option overrides the default.

Once the home screen appears, run `nix develop` in a second terminal from the
project root. With only one emulator running, choose either debug app.

### Goblins Mock

```sh
./gradlew :app:assembleMockDebug
adb -e install -r app/build/outputs/apk/mock/debug/app-mock-debug.apk
adb -e shell am start -n io.github.hansffu.goblins.mock/io.github.hansffu.goblins.MainActivity
```

### Goblins

```sh
./gradlew :app:assembleRealDebug
adb -e install -r app/build/outputs/apk/real/debug/app-real-debug.apk
adb -e shell am start -n io.github.hansffu.goblins/.MainActivity
```

### Compose smoke test

With the emulator running and no other devices connected, run

```sh
./gradlew :app:connectedMockDebugAndroidTest
```

The test launches the Activity and checks the title on the start screen.
Close the emulator window to stop it. In a Goblins raid, coordinate emulator
use through the dedicated owner described in [AGENTS.md](AGENTS.md).
