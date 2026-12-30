#!/usr/bin/env sh
set -e

# ==============================================================================
# Latch Universal Linux Installer / Updater Script
#
# Re-run safely anytime to install or update Latch Desktop:
#   curl -fsSL https://raw.githubusercontent.com/vinnovateit/latch/main/install.sh | sh
#
# Options (via environment variables):
#   LATCH_LOCAL_TAR=/path/to/latch-<ver>-linux-x64.tar.gz   Install a local tarball
#   LATCH_FORCE_INSTALL=1                                   Reinstall even if up to date
#   LATCH_INSTALL_MODE=user|system                          Override install scope
# ==============================================================================

REPO="vinnovateit/latch"

# Read stable release metadata without requiring jq or Python on the installing machine.
linux_tar_url() {
    awk -v prefix="https://github.com/${REPO}/releases/download/" '
        function finish_release( wanted, j) {
            if (draft != "false" || prerelease != "false" ||
                tag !~ /^v[0-9]+\.[0-9]+\.[0-9]+$/) return
            wanted = prefix tag "/latch-" substr(tag, 2) "-linux-x64.tar.gz"
            for (j = 1; j <= asset_count; j++) {
                if (assets[j] == wanted) { print wanted; exit }
            }
        }
        { json = json $0 "\n" }
        END {
            # Tokenize strings so braces and metadata quoted in release notes stay inert.
            for (i = 1; i <= length(json); i++) {
                c = substr(json, i, 1)
                if (c ~ /[ \t\r\n]/) continue
                if (c == "\"") {
                    token = ""
                    while (++i <= length(json)) {
                        c = substr(json, i, 1)
                        if (c == "\"") break
                        if (c == "\\") c = substr(json, ++i, 1)
                        token = token c
                    }
                    if (!value) key = token
                    else {
                        if (depth == release_depth && key == "tag_name") tag = token
                        if (depth == release_depth + 2 && key == "browser_download_url")
                            assets[++asset_count] = token
                        value = 0
                    }
                } else if (c == "{" || c == "[") {
                    if (!depth) root_array = (c == "[")
                    depth++
                    if (c == "{" && depth == 1 + root_array) {
                        release_depth = depth
                        tag = draft = prerelease = ""
                        asset_count = 0
                    }
                    value = 0
                } else if (c == "}" || c == "]") {
                    if (c == "}" && depth == release_depth) finish_release()
                    depth--
                    value = 0
                } else if (c == ":") value = 1
                else if (c == ",") value = 0
                else {
                    token = c
                    while (i < length(json) && substr(json, i + 1, 1) !~ /[ \t\r\n,}\]]/)
                        token = token substr(json, ++i, 1)
                    if (value && depth == release_depth) {
                        if (key == "draft") draft = token
                        if (key == "prerelease") prerelease = token
                    }
                    value = 0
                }
            }
        }
    '
}

# Skip releases that do not ship a Linux desktop tarball (e.g. Windows-only releases).
resolve_tar_url() {
    url=$(curl -fsSL "https://api.github.com/repos/${REPO}/releases/latest" 2>/dev/null \
        | linux_tar_url) || true
    if [ -n "$url" ]; then
        echo "$url"
        return 0
    fi

    page=1
    while [ "$page" -le 10 ]; do
        releases=$(curl -fsSL "https://api.github.com/repos/${REPO}/releases?per_page=100&page=$page" 2>/dev/null) || break
        url=$(printf '%s\n' "$releases" | linux_tar_url)
        if [ -n "$url" ]; then
            echo "$url"
            return 0
        fi
        [ "$(printf '%s' "$releases" | tr -d '[:space:]')" = '[]' ] && break
        page=$((page + 1))
    done

    latest=$(curl -fsSLI -o /dev/null -w '%{url_effective}' "https://github.com/${REPO}/releases/latest" 2>/dev/null) || true
    tag=${latest##*/}
    case "$tag" in
        v[0-9]*)
            url="https://github.com/${REPO}/releases/download/${tag}/latch-${tag#v}-linux-x64.tar.gz"
            if curl -fsSLI "$url" >/dev/null 2>&1; then
                echo "$url"
                return 0
            fi ;;
        *) return 1 ;;
    esac
    return 1
}

# Extract version from .../v1.5.2/latch-1.5.2-linux-x64.tar.gz
version_from_url() {
    printf '%s\n' "$1" | sed -n 's|.*/download/v\([0-9][0-9.]*\)/.*|\1|p'
}

# Verify SHA-256 checksum if SHA256SUMS is published alongside the release.
verify_checksum() {
    tar_path=$1
    sums_url=$2
    asset_name=$3
    if ! command -v sha256sum >/dev/null 2>&1; then
        return 0
    fi
    sums_file=$(mktemp /tmp/latch-sums-XXXXXX)
    if curl -fsSL "$sums_url" -o "$sums_file" 2>/dev/null; then
        expected=$(awk -v name="$asset_name" '$2 == name || $2 == "*" name { print $1; exit }' "$sums_file")
        rm -f "$sums_file"
        if [ -n "$expected" ]; then
            actual=$(sha256sum "$tar_path" | awk '{ print $1 }')
            if [ "$expected" != "$actual" ]; then
                echo "ERROR: Checksum mismatch for $asset_name (expected $expected, got $actual)." >&2
                exit 1
            fi
            echo "--> Verified SHA-256 checksum."
        fi
    else
        rm -f "$sums_file"
    fi
}

# Choose install target consistently across re-runs so updates replace the existing copy.
MODE="${LATCH_INSTALL_MODE:-auto}"
if [ "$MODE" = "auto" ]; then
    if [ -x "/opt/latch/bin/Latch" ]; then
        MODE="system"
    elif [ -x "$HOME/.local/share/latch/bin/Latch" ]; then
        MODE="user"
    elif [ "$(id -u)" -eq 0 ]; then
        MODE="system"
    elif command -v sudo >/dev/null 2>&1 && sudo -v 2>/dev/null; then
        MODE="system"
    else
        MODE="user"
    fi
fi

SUDO_CMD=""
if [ "$MODE" = "system" ]; then
    INSTALL_DIR="/opt/latch"
    BIN_DIR="/usr/local/bin"
    APPS_DIR="/usr/share/applications"
    if [ "$(id -u)" -ne 0 ]; then
        if ! command -v sudo >/dev/null 2>&1 || ! sudo -v 2>/dev/null; then
            echo "ERROR: Existing system-wide install found at /opt/latch, but sudo is unavailable." >&2
            echo "Re-run with sudo, or set LATCH_INSTALL_MODE=user to install in ~/.local." >&2
            exit 1
        fi
        SUDO_CMD="sudo"
    fi
elif [ "$MODE" = "user" ]; then
    INSTALL_DIR="$HOME/.local/share/latch"
    BIN_DIR="$HOME/.local/bin"
    APPS_DIR="$HOME/.local/share/applications"
else
    echo "ERROR: Invalid LATCH_INSTALL_MODE='$MODE' (expected auto, user, or system)." >&2
    exit 1
fi

INSTALLED_VERSION=""
if [ -f "$INSTALL_DIR/.version" ]; then
    INSTALLED_VERSION=$(tr -d '[:space:]' < "$INSTALL_DIR/.version")
fi

echo "==== Latch Desktop Installer / Updater ===="

CLEANUP_TMP_TAR=0
TARGET_VERSION=""
TAR_URL=""

if [ -n "$LATCH_LOCAL_TAR" ]; then
    if [ ! -f "$LATCH_LOCAL_TAR" ]; then
        echo "ERROR: LATCH_LOCAL_TAR is set but '$LATCH_LOCAL_TAR' does not exist." >&2
        exit 1
    fi
    echo "--> Using local tarball: $LATCH_LOCAL_TAR"
    TMP_TAR="$LATCH_LOCAL_TAR"
    TARGET_VERSION=$(basename "$LATCH_LOCAL_TAR" | sed -n 's/^latch-\([0-9][0-9.]*\)-linux-x64\.tar\.gz$/\1/p')
else
    if ! command -v curl >/dev/null 2>&1; then
        echo "ERROR: curl is required to download Latch." >&2
        exit 1
    fi
    if ! TAR_URL=$(resolve_tar_url); then
        echo "ERROR: Could not find a compatible Linux desktop release on GitHub. Check your connection, or download the tarball from https://github.com/${REPO}/releases and install it with LATCH_LOCAL_TAR." >&2
        exit 1
    fi

    TARGET_VERSION=$(version_from_url "$TAR_URL")
    if [ -n "$INSTALLED_VERSION" ] && [ -n "$TARGET_VERSION" ] && \
       [ "$INSTALLED_VERSION" = "$TARGET_VERSION" ] && \
       [ "${LATCH_FORCE_INSTALL:-0}" != "1" ] && \
       [ -x "$INSTALL_DIR/bin/Latch" ]; then
        echo "--> Latch Desktop v${INSTALLED_VERSION} is already up to date at $INSTALL_DIR."
        echo "    (Set LATCH_FORCE_INSTALL=1 to reinstall.)"
        exit 0
    fi

    if [ -n "$INSTALLED_VERSION" ] && [ -n "$TARGET_VERSION" ]; then
        echo "--> Updating Latch Desktop: v${INSTALLED_VERSION} -> v${TARGET_VERSION}"
    elif [ -x "$INSTALL_DIR/bin/Latch" ] && [ -n "$TARGET_VERSION" ]; then
        echo "--> Updating existing Latch Desktop install to v${TARGET_VERSION}"
    elif [ -n "$TARGET_VERSION" ]; then
        echo "--> Installing Latch Desktop v${TARGET_VERSION}"
    else
        echo "--> Downloading latest Latch Desktop release from GitHub..."
    fi

    TMP_TAR=$(mktemp /tmp/latch-XXXXXX.tar.gz)
    CLEANUP_TMP_TAR=1
    curl -fsSL "$TAR_URL" -o "$TMP_TAR"

    ASSET_NAME=${TAR_URL##*/}
    SUMS_URL="${TAR_URL%/*}/SHA256SUMS"
    verify_checksum "$TMP_TAR" "$SUMS_URL" "$ASSET_NAME"
fi

# Extract into a fresh staging directory and swap atomically so stale files
# from older installs (such as the old JVM lib/runtime/ directory) are removed.
PARENT_DIR=$(dirname "$INSTALL_DIR")
STAGE_DIR="${INSTALL_DIR}.new.$$"
BACKUP_DIR="${INSTALL_DIR}.old.$$"

cleanup() {
    [ "$CLEANUP_TMP_TAR" -eq 1 ] && [ -n "$TMP_TAR" ] && rm -f "$TMP_TAR"
    if [ -n "$STAGE_DIR" ] && [ -d "$STAGE_DIR" ]; then
        $SUDO_CMD rm -rf "$STAGE_DIR" 2>/dev/null || true
    fi
}
trap cleanup EXIT INT TERM

if [ "$MODE" = "system" ]; then
    echo "--> Installing system-wide to $INSTALL_DIR..."
else
    echo "--> Installing user-local to $INSTALL_DIR..."
fi

$SUDO_CMD mkdir -p "$PARENT_DIR" "$BIN_DIR" "$APPS_DIR"
$SUDO_CMD rm -rf "$STAGE_DIR" "$BACKUP_DIR"
$SUDO_CMD mkdir -p "$STAGE_DIR"
$SUDO_CMD tar -xzf "$TMP_TAR" -C "$STAGE_DIR" --strip-components=1 2>/dev/null \
    || $SUDO_CMD tar -xzf "$TMP_TAR" -C "$STAGE_DIR"

if [ ! -f "$STAGE_DIR/bin/Latch" ]; then
    echo "ERROR: Archive did not contain bin/Latch." >&2
    exit 1
fi
$SUDO_CMD chmod 755 "$STAGE_DIR/bin/Latch"

if [ -n "$TARGET_VERSION" ]; then
    printf '%s\n' "$TARGET_VERSION" | $SUDO_CMD tee "$STAGE_DIR/.version" >/dev/null
fi

if [ -d "$INSTALL_DIR" ]; then
    $SUDO_CMD mv "$INSTALL_DIR" "$BACKUP_DIR"
fi
if ! $SUDO_CMD mv "$STAGE_DIR" "$INSTALL_DIR"; then
    [ -d "$BACKUP_DIR" ] && $SUDO_CMD mv "$BACKUP_DIR" "$INSTALL_DIR"
    echo "ERROR: Failed to move new installation into place." >&2
    exit 1
fi
if [ -d "$BACKUP_DIR" ]; then
    $SUDO_CMD rm -rf "$BACKUP_DIR"
fi

$SUDO_CMD ln -sf "$INSTALL_DIR/bin/Latch" "$BIN_DIR/latch"

$SUDO_CMD tee "$APPS_DIR/latch.desktop" >/dev/null <<EOF
[Desktop Entry]
Name=Latch
Comment=VIT Hostel Wi-Fi Auto-Login
Exec=$INSTALL_DIR/bin/Latch
Icon=$INSTALL_DIR/lib/Latch.png
Terminal=false
Type=Application
Categories=Network;Utility;
EOF

if [ -n "$INSTALLED_VERSION" ]; then
    echo "==== Latch Desktop updated successfully! ===="
else
    echo "==== Latch Desktop successfully installed! ===="
fi
echo "Launch from your application menu or run 'latch' in terminal."

if command -v pgrep >/dev/null 2>&1 && pgrep -x Latch >/dev/null 2>&1; then
    echo "NOTE: Latch is currently running. Quit it from the tray icon and relaunch to use the new version."
fi
