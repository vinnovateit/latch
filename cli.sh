#!/usr/bin/env sh
set -e

# ==============================================================================
# Latch CLI Universal Linux Installer / Updater
# Usage: curl -fsSL https://latch.vinnovateit.com/cli.sh | sh
# ==============================================================================

BASE_URL="https://vinnovateit.github.io/latch"

SUDO=""
if [ "$(id -u)" -ne 0 ]; then
    if command -v sudo >/dev/null 2>&1; then
        SUDO="sudo"
    else
        echo "ERROR: Run as root or install sudo to install latch-cli." >&2
        exit 1
    fi
fi

if command -v apt-get >/dev/null 2>&1; then
    echo "--> Installing/updating latch-cli via APT..."
    curl -fsSL "${BASE_URL}/latch.gpg" | $SUDO tee /usr/share/keyrings/latch.gpg >/dev/null
    echo "deb [signed-by=/usr/share/keyrings/latch.gpg] ${BASE_URL}/apt stable main" | $SUDO tee /etc/apt/sources.list.d/latch.list >/dev/null
    $SUDO apt-get update
    $SUDO apt-get install -y latch-cli
elif command -v dnf >/dev/null 2>&1; then
    echo "--> Installing/updating latch-cli via DNF..."
    $SUDO dnf config-manager --add-repo "${BASE_URL}/latch.repo"
    $SUDO dnf install -y latch-cli
else
    echo "No supported package manager found (APT or DNF)." >&2
    echo "Download the portable tarball from https://github.com/vinnovateit/latch/releases" >&2
    exit 1
fi

echo "==== latch-cli is ready! Run 'latch-cli' to get started. ===="
