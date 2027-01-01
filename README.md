# Goblins

The Android client connects to Goblins Servers over SSH. It requires Android
16 (API 36) or newer and targets API 36.

## Connect over built-in Tailscale

In **Add Host**, choose **Sign in to Tailscale**. Complete authorization in
your browser and return to Goblins. If device approval is enabled, approve
the new Goblins device in Tailscale. Select a computer, enter the SSH user,
and choose Tailscale SSH or a phone key. Test the connection and compare the
full fingerprint against a trusted copy for that SSH endpoint before saving.
Repeat **Add Host** for other computers on the same account.

Goblins joins as its own device and resolves names internally. The phone's
VPN and DNS settings can stay unchanged. The tailnet must allow this device
to reach TCP port 22. Tailscale SSH requires a policy allowing noninteractive
sign-in. The remote account needs `goblins rpc --stdio` on its SSH path.

Existing Hosts and manually entered addresses continue using the phone's
network. To move a Host, sign in, then use **Manage access → Edit → Choose
a Tailscale computer** and retest. The saved fingerprint still has to match.
Signing out disconnects all built-in Tailscale Hosts and preserves their
entries. To revoke a lost phone's access, remove the Goblins device from
Tailscale and revoke any phone keys on the Hosts.

## Use a Goblin’s chat

For a running Goblin configured with `protocol = "acp"`, tap **Chat**.
Only one viewer can be attached. **Detach and open** moves the chat here.
Scroll up for earlier turns. Tap a work summary to see individual calls,
then tap a call to load its output. Expand **Earlier background work** to
read previous replies.

Subagents appear in the same work summary as tool calls. Tap one to read
its conversation in place, or **Open full screen**. While subagents run, a
**Running** bar above the message box lists them. Permissions and questions
stay visible there too. **Stop** appears only for a subagent that supports
it, and leaves the parent and other subagents running.

Tap **+** to choose a photo or file, take a photo, or paste an image.
Uploads start immediately. Chat shrinks large photos and accepts other
files up to 20 MiB. **Send** includes the uploaded paths as `@` mentions.
Removing an attachment from a draft leaves any completed upload in the
Goblin’s private `/tmp` until the Goblin stops.

**Send** queues messages during work. **Send all now** steers with the
whole queue and leaves the draft alone. **Interrupt** cancels the turn
and puts the queued text after your draft. **Continue** resumes a paused
queue. Questions and permissions appear directly in the chat.

Turning off the screen or opening a picker or camera from Chat keeps Chat
attached for up to five minutes. Return within that time to continue with
the same draft. After five minutes Chat
detaches and reconnects on return if the Goblin is free. Chat temporarily
uses the connection service without changing your **Keep connected** setting.

Leaving Chat or switching apps detaches immediately. Detaching discards
the local draft and unfinished forms. The Goblin continues running.
On connection loss the draft stays visible. **Reattach** and check the
transcript and queue before sending again. The phone never resends
automatically.

Sandbox images load through a separate, session-pinned SSH channel.
Web images load only on tap. Previews accept PNG, JPEG and WebP up to
4 MiB, 4096 pixels per side and 8 megapixels.

## Use a Goblin’s terminal

Open a running Goblin and tap **Terminal** for its main terminal. If it is open somewhere
else, **Cancel** leaves that client connected. **Detach and open**
requests one detach and attaches here when free. Cancelling after
confirmation stops the phone from attaching, though the other client
may already have been detached. The app uses the existing SSH connection
to run `goblins attach` with the exact session ID, `--instance`,
`--snapshot` and `--size`. The Host must support that command and
libghostty-vt 1.1.0 snapshots. Opening the terminal changes its size.

Use the arrows and Enter to answer a prompt, or tap the grid to type.
Drag down to read earlier output and up to return. In fullscreen apps that
request mouse tracking, swipes send wheel events. In a regular shell,
swipes scroll local history. Swipe left over the Esc and Tab keys to reveal
Ctrl, PgUp and PgDn. Try the page keys if a fullscreen app ignores swipes.

Opening the keyboard leaves the remote grid size alone. Drag down to
see rows hidden above it. Rotation and font changes resize the terminal.

Back hides the keyboard first. Leaving the Terminal or backgrounding the
app immediately releases the phone’s attachment and keeps the Goblin
running. On return the phone reconnects automatically if the Terminal is
free. If another client took it, the app returns to the Goblin screen.
After a connection loss, check the last input before using **Reattach**.

### Shared terminals

On a running Goblin’s screen, look between **Open** and **Resolved**.
Tap a terminal to open it or **+ New** to start a shell in the sandbox.
A name is optional. Check the ID beside the label to distinguish two shells.
**By you** includes shells opened from Emacs. The Goblin can read and type
in shared terminals. Avoid passwords and other secrets. A recent line can
appear in the list when you return.

**Open elsewhere** means another client is attached. **Cancel** leaves it
alone. **Detach and open** asks it to release the terminal. To switch,
go back and choose another row. Back and **Detach** leave the program
running. **Close terminal…** ends the program and its children after
confirmation, even if the Goblin started it. Main has no Close action.
Each Goblin can have up to 16 shared terminals.

If the connection drops, check the last input when the phone reconnects.
Input is never replayed. If creating a shell was interrupted, check the
refreshed list before starting another. Once the Server confirms a program
has exited, **Ended** keeps the last screen visible until you leave.
The phone does not save or recreate terminals after a Server restart.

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
The first APK build needs network access. [build-vt.py](app/build-vt.py)
downloads checksum-pinned libghostty-vt 1.1.0 sources and dependencies,
Zig 0.17.0 and the Android NDK r28c archive (about 750 MiB total).
It caches the tools and Android sysroot in `.gradle/goblinvt`, then
builds the JNI library for arm64-v8a and x86_64. Gradle’s `--offline`
flag only controls Gradle dependency resolution.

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
