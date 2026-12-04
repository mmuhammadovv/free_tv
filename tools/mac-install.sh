#!/usr/bin/env bash
# Free My TV on a Mac: installs what's missing (Homebrew's JDK 17, Android command-line tools, adb), builds the APK
# and installs it on the TV over the network.
#
#   tools/mac-install.sh               # tools and the build only
#   tools/mac-install.sh 192.168.1.50  # ... and install on the TV at that address
#
# The TMDB key is yours: paste it after tmdb_key= in config.properties yourself (this script never asks for it).
set -euo pipefail
cd "$(dirname "$0")/.."

say() { printf '\n\033[1m%s\033[0m\n' "$*"; }

[ "$(uname)" = Darwin ] || { echo "This script is for macOS. On Linux and Windows, see CLAUDE.md (Installing it)."; exit 1; }

# --- Homebrew
if ! command -v brew >/dev/null 2>&1; then
  say "Homebrew isn't installed. Install it from https://brew.sh (one command), then run this script again."
  exit 1
fi
BREW="$(brew --prefix)"

# --- JDK 17
if ! /usr/libexec/java_home -v 17 >/dev/null 2>&1; then
  say "Installing JDK 17 (Temurin)..."
  brew install --cask temurin@17
fi
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export PATH="$JAVA_HOME/bin:$PATH"

# --- Android command-line tools and adb
if [ ! -d "$BREW/share/android-commandlinetools" ]; then
  say "Installing the Android command-line tools..."
  brew install --cask android-commandlinetools
fi
if ! command -v adb >/dev/null 2>&1; then
  say "Installing adb (Android platform tools)..."
  brew install --cask android-platform-tools
fi
export ANDROID_HOME="$BREW/share/android-commandlinetools"
SDKMANAGER="$(command -v sdkmanager || echo "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager")"
if [ ! -d "$ANDROID_HOME/build-tools/34.0.0" ] || [ ! -d "$ANDROID_HOME/platforms/android-34" ]; then
  say "Installing build-tools 34 and Android 34 (the licenses are accepted for you)..."
  yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null || true
  "$SDKMANAGER" --sdk_root="$ANDROID_HOME" "build-tools;34.0.0" "platforms;android-34"
fi

# --- Settings
if [ ! -f config.properties ]; then
  cp config.example.properties config.properties
  say "config.properties is ready. Open it and fill in:"
  echo "  latitude, longitude and city (your city), tmdb_region (your country, e.g. RU), currency, temperature"
  echo "  tmdb_key= your own key from themoviedb.org (optional: without it there are no picks)"
  echo "Then run this script again."
  open -e config.properties 2>/dev/null || true
  exit 0
fi

# --- Build
say "Building..."
./build.sh
[ -f FreeMyTV.apk ] || { echo "The build made no FreeMyTV.apk."; exit 1; }
echo "Keep freemytv.keystore: updates must be signed with the same key."

IP="${1:-}"
if [ -z "${IP}" ]; then
  say "Built FreeMyTV.apk. To install it on the TV: tools/mac-install.sh <the TV's IP address>"
  exit 0
fi

# --- Install
say "Connecting to the TV at ${IP}..."
echo "On the TV: Settings > System > About > press Build 7 times; then Developer options > USB debugging on."
if ! adb connect "${IP}:5555" | grep -q "connected"; then
  if nc -z -G 3 "${IP}" 5555 2>/dev/null; then
    # macOS's Local Network privacy can block the adb server started in the background.
    echo "The TV answers, but adb can't reach it: restarting adb from this terminal."
    adb kill-server >/dev/null 2>&1 || true
    (adb nodaemon server >/dev/null 2>&1 &)
    sleep 2
    adb connect "${IP}:5555"
  else
    echo "Nothing answers at ${IP}:5555. Check the address and that USB debugging is on."
    echo "Chromecast with Google TV: turn on Wireless debugging, pair (adb pair <address:port> <code>), then adb tcpip 5555."
    exit 1
  fi
fi
say "The TV asks \"Allow USB debugging?\": choose Always allow, then OK."
for _ in $(seq 1 60); do
  state="$(adb -s "${IP}:5555" get-state 2>/dev/null || true)"
  [ "$state" = device ] && break
  sleep 2
done
[ "${state:-}" = device ] || { echo "The TV didn't allow debugging. Run the script again and accept on the TV."; exit 1; }

say "Installing... (if it stops here, the TV is asking: More details > Install anyway)"
adb -s "${IP}:5555" install -r FreeMyTV.apk

brand="$(adb -s "${IP}:5555" shell getprop ro.product.brand | tr -d '\r' | tr '[:upper:]' '[:lower:]')"
if [ "$brand" = tcl ]; then
  # TCL blocks background jobs by default: the switch and the watchdog wouldn't run.
  adb -s "${IP}:5555" shell "appops set io.freemytv AUTO_START allow || appops set io.freemytv APP_AUTO_START allow" || true
fi

# Android 8 to 10 can hand the switch's own debugging prompt to a computer that's still connected (#221).
adb disconnect "${IP}:5555" >/dev/null 2>&1 || true

say "Done. On the TV: open Free My TV > Home Screen > Free My TV."
echo "The TV asks once more to allow debugging (for itself this time): Always allow."
echo "To go back at any time: Free My TV > Home Screen > Original."
