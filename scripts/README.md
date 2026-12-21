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

## Checking an unexpected lock or unlock

Enable **BLE logging** before the walk, then search the decrypted export for `D/carprox`. These entries show the active mode, whether the selected Bluetooth key was authenticated, and separate phone and car settings for approach unlock and walk-away lock. `APPROACH_ALREADY_UNLOCKED` means the phone skipped its unlock because the car already reported unlocked.

Use the timestamps to compare three kinds of evidence.

- `D/ctl` records `COMMAND_REQUEST` with an action and its source. Manual controls, shortcuts, the widget, watch requests handled by the phone and volume keys have distinct labels. Automatic actions use `APPROACH`, `WALK_AWAY`, `RELOCK` or `AUTO_SENTRY`. Check `transport` or the following `COMMAND_ROUTE` entries for Bluetooth and cloud attempts. For locks and unlocks, `COMMAND_WRITTEN` means the Bluetooth write succeeded. Check the subsequent key receipt and vehicle readings to see how the car responded. For phone controls, look for `COMMAND_ACCEPTED` or `COMMAND_FAILED`, then `COMMAND_CONFIRMED` or `COMMAND_UNCONFIRMED` when confirmation is available.
- `KEY_READING` shows `previousBleLocked` and `bleLocked` for consecutive reports on the same authenticated Bluetooth connection. The first report has no previous reading. A change can also happen without a ZeekrMate command.
- `VEHICLE_READING` records existing cloud status reads and lock checks, including those outside an approach. Use `reportAgeMs` to place the reading on the timeline. `REPORT_IGNORED` means the phone kept a newer report. HTTP logging alone also records these cloud readings under `D/status`.

To check Camp Mode, refresh the vehicle before and after switching it on while parked. Compare `campVstdModeStatus` and the vehicle report times with any Bluetooth lock change. The app records the vehicle’s code without guessing its meaning. A missing reading appears as `unknown`, and a failed request shows `report=unavailable`. The door lock, open and handle groups list driver, front passenger, driver-side rear and passenger-side rear, in that order. These readings use existing requests. A coincident mode change alone cannot establish what triggered a lock.

For a missed unlock, look for `event=APPROACH_CHECK`. The phone checks the connected key at `CHECK` and again at `BEFORE_SEND` if the approach qualifies. `BLE_LOCKED` means the lock and approach checks passed. Only the subsequent command receipt can confirm that the car acknowledged an unlock.

- `WAITING_FOR_LOCK` means the walk qualified but the last Bluetooth lock reading expired. The phone allows up to 10 seconds for a new locked report on the same connection and another proximity check. Look for `RECHECK`, the elapsed wait in `D/prox`, and finally `BEFORE_SEND`. Timing out skips this approach.
- `NO_APPROACH` means the phone could not establish or reconfirm a recent distant-to-close sequence while the car stayed locked on the same Bluetooth connection.
- `MOTION_BLOCKED` means the phone detected vehicle travel or its available motion sensor did not indicate movement. You can stop once you reach the close range on foot.
- `UNAVAILABLE`, `INCOMPLETE` and `STALE` describe missing, ambiguous or expired Bluetooth data.
- `IN_USE` includes a `trigger` for speed, engine status or both. `DOOR_OPEN` and `UNLOCKED` also stop the attempt. The phone can use an existing dashboard reading to stop an unlock. `reportAgeMs` measures the age of that vehicle report and `checkAgeMs` measures time since the phone checked.

Compare nearby `event=SENTRY_READING` timestamps with the approach. These entries come from existing security status requests. Sentry is separate from the unlock decision, and an earlier reading cannot confirm its state at the time of the approach. Neither diagnostic adds a vehicle request.

While BLE logging is on, ZeekrMate checks the selected key’s settings when a session becomes ready, the reported lock state changes, or an approach finds the car unlocked. Automatic checks reuse a result for up to a minute. `ageMs` measures time since the lookup completed. `eventAgeMs` measures the delay between the event and its log entry. A manual settings refresh always makes a fresh request. Missing values appear as `unknown`. The settings alone cannot identify which key or action unlocked the car.

**Bluetooth report** in **Digital key → Car** shows the last report received for the connected key. Each feature reads On when both its switch and its automatic setting are on. Disconnecting clears the panel. **Refresh cloud** checks the cloud key list. Bluetooth updates arrive independently.

With BLE logging enabled, `source=bluetooth` records the four settings flags and the lock summary. Both these entries and `APPROACH_CHECK` include `bleLocked` and `bleReportAgeMs`, measured from the car’s Bluetooth timestamp. At an approach, compare them with the separate cloud fields `locked` and `reportAgeMs`. A lock reading older than 60 seconds cannot authorize an unlock. Mixed or unsupported door readings appear as `unknown`. A lock change alone cannot identify who initiated it.

Opening the panel leaves the active mode unchanged. Tapping **Use car control** accepts a single report from the same connected key with all four flags on and an age under 60 seconds. An explicit cloud switch conflict blocks activation. Without a recent report, the app rechecks both cloud switches before activating Car mode.
