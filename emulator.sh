#!/bin/sh
set -eu

avd=Goblins_API_35
if ! emulator -list-avds | grep -Fx "$avd" >/dev/null; then
    printf "no\n" | avdmanager create avd --name "$avd" --device pixel_6 \
        --package 'system-images;android-35;google_apis;x86_64'
fi

exec emulator -avd "$avd" "$@"
