# Reading ZeekrMate diagnostic logs

Open **Settings → Logs and diagnostics** and choose **Share (encrypted)** to export the full file. The copy button uses the same encryption. The person using the app can also read the log directly in the viewer.

Starting with ZeekrMate 0.3.1.27, exports use Wysie’s dedicated RSA-4096 log key. The app builds from the public PEM in `tools/log-decrypt/public_key.pem`. Keep a protected backup of the matching private PEM. On the maintainer’s Mac the decryptor looks in `~/Library/Application Support/ZeekrMate/Logs/private_key.pem`. The APK signing key is independent.

Run from the checkout with Python 3 and the `cryptography` package installed.

```sh
python3 scripts/decrypt_log.py --in ~/Downloads/zeekrmate-log-example.txt
pbpaste | python3 scripts/decrypt_log.py
```

The tool writes the verified plaintext to your terminal. To use an archived key or another machine, pass `--key /path/to/private_key.pem`. Exports created through 0.3.1.26 require the original OpenZeekr log private key. If the log is still visible after updating, export it again to use the ZeekrMate key.

For a future rotation, create a new private PEM outside the checkout, archive the current key securely and replace the public PEM before building. Retain the private key for each generation of exports you need to read.

## Checking an unexpected unlock

Enable **BLE logging** before the walk, then search the decrypted export for `D/carprox`. These entries show the active mode, whether the selected Bluetooth key was authenticated, and separate phone and car settings for approach unlock and walk-away lock. `APPROACH_ALREADY_UNLOCKED` means the phone skipped its unlock because the car already reported unlocked.

For a missed unlock, look for `event=APPROACH_CHECK`. Follow the cached reading (`CACHE`), the decision after any refresh (`CHECK`) and the final check if reached (`BEFORE_SEND`). When the result is `IN_USE`, `trigger` identifies a positive speed, an engine status other than `engine-off`, or both. `reportAgeMs` measures the age of the car’s report and `checkAgeMs` measures the time since the phone checked. A recent check can return an old report.

Compare nearby `event=SENTRY_READING` timestamps with the approach. These entries come from existing security status requests. Sentry is separate from the unlock decision, and an earlier reading cannot confirm its state at the time of the approach. Neither diagnostic adds a vehicle request.

While BLE logging is on, ZeekrMate checks the selected key’s settings when a session becomes ready, the reported lock state changes, or an approach finds the car unlocked. Automatic checks reuse a result for up to a minute. `ageMs` measures time since the lookup completed. `eventAgeMs` measures the delay between the event and its log entry. A manual settings refresh always makes a fresh request. Missing values appear as `unknown`. The settings alone cannot identify which key or action unlocked the car.

**Bluetooth report** in **Digital key → Car** shows the last report received for the connected key. Each feature reads On when both its switch and its automatic setting are on. With BLE logging enabled, look for `D/carprox` entries containing `source=bluetooth`. They record the four flags only. Disconnecting clears the panel. **Refresh cloud** checks the cloud key list. Bluetooth updates arrive independently.

Opening the panel leaves the active mode unchanged. Tapping **Use car control** accepts a single report from the same connected key with all four flags on and an age under 60 seconds. An explicit cloud switch conflict blocks activation. Without a recent report, the app rechecks both cloud switches before activating Car mode.
