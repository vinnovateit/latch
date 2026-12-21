# Privacy Policy

Latch (Android, Desktop and CLI) is maintained by VinnovateIT. Latch runs locally on your device and does not send personal data to VinnovateIT.

## Credential Storage and Transmission

Latch stores your VIT hostel Wi-Fi username and password locally using your operating system's credential store:

- Windows: DPAPI (current user scope)
- macOS: Keychain
- Linux: Secret Service (libsecret) or user-private local storage
- Android: Android Keystore backed encrypted storage

Credentials are sent only to the VIT hostel captive portal (`136.233.9.110` or the validated campus Pronto gateway) over your active campus Wi-Fi connection. Latch never sends credentials to VinnovateIT or any third party.

## Network Requests

Latch makes only the following network requests:

- Captive portal detection and Wi-Fi login/logout requests to the VIT hostel network portal.
- Optional account usage history requests to the VIT portal (`136.233.9.110`) on the active Wi-Fi network.
- Optional update checks to GitHub Releases (`api.github.com` and `github.com/vinnovateit/latch`) on desktop builds.

## Usage History and Local Persistence

Latch records local session timestamps and byte counters in an on-device SQLite database so you can view your Wi-Fi usage history. Settings and runtime state are stored locally in your user application data directory. None of this data is uploaded to VinnovateIT.

## Retention and Deletion

All credentials, settings, logs and usage history stay on your device until you remove them. You can delete saved credentials and usage history from the app settings or CLI commands. Uninstalling the app and deleting its local data directory removes all remaining files.

## User Controls

You control all background and network behavior:

- Enable or disable automatic login at any time.
- Start, stop or disable the background service or CLI daemon.
- Enable or disable start-at-login.
- Update or clear saved credentials and local usage history.

## Telemetry and Diagnostics

Latch does not collect analytics, usage telemetry or automatic crash reports. Diagnostic logs are written locally to your device and exclude saved passwords. Logs leave your device only if you choose to attach them to a support report.

## Third-Party Processing

Latch does not use third-party analytics, advertising SDKs or cloud data processors. Aside from the VIT hostel portal, the only external service contacted is GitHub when checking for or downloading app updates.

## Contact

Report privacy questions or issues at https://github.com/vinnovateit/latch/issues.
