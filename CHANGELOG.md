# Changelog

All notable changes to OpenZeekr are recorded here. OpenZeekr is a free, non-commercial
clean-room app and is not affiliated with Zeekr.

## ZeekrMate 0.4.63

- **Recent-movement tracking without mutating vehicle reports** — tracks credible movement separately with its original report timestamp (`RecentVehicleMotion`), expiring after 60 seconds or on a confirmed stationary reading, while keeping raw cloud reports intact for Home exclusion and repeated or timestamp-less partial updates.

## ZeekrMate 0.4.62

- **Bluetooth key safety & walk-away fixes** — cancel an in-flight walk-away vehicle check on consecutive door-close readings (restoring departure tracking if you walk away again) or a manual door command while still tolerating brief RSSI jitter and missed polls; reject invalid-flagged zero speeds in walk-away checks; preserve recent credible movement across partial cloud reports; reject malformed `0x0111` Bluetooth receipts.
- **Journey, Wear OS, Dashboard & Widget polish** — serialized Journey pull-to-refresh and pagination with visible refresh-failure banners above retained trips; added timestamp cutoff protection to immediate Wear OS remove-all messages; tied Vehicle Home pull-to-refresh directly to the active status read; restored full `48dp` clickable touch targets around the unified widget dock bar.

## ZeekrMate 0.4.61

- **Walk-away auto-lock reliability** — stopped cancelling an in-flight walk-away vehicle check on brief Bluetooth RSSI bounces or a single missed RSSI poll once sustained far readings have already confirmed departure, fixing missed walk-away locks after driving from Home.

## ZeekrMate 0.4.60

- **Unified quick-shortcut dock bar** — standardized the Vehicle Home shortcut bar to match the home-screen widget's single `16dp` rounded dock bar with concentric `12dp` nested pills for active/attention controls, aligning cleanly with the controls card below it.

## ZeekrMate 0.4.59

- **Home-screen widget dock bar** — replaced separate shortcut boxes with a single unified rounded dock bar and concentric `10dp` bottom padding, with nested tinted pills for active/attention controls so the bar nests cleanly inside the widget's outer corners.

## ZeekrMate 0.4.58

- **Quick shortcuts & home-screen widget** — shortened two-word shortcut labels (`Sentry`, `Port`, `Find`) so all 5 tiles on Vehicle Home stay the same crisp size without shrinking or truncating, and updated the Android home-screen widget to rounded tonal shortcut tiles matching the in-app Studio style.
- **Phone Key Activity & SIM card** — added color-coded outcome icons and dividers to the Phone Key Activity sheet, plus a remaining-data progress bar, plan dividers, and a matching refresh button on the Vehicle SIM card.
- **Secondary screens** — added an empty-state card and cleaner edit layout in Saved Locations, made Android Auto setup instructions collapsible once enabled, and gave Car Sharing user rows tinted avatar badges.

## ZeekrMate 0.4.57

- **Navigation & global feel** — added an active pill indicator and light haptics on Bottom Nav / Rail, smooth `150ms` tab crossfades, and haptic ticks on `StudioStepper` (Fridge temperature and AC charge current).
- **Unified cards & dividers** — wrapped Security Access rows and Schedule departure plans in cards with dividers, added dividers and an **Update available** pill in Settings, added an unlocked amber tint and chevron on Security's Lock card, and animated the Charging Schedule editor.
- **Inbox, Journey Log, Charging & Fridge polish** — added pull-to-refresh to Inbox and Journey Log, tinted category badges and unread highlights in Inbox, aligned Journey Log gutters and hid empty export cards, and added active ambient tints on the Charging and Fridge hero cards.

## ZeekrMate 0.4.56

- **Studio UI polish** — softened corner radii across cards, controls, sheets, and status pills, added subtle color transitions and haptic feedback on switches, sliders, steppers, and lock gestures.
- **Vehicle Home upgrades** — added pull-to-refresh, upgraded quick shortcuts to tactile labelled buttons with active state highlights, added dividers in the main control card, framed the Health/Tyres card, hid duplicate Find Car tiles when Find is pinned, and made the top-bar `BLE + Cloud` status pill open Digital Key in one tap.
- **Climate, Digital Key & Location refinements** — added cool/warm ambient cabin tint, a direct temperature slider, and Heat/Vent active dots in Climate; consolidated cards on Digital Key; framed Location actions in a card with an inline address copy button.

## ZeekrMate 0.4.55

- **Tighter Bluetooth stale-session recovery** — requires an uninterrupted locked session (`lockedThroughout`) and a fresh `0x0121` Bluetooth lock reading after link reset, never falling back to an earlier cloud snapshot or retrying after an unlock-then-relock during reconnection.
- **Parked speed-artifact check** — continues to ignore the Zeekr 009's `engine-off` + parking-brake positive speed artifact when speed validity is unknown/missing, while still blocking positive speeds explicitly marked valid (`true`/`1`/`valid`).

## ZeekrMate 0.4.54

- **Bluetooth-first approach unlock in Phone mode** now unlocks offline when a fresh authenticated Bluetooth report confirms all doors are closed and locked, without requiring a cloud status check on every approach. Recent cloud contradictions (genuine movement, open doors, newer unlock, or powered-on without confirmed zero speed) are preserved even if a later refresh fails, while parked `engine-off` + parking-brake speed artifacts no longer block unlock.
- **Faster discovery, connection, and stale-session recovery** — aggressive background presence scanning, faster cached-RPA reconnects, minor car clock-skew tolerance on Bluetooth lock reports, receipt status validation (`0x0111`), and bounded Bluetooth unlock retry with one link-reset recovery. Manual lock/unlock commands now cancel pending automatic unlocks even during link recovery.
- **Android Auto beacon fix** — advertises the `0x7F99` positioning beacon as non-connectable so Bosch head units do not wedge wireless Android Auto.

## ZeekrMate 0.4.53

- **Approach unlock in Phone mode** now recognises a walk that starts before Bluetooth detects the car. If the key connects when you’re already at the door, the first close signal can start the unlock checks. No previous lock or unlock on this phone is needed.
- The car still needs to be locked and stationary. A reconnect alone won’t trigger an unlock, and a manual lock or unlock cancels the automatic attempt.

## ZeekrMate 0.4.52

- **Approach unlock in Phone mode** now checks Bluetooth signal strength for up to 12 seconds after the key connects, even if Android is slow to detect your steps. The phone still needs to detect an approach from farther away.
- **Conflicting speed readings** now trigger one vehicle update when the car reports speed with the power off and the parking brake on. Automatic unlock waits for a newer report showing zero speed. If the car can’t confirm a stop, use manual unlock.

## ZeekrMate 0.4.51

- **Approach unlock in Phone mode** checks the car as soon as the smoothed Bluetooth signal reaches your chosen distance. You no longer need to keep walking or hold the signal steady at the door.
- **A stationary car can unlock with the power on.** The phone still needs to detect an approach from farther away and confirm the car is locked and stationary. If the status is missing or old, it requests one update. Use manual unlock if the car doesn’t confirm in time.
- **Exclusion zones** now recognise a stationary car with the power on. **Walk-away lock** handles interrupted Bluetooth connections and late lock confirmations more reliably.
- **Wear OS** restores the watch picker in both layouts and queues key removals while a watch is offline. Update both devices before sharing a key.
- Improved sign-in recovery, vehicle software update checks and optional Android Auto connections.

## ZeekrMate 0.4.50

- Open **Security → Digital key → Phone key activity** to see the last approach unlock and walk-away lock attempts in this app session, including why the phone skipped an action.
- **Vehicle updates** checks the selected car and software version again before starting, scheduling or cancelling an update. If the offer changes, you’ll need to review it again.
- **Messages** identifies more vehicle settings by name. When ZeekrMate can’t identify a switch change, it keeps the message in your inbox without sending a vague notification.
- **Phone mode** makes fewer background checks when the car is out of Bluetooth range. Unlock and lock distances and cooldowns are unchanged.
- Improved spacing and readability in Messages, Digital key and Vehicle updates, including at larger text sizes.

## ZeekrMate 0.4.49

- **Approach unlock in Phone mode** starts measuring distance as soon as the Bluetooth key authenticates while you’re walking. If the phone wakes partway through a walk, it can use three recent steps and a stronger signal at the door to recognise your approach. Waking up already beside the car still requires a manual unlock.
- The **Vehicle updates** screen keeps the release notes for installed software and clears the “Update available” message once installation finishes.

## ZeekrMate 0.4.48

- **Approach unlock in Phone mode** remembers your walk after a brief pause in motion detection. A small Bluetooth signal dip at the door can now pass without restarting the check. After a status refresh, the phone still needs a fresh close reading before it unlocks.
- **Walk-away lock** now warns you when it cannot confirm a lock. Lending the Bluetooth connection to a watch no longer counts as walking away.
- **Wear OS** now lets you choose which nearby watch receives your key. Open **Digital key → Share key with a watch** on the phone. Update both devices before sharing.
- **Privacy** improvements protect saved locations and diagnostic data. The default support export includes only region, theme and units.
- Also improved Bluetooth recovery, account switching, map and charging screen behaviour, update downloads and optional Android Auto connections.

## ZeekrMate 0.4.47

- **Approach unlock in Phone mode.** When you start walking, ZeekrMate checks the Bluetooth signal more often for the first three seconds and ignores a reading left over from before the phone went idle. A brief pause in motion detection can now preserve a confirmed approach.
- If you start closer to the car, ZeekrMate requires a stronger signal at the door before unlocking. Your walk-away distance, exclusion zones and lock confirmation checks stay in place. This adds no cloud polling.

## ZeekrMate 0.4.46

- **Approach unlock in Phone mode.** If the Bluetooth lock reading has expired and the dashboard cannot confirm the lock, ZeekrMate now requests one status update while listening for Bluetooth. A manual lock or unlock takes priority while the check is pending. If neither source confirms the lock, use manual unlock.
- **Bluetooth key.** Duplicate Bluetooth callbacks no longer restart service discovery. ZeekrMate also checks that a trusted vehicle electronics authority issued the car’s certificate.
- Added experimental Bluetooth key support for Zeekr X vehicles with the BX platform code. Other cars, including the 009, keep their existing protocol.
- **Stop auto-lock** in a door-open warning ends retries for that departure. Lock the car manually when ready.
- The lock-screen volume shortcut appears only when the selected car is nearby.
- Closing Climate now sends your last seat heating or ventilation choice even if you close the sheet immediately.
- Physical activity permission is deferred until you have a digital key. The optional Android Auto bridge no longer needs permission to display over other apps.

Adapted from [OpenZeekr 0.3.2](https://github.com/borconi/openzeekr/commit/437148a60f5e5fdc0fa9ac9c24ef69584b94ec9b), [Adam Reis’s certificate checks](https://github.com/borconi/openzeekr/pull/55) and [flatline-84’s stop action](https://github.com/borconi/openzeekr/pull/113).

## ZeekrMate 0.4.45

- **Approach unlock in Phone mode.** When the Bluetooth lock reading expires, ZeekrMate can use a newer dashboard report to confirm the car is stationary, powered off and locked with all four doors closed. The report must be no more than 60 seconds old. This adds no polling.
- **One unlock attempt per approach.** Your phone still checks your approach, your exclusion zones and the car’s status before sending the unlock over Bluetooth. If a report expires during those checks, the phone can still use the rest of the existing 10-second window to receive an update.
- **Clearer Bluetooth logs.** The logs show whether Bluetooth or the dashboard confirmed the lock, along with the age of each reading.

## ZeekrMate 0.4.44

- **Approach unlock in Phone mode.** If you walk up and stop at the door after the Bluetooth lock reading expires, ZeekrMate now waits up to 10 seconds for a fresh report from the same key. A current reading adds no delay.
- **A final distance check.** After a delayed report, your phone checks that you’re still close and the doors are locked and closed. Walking away, disconnecting or opening a door cancels the attempt. If the checks time out, you can still unlock manually.
- **No extra cloud polling.** While you stand still, the phone listens for the car’s next Bluetooth report. BLE logs now show when the wait starts and how it ends.

## ZeekrMate 0.4.43

- **Walk-away locking in Phone mode.** If the car locks while you’re nearby and then reports a fresh unlock over Bluetooth, ZeekrMate checks again when you walk away. Approach unlock stays paused until you leave.
- **Fewer repeat locks.** If the phone reconnects only at a distance and Bluetooth consistently reports the car locked, a delayed cloud update alone won’t trigger another lock while that reading is fresh. A newer unlock still takes priority.
- **More detail in Bluetooth logs.** With BLE logging enabled, you can see what triggered a command, which connection it used and how the car responded. Logs also include Camp Mode when the car reports it, without extra polling.

## ZeekrMate 0.4.42

- **One list of saved locations.** Open **Saved locations** from **Security** or **Digital key**. Add a place using your current location or a map pin. Tap the pencil to rename it, move the pin, adjust the radius or remove it.
- **Choose what pauses at each place.** Skip automatic Sentry, pause hands-free locking and unlocking on this phone, or choose both. Turn a place off temporarily and your choices are remembered when you turn it back on.
- **Your existing rules carry over.** Places merge only when the name, pin and radius match. Other keys and the car’s own locking settings are unchanged.

## ZeekrMate 0.4.41

- **Phone mode checks the locks over Bluetooth.** Approach unlock no longer needs a cloud report from the last 15 seconds. Your connected key must report all four doors closed and locked within the last minute.
- **Fewer unintended unlocks.** The phone looks for a sustained change from a distant signal to a close one. A reconnect, door opening or unlock clears that approach. Bluetooth cannot reliably tell whether you’re inside the car. If the key first connects at the door, you may need to unlock manually.
- **Check the reading** under **Security → Digital key → Car → Bluetooth report → Central lock**. Updating keeps your selected mode, walk-away lock and exclusion zones unchanged.

## ZeekrMate 0.4.40

- **Find out why approach unlock was skipped.** Enable **BLE logging** in **Settings → Logs and diagnostics** before your walk. If ZeekrMate considers the car in use, the log shows whether speed, engine status or both triggered the decision. It also records the lock state and how old the car’s report was.
- **Compare Sentry readings with your approach.** Each available Sentry reading has its own timestamp. Export the encrypted log after your walk, then switch logging off.
- Automatic locking, unlocking and exclusion zones work as before. These diagnostics use existing readings and add no polling.

## ZeekrMate 0.4.39

- **Use car control when the cloud has no reading.** Open **Security → Digital key → Car** with your key connected. If a single Bluetooth report less than a minute old shows both approach unlock and walk-away lock **On**, you can tap **Use car control**. ZeekrMate checks the connected key and the latest reading again when you tap.
- **See where each setting came from.** Key settings now show Bluetooth readings when cloud values are missing. If Bluetooth and the cloud disagree about a switch, activation stays disabled and the app explains what to check.
- **Your current mode stays selected after updating.** Car control is experimental. Each feature needs both **Switch** and **Automatic** on to read **On** in the Bluetooth report. Opening the screen leaves your switches unchanged.

## ZeekrMate 0.4.38

- **See what the car reports over Bluetooth.** With your key connected, open **Security → Digital key → Car**. The new **Bluetooth report** shows when the car last reported its approach unlock and walk-away lock settings. Each shows On when both Switch and Automatic are on.
- **Investigating an unexpected unlock?** Enable **BLE logging** under **Settings → Logs and diagnostics** before your walk. The log now records those four settings. They can help explain what was enabled, though they cannot identify the cause of an unlock on their own.
- The new report is read-only. Opening it leaves your mode, lock and unlock behaviour, and exclusion zones unchanged.

## ZeekrMate 0.4.37

- **Faster walk-away lock in Phone mode.** With Bluetooth connected, ZeekrMate can start checking the car after about half a second of consistently weak readings, down from five seconds after a drive or an unlock by another key. The time to lock still depends on the car’s response.
- A quick departure now gets a fresh vehicle check instead of reusing a completed approach check. The five-second cooldown after a lock or unlock, the Bluetooth reconnect grace period and exclusion zones are unchanged.

## ZeekrMate 0.4.36

- **Digital key diagnostics** now show the phone and car settings for approach unlock and walk-away lock separately. Logs also show which mode was active, whether the Bluetooth key was authenticated and when ZeekrMate skipped unlocking because the car already reported unlocked.
- To investigate an unexpected unlock, turn on **BLE logging** in **Settings → Logs and diagnostics** before your walk. The phone checks the key settings on relevant events and reuses readings for up to one minute. Missing values appear as unknown.
- This update leaves lock and unlock behaviour, distance settings and exclusion zones unchanged.

## ZeekrMate 0.4.35

- **Bluetooth digital key** fixes a vehicle identification error in 0.4.33 and 0.4.34. The phone or watch could detect your car but reject its signal before connecting. On the phone, this could prevent approach unlock and walk-away lock.
- Your passive entry mode, lock timing, distance settings and exclusion zones stay the same. After updating, check that the doors lock when you walk away.

## ZeekrMate 0.4.34

- **Bluetooth digital key** can now start a faster search when your phone detects steps but misses the usual motion signal. This gives the phone another chance to find your car for approach unlock and walk-away lock.
- Each search lasts up to 15 seconds. Searches triggered by steps start at least 20 seconds apart and stop as soon as your car is identified.
- Diagnostic logs now show how many signals were received and why some were ignored. Your passive entry mode, distance settings and exclusion zones stay the same.

## ZeekrMate 0.4.33

- **Approach unlock** is more reliable around other cars. ZeekrMate checks that the Bluetooth signal matches your digital key’s vehicle before connecting, even when another car has a stronger signal.
- **Bluetooth recovery** now closes failed connections so your car can reconnect. Late responses from an old connection no longer interrupt the new one.
- Your passive entry mode, distance settings and exclusion zones stay the same.

## ZeekrMate 0.4.32

- **Walk-away lock in Phone mode** can now lock the car after a drive or after you used another key, even when Bluetooth stays connected. After five seconds of consistently weak signal, ZeekrMate checks that the car is parked and unlocked before sending the command.
- If ZeekrMate can’t confirm the car’s status during that check, it alerts you to check the lock.
- **Approach unlock** now refreshes a stale report even if a location check just finished. It still requires a parked, locked report from the last 15 seconds.
- Your passive entry mode and exclusion zones stay the same.

## ZeekrMate 0.4.31

- Choose **Phone**, **Car** or **Manual** under **Security → Digital key → Passive entry**. Your existing phone settings and calibration carry over.
- **Car is experimental.** It keeps the Bluetooth key connected while the car handles locking and unlocking. ZeekrMate checks that both car switches are on for the connected key before activation.
- Changing either car switch puts ZeekrMate in Manual. If a setting is unconfirmed, tap **Refresh** to check again without resending the change. Turn off both car switches before returning to Phone.
- Home and other exclusion zones pause this phone’s background key. Other keys and the car’s own rules can still operate. Test Car mode outside your zones with a backup key and verify that the doors lock.

## ZeekrMate 0.4.30

- Settings now uses the same section headings, icons and spacing as Vehicle and Security. Your car’s controls, app preferences and support options each have their own group.
- On the 009, open **Settings → Paint & grille** to preview both finishes. On other models, look for **Paint colour**.
- Settings keeps your place when you return from a detail page, including when you scroll down to Support.

## ZeekrMate 0.4.29

- Settings now groups your account, vehicle, preferences and support in one list. Classic, Light and Dark share the same layout.
- Open **Settings → Vehicle appearance** to preview paint colours and, on the 009, grille finishes.
- Customise the dashboard and widget together under **Quick actions & widget**. Slide to unlock stays on the main Settings screen.
- Find release notes and downloads under **App updates**. Alert delivery and encrypted log exports are under **Logs and diagnostics**.
- Long settings values wrap below their labels. The bottom navigation keeps labels on one line at larger text sizes.

## ZeekrMate 0.4.28

- When your car is parked in an exclusion zone such as Home, walking nearby no longer starts a high-power Bluetooth scan. The same applies while your watch is using the key. The phone also stops scanning when Bluetooth is off or the key is removed.
- The phone can go back to sleep sooner after connecting to the car. Bluetooth logs now show how long the digital key kept the phone awake.
- Open **Settings → Logs and diagnostics → Car alerts** to see how ZeekrMate received your latest alerts. In Classic, look under **Settings → App**.
- This build uses inbox checks for alerts. While your digital key is active, ZeekrMate checks every five minutes. Instant Firebase push is unavailable in this release.
- The Wear OS app is smaller after removing phone-only notification libraries.

## ZeekrMate 0.4.27

- Auto-unlock now checks for a recent report that the car is locked, stationary and powered off. If one refresh can’t confirm that, ZeekrMate skips this approach. You can still unlock manually.
- Phones without a stationary sensor can return to idle after a walk. Bluetooth reconnects now wait for changes when the connection or scanner is healthy.
- Background inbox checks skip categories with confirmed, unchanged summaries. ZeekrMate still checks for messages every five minutes and rechecks all categories every 30 minutes while online.
- This update also improves charging controls, fridge status in the widget, journey exports, Android Auto permission handling and translations on phone and watch.

## ZeekrMate 0.4.26

- When the phone moves clearly outside Home while the unlocked car is still nearby over Bluetooth, ZeekrMate checks once whether the car has left. Automatic locking and unlocking stay paused until the car confirms departure. This replaces repeated checks after unlocking.
- When Bluetooth reconnects during a trip from Home, the digital key now distinguishes that from walking up to the car. Unlock retries wait for a fresh nearby signal.
- You can discard edits to a charging schedule. The map handles scrolling and recentering more reliably, and widget action messages clear without another vehicle refresh.
- This update also improves distance calibration, protected settings recovery, Android Auto connections and Wear OS layouts.

## ZeekrMate 0.4.25

- After ZeekrMate unlocks the car on approach, walk-away lock can respond to two weak Bluetooth readings about half a second apart while the phone is still connected. A recent automatic lock or unlock still has a five-second cooldown.
- Running or replaying distance calibration now leaves the car’s own approach-unlock and walk-away-lock settings as you set them.
- The car-side settings in Developer mode now check the selected car and this phone’s digital key. If the service can’t confirm a setting, ZeekrMate shows **Unconfirmed** and offers **Refresh**.

## ZeekrMate 0.4.24

- Approach unlock now waits for the car’s acknowledgement through a brief Bluetooth signal dip. This prevents a second unlock during the same approach.
- The SIM balance card lines up with the Vehicle page. Rename is in the vehicle menu, and climate controls show fitted seats on the correct side for right- and left-hand-drive cars.
- Tabs remember their place for the selected car. Location adds Copy address, Recenter and Retry. Departure deletion is in the editor and still asks for confirmation.
- Saved regional settings survive restarts, and digital-key setup follows a region change immediately. The app offers recovery if Android loses access to encrypted settings.
- Digital-key and Android Auto diagnostics omit raw connection payloads and Wi-Fi credentials. This release also improves Android Auto connection handling and Wear OS background cleanup.

## ZeekrMate 0.4.23

- The digital key resumes listening when Bluetooth turns back on, even if a Home exclusion was active when it turned off.
- If you start walking while ZeekrMate still thinks the car is at Home, it checks the car’s location again. Approach unlock and walk-away lock can resume once the car reports it has left. Both stay paused while the car is confirmed at Home.

## ZeekrMate 0.4.22

- **Home exclusion** now starts checking the parked location as soon as Bluetooth detects the car. Approach unlock can use that reading before sending the command. If the location is still unknown, your usual proximity settings apply.
- **Walk-away lock** now treats a Bluetooth lock and the following disconnect as one departure. A vehicle report received after the lock can confirm it even if the report predates the disconnect. A late confirmation clears the lock warning.
- **Sentry notifications** now say “Sentry turned on after walk-away lock” once the car confirms Sentry is on. Switch events that do not identify a setting remain available in Messages.

## ZeekrMate 0.4.21

### Home exclusion zones

When ZeekrMate knows your car is parked at Home or in another proximity exclusion zone, it disconnects the background Bluetooth key and stops advertising it. Walking past the car should leave the locks alone. Manual Lock and Unlock remain available. The app remembers the parked location across restarts. Outside a zone, or when the location is unknown, your configured proximity rules apply.

### Vehicle controls

- Closing the charge port requires a confirmed disconnected cable. If the reading is missing, the phone, widget and watch offer a refresh.
- Remote parking waits for the vehicle to confirm a start, continuation or pause. Movement controls expire if feedback stops, and Stop remains available.
- Incomplete trip data is reported during CSV export. Schedule and charge-limit reads check the vehicle service result before displaying it.
- The widget restores its address when location sharing resumes. Climate controls preserve unknown A/C power readings.

### Wear OS and Android Auto

- The watch checks the selected vehicle and refreshes stale charging data before acting. Older phone versions get an update hint when charging status is ambiguous.
- Android Auto Enhancement now asks you to approve the paired head unit’s certificate in Settings. Compare its fingerprint with a trusted copy before approving. A changed certificate requires fresh approval.

## ZeekrMate 0.4.20 · 2026-12-10

### Climate, charging and schedules

- Rapid cool and Rapid heat start the A/C even when the target temperature is already selected. Tapping Stop cancels a pending temperature change.
- If the 009 fridge reports its temperature without its power state, the phone and widget show Unknown. The fridge screen lets you refresh before toggling power.
- A failed charging-schedule read offers Retry. Creating a departure waits for the car to confirm which slots are available.
- Cabin, fridge and scheduled temperatures follow your display-unit preference. A/C remembers the target for each account and car.

### Vehicle status, sharing and updates

- Widget refreshes retry temporary failures and keep the vehicle report time separate from the phone’s last check. A configured Sentry shortcut stays visible when its reading is unknown.
- Settings changes survive a simultaneous account refresh. Invitation checks show errors, accepted cars are confirmed against the garage, and an expired final share clears the selected car.
- Journey exports flag a partial CSV if a later page fails. An already-downloaded update can be installed after its download history expires. The app checks the file and signer again and clears superseded downloads.
- Leaving a held remote-parking control in developer mode releases it in both layouts.

### Wear OS

- Watch controls use the car and account shown when tapped. A late reply belongs to its original action. Opening the watch refreshes stale readings, and climate follows the phone’s temperature unit.
- Update both the phone and watch apps to use the new watch controls.

## ZeekrMate 0.4.19 · 2026-12-10

- A confirmed lock from another control now allows a subsequent return to unlock the car. A confirmed parked location inside an exclusion zone pauses automatic proximity actions. Outside the zone or with location unknown, the configured approach and walk-away rules apply.
- Bluetooth connection checks wait for an authenticated response. The parking diagnostics have been removed from distributed builds. Android Auto Enhancement checks the installed Android Auto package and no longer downloads APKs.
- Key removal and sharing report service failures. Sharing shows the recipient, permissions and duration before sending. Revoking access checks the grant list again.
- Editing a charging window preserves battery-conditioning options. Charging, climate and fridge controls use the equipment and readings available for the selected car, including third-row seats where supported.
- Vehicle software updates use the selected vehicle and show rejected requests. Send to Car names and retains the selected vehicle.
- Departure schedules warn before discarding edits and before saving with less than 15 minutes to prepare. Trip recording waits for confirmation, and capped trip exports report their limit.
- The map and widget distinguish location restrictions from failed refreshes. The widget dates cached locations. Wear OS shows unknown lock and charge-port readings, and diagnostic exports include the app version and build.

## [0.3.1] - 2026-12-02

### Fixed
- **Sign-in works again (login outage fix).** On 2 December 2026 a Zeekr server-side change started
  rejecting the app's sign-in for everyone - the login step failed with an internal "user check" error.
  The app had been identifying itself with an outdated app build-name and a placeholder ("emulator")
  device name, which the server now blocks. It now presents a current app identity and your phone's real
  device model, so sign-in succeeds again in every region. Thanks to the zeekr_ev_api community for
  diagnosing the root cause.

## [0.3.0] - 2026-11-25

### Added
- **A completely new look.** The whole app has been redesigned with a cleaner, more modern interface,
  and a theme setting to pick Light, Dark, or Auto (follow the system). The classic dark cockpit look
  is still available if you prefer it.
- **Speed-camera HUD now works without a Waze key.** The fixed speed-camera overlay (from the open
  GATSO / OpenStreetMap feeds, including Brazil) runs on its own - you no longer need a Waze API key
  for it. A Waze key still adds the live police layer on top. The cluster shows "Cameras: N" in
  cameras-only mode.
- **Windshield / auxiliary HUD support.** Cars that route their secondary navigation projection to a
  windshield (auxiliary) display, rather than the instrument cluster, are now supported for the HUD.

### Fixed
- **Android Auto no longer starts when you are not at the car.** It now starts only when your car's
  Bluetooth is actually connected (and advertises Android Auto), so opening another app (e.g. the
  official Zeekr app) while away from the car can no longer wake the head-unit link.
- **Android Auto projection is far more robust.** The link to Android Auto is made self-clearing: if
  the car's Wi-Fi drops or the projection goes silent, the connection is closed cleanly so Android Auto
  frees up instead of getting stuck, and it reconnects on the next approach without needing a restart.

## [0.2.9] - 2026-11-23

### Added
- **Animated car on the Vehicle tab (Zeekr 7GT and 7X).** For these models the Vehicle tab now shows a
  rendered car, painted to match your car's real colour, that animates as you use the controls: doors,
  windows, frunk and boot open and close, the headlight flash plays, and it shows motion and a charging
  glow. It uses your car's steering side (right- or left-hand drive) so the near doors are the correct
  ones. Other models keep the classic hero card, and more models will follow.
- **Choose your own speed-camera feeds (Android Auto Enhancement).** The cluster camera and red-light
  alerts now pull from a list of open GitHub feeds you can edit in the Android Auto tab - add your
  region's feed (as owner/repo) with no app update needed. Brazil is included by default alongside the
  existing Europe/Canada feed, thanks to apgneto's open Brazil camera dataset.

## [0.2.8] - 2026-11-22

### Added
- **Android Auto Enhancement (optional, experimental; off by default).** A new tab that improves Android
  Auto on the car's screen. It adds EV routing to Google Maps, so Maps plans your route around the battery
  and charging, and it can show Waze police alerts on the instrument cluster in place of the secondary
  map. It is opt-in behind a single on/off switch and needs Android 13 or newer. It only ever starts when
  your car's Bluetooth connects and the head unit is a Zeekr - it only ever bootstraps against a Zeekr
  head unit, so a stray Android Auto device just does nothing. The Android Auto certificate it needs is fetched and kept
  current silently in the background; you are only shown a certificate button if it genuinely cannot be
  read. The tab walks you through the one-time Android Auto setup (enable developer settings, turn off
  Wireless Android Auto, start the Head unit server) with links to the guides.

### Changed
- **The bottom tab bar now scrolls sideways.** With the extra tab the navigation bar scrolls horizontally,
  with left and right arrows that appear when there are more tabs off-screen, so every tab stays reachable
  on any phone.

### Fixed
- **Sign-in no longer reverts your region to Europe.** On the Settings sign-in, choosing a non-EU region
  (for example Australia / SEA) could silently snap back to EU the instant you tapped Sign in, so the app
  logged in to the wrong servers and sign-in failed. Your chosen region is now kept. (#77)
- **Norwegian wording for walk-away lock.** The texts said "bortgang" (which reads as "passing away")
  instead of "avgang", with one approach line also phrased backwards. Corrected throughout. Thanks to
  Arnfinn Bakke for the catch.
- **Seat heating and cooling no longer snap back a level.** Cycling a seat through its levels quickly
  (for example low to medium to high to off) could leave it stuck on an in-between level: a slightly
  stale status update from the car would overwrite the level you had just set. The app now holds your
  choice for a few seconds after you tap and sends a single command once the taps settle, so a fast
  cycle to off goes straight to off. Thanks to David for the report.
- **The fridge now stays on in the app.** The fridge on/off state was forgotten whenever you left the
  Vehicle tab or the app went to the background, so the fridge tile snapped back to Off even though the
  fridge was still running. People then re-toggled it to match, which sent a real Off to the car and
  switched the actual fridge off. The on/off state is now remembered (like the temperature already was),
  so it survives tab changes and restarts. (#79) Thanks to the testers who reported it.

## [0.2.7] - 2026-11-21

### Added
- **Home-screen widget.** A resizable OpenZeekr quick-action widget for your Android home screen - a
  Lock/Unlock toggle, Trunk, Charge port, Flash + honk and a Sentry toggle - that fire straight to the car
  without opening the app. The buttons shown adapt to the widget's size (lay all five in a row when it is
  wide, stack when it is tall), the Lock and Sentry tiles flip to reflect your last action, and a command
  to a sleeping car reads "Car offline - move closer or wake it" rather than a raw error. Signed-out taps
  just say "Open app to sign in". (#69)
- **"Session rejected" banner with a one-tap re-check.** If the app keeps getting turned away by the
  server (an expired or wrong-region sign-in), the Vehicle screen now shows a calm banner explaining that
  this usually means the wrong region is selected, with a "Re-check now" button that retries straight
  away. No more silent failures where nothing works and nothing says why.

### Changed
- **Opening the trunk is now one tap, no confirmation.** The trunk tile fires directly, like lock/unlock.
  When your phone key is connected over Bluetooth (or on a powered tailgate) it reads "Open" and actually
  opens the boot; a cloud-only car that can only unlatch honestly reads "Unlock". (#69)
- **Approach-unlock and walk-away-lock now work fully offline.** Whether you are inside one of your
  exclusion zones (e.g. "Home") is now judged from your phone's own location first, instead of the car's
  cloud position. The phone is right next to the car as you walk away, so this needs no connectivity and
  works in a concrete garage or when the servers are down. The car's cloud position is used only as a
  fallback when the phone has no fix.
- **Much quieter diagnostic logs.** When HTTP logging is on, the app no longer dumps every request and
  response header (that was drowning the log). It keeps the request line, the result and its own summary
  lines, so the Bluetooth/proximity traces you actually need now survive in the on-device log.
- **Your country follows your account.** After sign-in the app adopts the country your account reports,
  so a non-EU user whose region defaults to a different country (for example an Australian on the
  Australia/SEA servers) no longer sees the wrong country code.

### Fixed
- **Sentry trusted areas no longer block your digital key.** A Sentry "trusted area" was being treated as
  a proximity exclusion zone, so a Sentry Home area silently switched off approach-unlock and walk-away-
  lock even when you had set no proximity zone at all ("proximity doesn't work"). The two lists are now
  fully independent: only the dedicated proximity exclusion zones affect the key; Sentry areas affect only
  Sentry.
- **The app stops hammering a dead server.** When sign-in is being rejected, the online heartbeat now
  backs off (waiting longer between tries, up to a few minutes) instead of retrying every 30 seconds
  forever. It snaps back to normal the moment it succeeds, or when you tap "Re-check now". This also
  spares the car's 12V battery.

### Notes
- **Car-side passive entry is run by the car, not the app.** The developer "Car-side passive entry"
  controls and the exclusion-zones screen now make clear that once you arm the car's own approach/walk-
  away behaviour, the car runs it everywhere - the app's exclusion zones cannot hold it back, so it can
  trigger at home too. Whether the car honours it at all depends on your market and firmware.

## [0.2.6] - 2026-11-18

### Added
- **Two more languages: Norwegian (Bokmål) and Arabic.** That brings the app to 27 languages. Arabic lays
  the whole app out right-to-left. Both follow your phone's language automatically.

### Security
- **Removed a hardcoded account token from the login path.** A contributed change in 0.2.5 left a real
  account token in the code as a login fallback. A login that cannot obtain a proper token now fails
  cleanly instead of falling back to it (which could have signed you in as the wrong account). If you ran
  0.2.5, sign out and back in to be safe.
- **Your password is never sent unencrypted.** Login now refuses to proceed if the password public key is
  missing, instead of ever falling back to sending the password in the clear. (#62)
- **The digital key is pinned to your car only after it proves itself.** The car's certificate is now
  pinned after the car has proven it holds the matching private key, not on first sight of a (replayable)
  certificate, and all pins are cleared when you remove the key. This closes a gap where a relay/fake car
  could have been pinned. (#54)
- **Config export leaves your login out by default.** Exporting your configuration no longer copies your
  account password or session tokens unless you tick a box; the clipboard copy is also flagged sensitive so
  modern keyboards keep it out of their history. (#61)
- **The Apple Wallet (CCC) pairing password is no longer written to the log,** and its clipboard copy is
  flagged sensitive. (#56)

### Fixed
- **Non-EU login works again (Australia / SEA, and others).** 0.2.5 reset the selected region back to the
  EU servers on every launch, so non-EU accounts could no longer sign in (they could on 0.2.4). The region
  and its hosts are now kept, and SEA/EU keep the account app-id they used before 0.2.5.
- **"Remove key" no longer claims success when it failed.** If the cloud revoke does not go through, the
  key is kept so you can retry, instead of wiping it locally while it stays valid on the car.
- **Sign-out clears more.** It now also removes the remaining session tokens, your saved home/work zones,
  the paired-phone identity and the auto-Sentry / proximity toggles, not just the main login. (#59)
- **Exporting your config asks first.** A confirmation now warns that the copied text contains your
  password, tokens and keys in plain text before anything is copied.

## [0.2.5] - 2026-11-17

### Added
- **OpenZeekr now speaks 25 languages.** The whole app is translated into Bulgarian, Croatian, Czech,
  Danish, Dutch, Estonian, Finnish, French, German, Greek, Hungarian, Irish, Italian, Latvian, Lithuanian,
  Maltese, Polish, Portuguese, Romanian, Slovak, Slovenian, Spanish and Swedish, plus Latin American
  Spanish and Brazilian Portuguese. It follows your phone's language automatically, and falls back to
  English everywhere else (including Ireland and Malta).
- **Set the walk-away lock distance on its own.** How far you walk before the car locks itself is now a
  separate "Lock distance" setting (Setup, next to the approach sensitivity), instead of being tied to the
  approach-unlock distance. The two are kept from overlapping so the car can't lock and unlock in a loop.
  (#44)

### Fixed
- **Latin America (Brazil) now works end-to-end.** Login, the API endpoints and Digital Key provisioning
  are fixed for the LA region (tested on a Zeekr 7X in Brazil): the right gateway and login parameters, and
  the newer LA production key / VIN crypto format. Thanks to apgneto for the fix and testing. (#48)
- **Charge limit now lands on exactly 60% / 90%.** Some slider stops were showing and sending 59% / 89%
  because of a rounding error; the limit now snaps to the clean value. (#46)
- **Trusted areas now go by the car's location.** The zones where approach-unlock and walk-away-lock are
  held off (home, work) are now checked against where the car is actually parked, not your phone's
  position, so they stay reliable even when indoor GPS drifts. Still an experimental feature. (#42)

## [0.2.4] - 2026-11-10

### Added
- **Share your car by email.** A new Car sharing screen (Security tab) lets you see everyone the car is
  shared with, share it with someone new just by entering their email, and revoke anyone's access - all
  without opening the stock Zeekr app. The person you share with gets an invite in their Zeekr app to
  accept.
- **Turn trip logging on or off, and export your trips.** The Journey log screen gains a "Record trips"
  switch and a CSV export with a date-range picker (last 30 / 90 / 180 / 365 days, or a custom range), so
  an export stays manageable even after years of driving. (#39)
- **Rapid cool / rapid heat.** One-tap buttons to quickly cool or warm the cabin. (#24)
- **Trusted areas can keep the car unlocked (experimental, not fully tested).** The geofenced zones you
  set for Sentry (home, work) can now also hold off walk-away auto-lock there, so the car stays unlocked
  on your own driveway. This one is new and not fully tested yet. (#42)

### Changed
- **Clearer "Car not in range" message** when a Bluetooth lock/unlock can't find the car, and it only
  hands off to background proximity scanning when you actually have an approach/walk-away feature on.
- **Password-manager friendly sign-in** and an updated build toolchain (Kotlin 2.1 / newer Compose). (#31)

### Fixed
- **Setting up a digital key on a shared car works again.** A regression had broken Bluetooth-key setup
  on cars shared to you (it was using the owner-only path and getting rejected); OpenZeekr now uses the
  correct shared-key path.
- **Departure schedules are no longer rejected as "too close to departure time."** A departure set days
  ahead was being refused by the car; it now sends a real next-occurrence time and takes effect. (#36)
- **Actions that need the car locked now say so.** Sentry and other lock-only functions no longer report
  success when the car is unlocked - OpenZeekr checks first and asks you to lock the car. (#41)
- **"Mark all as read" actually clears the badge.** It now marks every unread message across all inbox
  pages and categories, with on-screen confirmation.
- **Force-unlock panel no longer pops up when a call wakes the screen.**
- **Departure day picker** no longer clips Saturday and Sunday off the edge of the dialog.
- **The "Clear" button** in Settings no longer wraps to "Cle / ar".

## [0.2.3] - 2026-11-01

### Added
- **Separate switches for auto-unlock and auto-lock.** "Unlock on approach" and "Lock on walk-away" are
  now two independent options, so you can turn on one without the other.
- **Auto-enable Sentry when the car locks, with trusted areas.** Optionally arm Sentry every time the car
  locks on walk-away (or a manual lock), and define geofenced exclusion zones - home, work - where it
  won't. Add a zone from your current location, or by dropping a pin anywhere on a map with an adjustable
  radius. If your location can't be determined it errs toward NOT arming, so it never arms at a trusted
  spot by mistake. Lives in the Security tab, next to the manual Sentry toggle.
- **Lock-screen volume shortcut (opt-in).** Control the car without unlocking your phone: on the lock
  screen, double-press Volume Up to unlock the car and Volume Down to lock it. A small panel shows the
  gesture plus an "Unlock phone" button; face unlock still works and closes the panel instantly. Only
  available when a secure screen lock is set, and gated behind a clear warning - anyone holding the locked
  phone who knows the gesture can open the car.
- **Approach-unlock and walk-away-lock now work on phones without a wake-up motion sensor.** These phones
  previously couldn't reliably notice you walking up to or away from the car in the background. OpenZeekr
  now uses the significant-motion sensor, and - while you're in the car - treats the car's Bluetooth
  (hands-free) disconnecting as you step out as a fast "you've left" signal, so it doesn't have to keep
  the CPU awake while you drive.
- **Per-category notifications.** Car messages now arrive on separate channels - charging, security,
  vehicle, updates, service, news - so you can silence any one of them independently. (Thanks calvinbui, #33.)

### Changed
- **Zero background cost when proximity is off.** With both approach-unlock and walk-away-lock disabled,
  OpenZeekr stops all background scanning entirely; manual lock/unlock just connects on demand.
- **The car-location map follows the car live.** It updates as the car moves without leaving and
  re-opening the tab.
- **Sign-in works with password managers.** The email and password fields now expose autofill and
  Next/Done keyboard actions. (Thanks calvinbui, #30.)

### Fixed
- **No more false auto-lock while you unload the boot.** A brief signal dip from your body blocking the
  car as you stand at the tailgate no longer fires a walk-away lock a few steps away; it waits until
  you've genuinely moved off.
- **Walk-away lock is now verified, and retried if a door was open.** The car's "locked" reply only means
  it received the command, so OpenZeekr now checks the car actually locked. If a door or the boot was
  open it warns you and locks the car automatically once it's closed (within a few minutes), and Sentry
  only auto-arms once the car is confirmed locked.
- **Unlock when you return to the car without having left Bluetooth range.** If you parked, stepped a
  short way off and came back (a petrol station, for example) without the connection ever dropping, the
  car now unlocks on your return instead of staying shut.
- **No more repeated "Sentry armed" notifications** at the same spot.
- **The car pin no longer drags around when you touch the location map** - it's a display pinned to the
  car, not a movable marker. (The movable pin + radius circle is now the map picker for Sentry zones.)
- **Correct colour for the 7X "Shadow Blue (including silver roof)" paint.** (Thanks calvinbui, #32.)
- **Clearer phone-placement prompt** in the first digital-key calibration step. (Thanks calvinbui, #29.)

## [0.2.2] - 2026-10-22

### Added
- **Wear OS watch: battery, climate and charging, not just lock/unlock.** The watch app now shows a
  dashboard-style charge gauge around the screen - live battery percentage and range, coloured by
  level (green when high, through yellow and orange to red when low) and filling bottom-left to
  bottom-right as a car gauge does.
- **Climate from your wrist.** Set a target temperature with - / + and turn the A/C on or off with a
  single switch that follows the car's actual state.
- **Charging from your wrist.** Open or close the charge port, and once the port is open and the
  cable is plugged in, start or stop charging - each button reflecting what the car is doing.
- **Lock as a slide switch.** Lock and unlock are now one switch that shows whether the car is
  locked, and flips as soon as you act.
- **The watch keeps working when the car is offline.** Lock and unlock run over the watch's own
  Bluetooth key and stay available even when the car has been off the network for days; climate and
  charging (which need the cloud) grey out until the car is reachable again, instead of looking
  available and silently failing. The watch sends those through your phone, so no account or keys
  ever live on the watch.

### Fixed
- **Charging speed shows during DC fast charging.** On a DC charger the app showed "Charging" with
  no kW figure, because the DC charger's current and voltage were never read from the car's status.
- **Background detection recovers if the phone's Bluetooth drops it.** If the phone's Bluetooth chip
  stopped the background search for the car, OpenZeekr never restarted it until the app was
  restarted. It now re-arms itself. (Thanks to clydebarrow, PR #25.)
- **Unlock on approach works with the phone locked (Samsung and others, #21).** When the phone had
  been locked for a while, reconnecting to the car could silently wait until you woke the screen, so
  the car only unlocked once you unlocked your phone. Reconnecting now works with the screen off,
  including when you were using the phone and then put it in your pocket.- **Faster, more reliable reconnects.** OpenZeekr now connects straight away when the phone's
  Bluetooth spots the car, without a second search. It stops trying an old car address once the car
  has changed it, and gives up on a stalled connection attempt after 12 seconds instead of waiting
  much longer.
- **The key connection is checked while you walk up, not at the door.** Approach unlock now confirms
  the car still accepts the key session as you approach, and refreshes it early if not, instead of
  failing and reconnecting when you reach the handle.

### Changed
- **Proximity now follows your walking.** When you start walking, OpenZeekr listens for the car at
  full speed (so it is noticed within about a second, phone in your pocket), easing off after five
  minutes of walking and stopping completely 30 seconds after you stop. While you stand still it does
  nothing at all, so it uses no battery; walking with the car in range, it keeps the connection ready
  to unlock as you arrive and to lock as you leave.
- **Debug logs keep 10 times more history** (5000 lines), so a log sent after a problem covers the
  whole walk away and back. Use "Share" to send it; long logs are too big to copy.

## [0.2.1] - 2026-10-09

### Fixed
- **Digital Key works again on current phones - and repairs keys the old version stranded.**
  Zeekr recently dropped some older phones (including the Pixel 6a) from the list of models allowed
  to hold a Digital Key on the 7GT. Any key OpenZeekr had created under the old phone identity was
  left stuck on Zeekr's servers in a half-created state that could never activate and that retrying
  could not fix. OpenZeekr now presents a currently-supported phone identity, so Digital Keys
  provision normally again.
- **Automatic broken-key repair.** When setup finds one of these stranded keys bound to your device,
  OpenZeekr now deletes it and creates a fresh one automatically - instead of trying, and failing, to
  reuse it. No manual delete-and-retry needed. Repair only ever touches a stuck key that belongs to
  your own device.
- **Digital Key setup no longer fails after a server rate-limit.** If Zeekr's gateway throttled the
  key-creation request while the key was in fact created, setup used to stop with an error. It now
  recognizes that the key already exists and carries on.
- **Software updates on shared accounts.** Checking for and installing updates is an owner-only
  action on Zeekr's side. Shared (non-owner) accounts used to see a confusing "Current version:
  Unknown"; the Updates tab is now hidden for shared accounts, with a clear "managed by the car's
  owner account" message as a safety net.
- **Session expiry is handled cleanly.** When your sign-in expires, OpenZeekr now drops you to the
  sign-in screen with "Session expired - please sign in again" instead of silently retrying with a
  dead token.

### Changed
- **Reported device identity updated to a modern Pixel (Pixel 7 / Android 16).** This is only what
  Zeekr's backend sees when checking Digital Key eligibility and looking up calibration; it changes
  nothing about your actual phone.

### Developer tooling
- A dev-only (developer mode) **Cancel update** button to abort an update assignment that froze
  mid-install and is blocking remote control. The request is validated live, but a deeply stuck
  assignment may still need Zeekr or a dealer to clear it server-side.

## [0.2] - 2026-10-02

### Added
- **Software updates - the full flow.** The Updates tab now drives your car's software update end to
  end, like the official app: it shows the available version and release notes, follows the car's
  **download progress live** (with a percentage), and lets you **Install now** or **Schedule install**
  for a later time. While an install is scheduled you can still install it now or pick a different time.
- **Live update status.** Once an update is downloading or installing, the tab tracks the whole
  lifecycle on its own - Downloading, Ready to install, Vehicle self-check, Installing, Finalizing,
  Installed - updating in real time from the car's own status pushes, with no need to tap Refresh.

### Changed
- The Updates tab loads the current update status automatically when you open it.

### Developer tooling
- Cross-platform `verify` Gradle tasks (build + test + lint), a baselined Android Lint gate, an
  `.editorconfig`, and a toolchain preflight that fails early with an actionable message on a wrong
  setup. Thanks to Erik Günther. (Lint runs under `verify`/`check`, not the normal app build.)

## [0.1.9] - 2026-10-01

### Added
- **Live speed on the hero card.** When the car is being driven, the home card shows the
  current speed; while it's parked you get the normal card. Updates refresh faster while
  driving (and only while the app is open).
- **Software updates tab (experimental).** A new "Updates" tab checks whether your car has a
  new software version available. It's under development - it can only check for now, not
  install - and on most setups the check needs credentials it won't have, so it may be
  unavailable.

### Fixed
- **Crash on startup (introduced in 0.1.8).** On setups without the optional inbox
  credentials (which most people don't have), the app could crash right after the main
  screen. Those overseas-app features are now simply unavailable when the keys aren't set,
  instead of taking the app down. Thanks to Fredrik for the report and diagnosis.
- **Approach unlock** now triggers when you reach the car even if your phone had already
  connected to it as you walked up. Previously it only unlocked if the key was still linking
  at the moment you arrived, so walking up to an already-connected car often did nothing. It
  still unlocks only once per approach and re-arms after you walk away.
- **Rear seat ventilation** buttons no longer show on cars that don't have the feature (e.g. a
  7GT with heated-only rear seats). The Climate tab now follows the car's actual fitted
  ventilation zones instead of a generic four-seat layout. Thanks to Atarinside (issue #20).

### Changed
- **Walk-away auto-lock** now waits until you've clearly left the car before locking - it was
  locking too soon, as little as a step back from the door. The unlock and lock points now use
  one consistent gap (calibrated or not).
- **Calibration** step 2 now says "the driver's side" instead of "to the left", so it's correct
  on right-hand-drive cars (left for LHD, right for RHD).
- **Bottom navigation** adapts to the screen: it keeps labels where there's room and falls back
  to clean icons on smaller / large-display screens, so the tabs never crowd.

## [0.1.8] - 2026-09-30

### Added
- **Approach unlock & walk-away lock.** The car can unlock as you walk up to it and lock
  itself as you walk away, over the BLE digital key. Because every phone-and-car pair is
  different, this is set up with a quick, one-time **"Calibrate at your car"** walk in the
  **Key** tab: you stand at four spots around the car once and OpenZeekr learns your phone's
  real signal at the door and at ~6 m. Approach unlock stays off until you've calibrated, and
  the sensitivity (very close / close / far) is then based on your measured distances instead
  of one-size-fits-all guesses. The digital key itself still sets up from your account with no
  car present - only approach unlock needs the at-car walk.

### Changed
- **Bottom navigation** now shows every tab at once on any phone - tabs are no longer pushed
  off the edge of the screen where they can't be found.
- **Scaling on any phone.** The home dashboard, stat row and control tiles now fit correctly
  on phones with a large display size or font size, instead of wrapping or clipping (e.g.
  "Locked" or "578 km" splitting across lines).
- The **donate link** in Settings now opens when tapped.
- Passive-entry setup and proximity calibration are consolidated in the **Key** tab.

### Fixed
- **Paint colour.** Cars (for example the 7GT) no longer show the wrong colour - the real
  exterior paint is read from your account and is matched even when the colour name comes back
  localised.
- **Car name.** The top bar now shows your car's real name or nickname (including a name you
  set in the official app) instead of an internal model code.
- **Charging speed.** Three-phase AC charging now reports the correct power (about 11 kW)
  rather than a third of it.
- **Windows tile** now uses a car-window icon instead of the Windows logo.
- **Notifications badge.** The unread count now goes down as you read messages or tap
  "mark all read" - previously it could stay stuck at the total.
- **Login.** A clearer message when an account can't be found in the selected region, instead
  of a bare error code.

### Digital key
- Fixed the constant Bluetooth **pairing-request buzz** some phones got near the car. Pairing
  is now used only briefly during calibration and is cleared straight afterwards.
- Self-calibration now completes under OpenZeekr's own key - the groundwork that makes the new
  at-car approach-unlock calibration possible.

## [0.1.7] - 2026-09-24

### Added
- **Multi-car switcher.** Switch between every car on your account (owned and shared)
  from the car-name dropdown in the top bar. The hero card, live status, capabilities
  and remote controls all follow the selected car. Cars can be renamed individually.
- **Accept shared cars in-app.** When someone shares a car with you, OpenZeekr now shows
  an Accept / Decline prompt (with the owner, model, granted access and expiry) so you no
  longer need the official app to accept. There is also a "Check for shared cars" button
  in Settings.
- **Fridge / cool-box control.** On/off plus a target-temperature sheet, for cars that
  have the powered fridge.
- **Sun-shield control.** Rear sunshade open/close (e.g. on the 7X), matching the stock
  app's "Sun-shield".
- **Vehicle stats card.** Odometer, distance and time until the next service, and the
  12 V auxiliary battery voltage (shown amber when low).

### Changed
- The charge tile is now labelled **"Charge & more"** so it's clear it opens all the
  charge settings (charge limit, scheduled charging, battery pre-conditioning, and
  port open/close), not just the port.
- The quick-action grid reflows into clean rows of four - controls a car doesn't have no
  longer leave a hole, and a short final row is centred.
- Each car now renders with the correct model artwork and colour for its VIN.

### Fixed
- The hero card now shows the correct car when switching vehicles - previously it could
  keep rendering the first car's model and colour for every car on the account.
- The fridge tile is no longer shown on cars that only send fridge *alarms* but have no
  remote fridge control (a false positive).
- Sunroof and sun-shield controls now appear only when the car actually supports them.
- When a shared car's access ends, it is removed from the switcher and the top bar no
  longer stays stuck showing the removed car's name and VIN.

### Digital key
- Removed the experimental pairing frame introduced in 0.1.6 that could corrupt the car's
  stored key and break entry/start. Real pairing data is device-native and cannot be
  faked, so OpenZeekr no longer sends it.
- Fixed key-slot exhaustion: removing and re-sharing a key now frees the slot correctly.

## [0.1.6] - 2026-09-23
- SEA / Australia login support, logout-then-relogin fix, and gzip response handling.

## [0.1.5] - 2026-09-23
- Capture and share the login logs from the setup screen; fix the setup spinner buttons.

## [0.1.4] - 2026-09-22
- Share the log as a file, shared-account key minting, handshake-drop fix, 16 KB alignment.

## [0.1.3] - 2026-09-22
- Confirmed self-healing lock/unlock, handshake and scan fixes, security hardening.

## [0.1.2] - 2026-09-19
- Early beta.
