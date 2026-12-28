# OneClick

OneClick is a small Android camera app for capturing photos and videos and immediately uploading them to destinations enabled by the user.

## Setup!

Open the project in Android Studio and run the `app` configuration on an Android 7.0+ device or emulator. The app uses Kotlin, Jetpack Compose, CameraX, OkHttp, AndroidX Security Crypto, and Apache Commons Net.

## Permissions

- Camera permission is requested when the camera screen needs it.
- Microphone permission is requested when starting the camera flow so video capture can include audio.
- Network access is used when capturing media for enabled targets or explicitly retrying failed transfers; the app does not scan for or upload other media.

Captures are written to the app-specific `files/captures` directory. The app does not read, scan, modify, or delete the existing camera roll.

## Upload methods

- **WebDAV:** HTTPS `PUT` to the configured path, with optional basic authentication.
- **HTTPS webhook:** HTTPS `POST` using `multipart/form-data` with the file in the `file` field.
- **FTP:** standard passive-mode FTP. FTP is unencrypted and can expose credentials and media; prefer HTTPS WebDAV, an HTTPS webhook, or an SFTP-capable workflow when available.

Configure named FTP, WebDAV, and webhook targets in Settings using **Add target** or **Edit**, then **Save target**. Invalid configurations are not saved, and **Cancel** discards edits. A fresh installation starts without example destinations. New targets are disabled until explicitly enabled.

The camera screen shows translucent, independent **On/Off** controls for every target, including its name and protocol. Enable any combination; the selection survives app restarts. At least one target must be enabled to take a new photo or start recording. Stopping an existing recording is always allowed.

Pressing the shutter uploads the capture to **all targets enabled at capture time**, concurrently, without an intermediate review dialog. For video, the target configurations are fixed when recording starts. Later enablement changes, edits, or target deletion affect only future captures. Captures are queued sequentially, but a failed target does not interrupt the other transfers or block later captures.

The camera shows progress, results, server responses, and errors separately for each target. Turn off **Show transfer status** in Settings to hide this on-screen transfer panel; uploads continue normally, and enabling it again restores access to results and retry actions. **Retry failed targets** resends only failed transfers, not successful ones. A capture stays in app storage until every intended target succeeds; only then is it deleted. Failed cleanup is reported with **Retry cleanup**, without uploading again. Opening Settings or recreating the Activity does not interrupt queued uploads or lose Retry state. There is no background upload service, automatic retry, or queue recovery after app termination; retained captures are not automatically rediscovered.

Existing saved targets and credentials are preserved when upgrading. The previously selected target becomes the only enabled target (or the first saved target if the old selection is unavailable). Credentials remain encrypted with AndroidX Security Crypto using an Android Keystore-backed master key. Passwords, tokens, and media are not logged.

## Security limitations

The app validates schemes and hosts, requires HTTPS for webhooks and WebDAV, uses bounded HTTP and FTP connection/transfer timeouts, and reports failures without silently retrying. Network failures may be retried by the user. Standard FTP cannot provide transport confidentiality; this is intentionally surfaced rather than hidden.
