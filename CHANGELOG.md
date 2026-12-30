# Changelog

Release notes for GitHub Releases are maintained here. The release workflow reads
the `## <version>` section matching `latchVersion` and publishes it verbatim as
that release's body, so a release is only as good as its entry in this file. Add
the section in the same commit that bumps the version; the release job fails
before it builds anything if the section is missing.

## 1.5.3

Hotfix release for Android notification tap behavior and Linux release archive verification.

### What's fixed

- **Android**: tapping the ongoing `"Latch is Running"` / `"Latched"` notification now opens the app instead of hiding the notification.
- **Release CI**: avoided `SIGPIPE` when verifying `.tar.gz` archive contents under `set -o pipefail` in `release.yml`.

## 1.5.2

Native desktop release for Linux and Windows, Android login validation, and updated one-line installers.

### What's new

- **Native Desktop (no JVM)**: Linux (`~20 MB` `.tar.gz`, down from ~79 MB) and Windows (`~15 MB` `LatchSetup.msi`, down from ~75 MB) now ship as self-contained Kotlin/Native builds using SDL3 + Skia.
- **One-line installers & updaters**: updated `install.sh` (Linux desktop), added `install.ps1` (Windows PowerShell) and `cli.sh` (Linux CLI APT/DNF). Re-running checks installed version, verifies `SHA256SUMS`, skips download if up to date, and cleans stale files from older JVM installs.
- **Windows**: native captive-portal and IP-change network signals for faster recovery.
- **Android**: validates credentials against the account portal when online before saving, allows opening the Manage Account screen over any internet connection, and routes account requests outside captive-portal process binding.

### What's fixed

- **Portal security**: strict portal host/redirect checks and bounded reads on account requests.
- **Reliability**: health recovery relatch, refused-login retry handling, past-day session sync, database close race fix, and Linux Wi-Fi name parsing.
- **Desktop**: deduplicated native source sets, removed the legacy JVM desktop target, improved stats history charts, scrollbars, and sheet expansion.

### Platform availability

Full release includes Linux Desktop (`.tar.gz`), Windows Desktop (`LatchSetup.msi`), and CLI (`.deb`, `.rpm`, `.tar.gz`, `.zip`) with `SHA256SUMS`. macOS is coming soon.

## 1.5.1

- Fix Windows clipping and display scaling.

Windows desktop only. Linux and CLI stay on 1.5.0.
Windows 1.4.2 or older: exit Latch, install the MSI manually, then sign in again.
Linux: refresh [install.sh](https://raw.githubusercontent.com/vinnovateit/latch/main/install.sh). Cached scripts may fail.

## 1.5.0

Desktop improvements, safer Windows data migration and a macOS source preview.

### What's new

- **Desktop**: improved statistics charts, session history and usage insights
- **Desktop**: refreshed settings and onboarding, with updated power-button behavior
- **macOS preview**: native CoreWLAN Wi-Fi detection, Keychain credential storage, start at login and manual update discovery. Latch refuses to send credentials when macOS cannot reveal the network name
- **Development**: pinned NixOS development tools for the desktop app and CLI

### What's fixed

- **Desktop**: Back remains available when the navigation rail is shown
- **Windows data**: legacy database migration keeps the database and its journal together under the shared runtime lock

### Platform availability

The downloads below contain the Linux and Windows desktop app and CLI.
macOS remains a source preview: signed and notarized downloads are pending,
along with real-Mac qualification. Android is not part of this release.

Download the compatible version for your machine from the assets below.

## 1.4.3

Windows update recovery and packaging reliability release.

### What's fixed

- **Windows updates**: fixed an upgrade failure where the downloaded installer was deleted while Windows Installer was still using it, leaving Latch uninstalled
- **Windows updater**: a downloaded installer is now checked against the release's expected size and SHA-256 before it is installed
- **Windows data**: settings, saved credentials and history now live outside the install directory, so upgrades and uninstalls no longer remove them. Data an earlier version left in place, such as the portable CLI's, moves there the first time 1.4.3 starts
- **Windows installer**: the installer is now named `LatchSetup.msi`, and every release's installer is installed, upgraded and uninstalled on a real Windows machine before it is published
- **WinGet**: a new release now replaces the previous pending WinGet submission instead of opening another alongside it

Windows users on Latch 1.4.2 or earlier need to install this version by hand once, as described in the notice above. After that, updates install from the app and keep your data.

Download the compatible version for your machine from the assets below.

## 1.4.2

Hardening release for the desktop app, the CLI and the Linux installer.

### What's fixed

- **Linux installer**: `install.sh` could fall back to a download from 1.3.8 that no longer exists, and could pick up the CLI archive instead of the desktop one. It now always installs the latest desktop release, and stops with a clear message if it cannot find it
- **Linux**: saved credentials are no longer deleted when their encryption salt file is missing or unreadable. They become readable again once the file is restored
- The authentication token that the CLI and desktop app share is now private to your user from the moment it is written, and runtime files are never replaced partially
- Release builds are now checked on Windows against the real credential store, and on Linux by running the final downloadable archives

No action is needed after updating.

Download the compatible version for your machine from the assets below.

## 1.4.1

Reliability and credential-storage hardening release for the desktop app and CLI.

### What's new

- **Desktop**: captive portal session history sync, with stats built from it; history resyncs over any internet connection
- **Desktop**: native window controls and a resizable window

### What's fixed

- **Linux**: credentials are now stored in the system keyring (Secret Service) when one is available. Earlier versions never detected it and always used the encrypted fallback file. Existing credentials keep working and move to the keyring the next time you save them.
- **Linux**: a save the keyring refuses (for example, while it is locked) is now reported as a failure instead of being written somewhere it would be ignored
- **Linux**: the portable desktop and CLI archives shipped their launchers without execute permission
- Credential saves on Linux and Windows now replace the stored file atomically, and a failed save is always reported instead of showing "Credentials saved."
- The CLI no longer starts the background service when first-run credential setup fails
- CLI and desktop coordinate more reliably when both are running, including under bursts of CLI commands
- Desktop: onboarding waits for credentials, the app menu lines up with the window controls, the wide power button is round, and tiling window managers no longer trigger resize loops
- Updated bundled dependencies, including Bouncy Castle 1.86

No action is needed after updating.

Download the compatible version for your machine from the assets below.

## 1.4.0

The CLI's first public release. Install it from the package manager for your
system, or download the binary from the assets below.

### What's new

- **CLI**: animated ASCII intro banner on launch
- **CLI**: published to apt, dnf, and winget for the first time
- **Linux**: signed apt and dnf repositories hosted on GitHub Pages
- **Windows**: automated winget submissions on every release
- **Packaging**: AUR, Chocolatey, and winget manifest generation on every release
- Added MIT license file

Download the compatible version for your machine from the assets below.

## 1.3.9

### What's new

- Credentials screen: fields focus themselves, and Enter moves to the next one.

### What's fixed

- Connection status no longer relies on the scraped Wi-Fi name, which could show you as disconnected while you were online
- Session stats now stop and finalize on every disconnect and failure path
- Linux: home top bar menu froze on first setup after login
- Desktop settings could be read while they were still being written
- Updated bundled dependencies for six security advisories

Download the compatible version for your machine from the assets below.

The command line app is still unreleased and is not part of these downloads.

## 1.3.8

### What's fixed

- App falsely claimed "update available" on every check, once a day
- Linux one-line installer should now work fine!
- App icon missing from the Linux application menu

Download the compatible version for your machine from the assets below.

## 1.3.7

btw, available for Linux now.

What's New

- Interface updates for a more immersive experience
- Fixed: Wi-Fi doesn't connect sometimes
- New: Speed is now max 20Mbps ;)

Download the compatible version for your machine from the assets below.

## 1.3.6

Auto-login for VIT Hostel Wi-Fi, now on Windows

What's New

Desktop interface built with Compose Multiplatform, matching the Android app
Home: Live connection status, one-click connect/disconnect, and start at login option
Statistics: Real-time throughput graphs, session history with peak upload/download rates and data usage visualization.
Settings: Manage credentials, customize accent colors, switch themes including Monochrome and AMOLED, and choose your update channel
System Tray: Live network speed in the tooltip, quick connect/disconnect actions, and startup integration
Compatible with Windows 10 and Windows 11.

Download the MSI installer below.
