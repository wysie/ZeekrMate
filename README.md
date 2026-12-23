# ZeekrMate

ZeekrMate is a fork of **OpenZeekr**, the Android companion app created by **Emil Borconi-Szedressy**. **Wysie** develops and maintains ZeekrMate. Thank you to Emil and the OpenZeekr contributors for the vehicle controls and digital key that ZeekrMate builds on.

[ZeekrMate on GitHub](https://github.com/wysie/ZeekrMate) · [OpenZeekr on GitHub](https://github.com/borconi/openzeekr)

Open **Settings → App updates → Check for updates** to see the release notes and download the latest stable phone APK. Tap **Install update** to open the Android installer. ZeekrMate verifies the download and signing certificate first. [ZeekrMate releases](https://github.com/wysie/ZeekrMate/releases) For help reading an encrypted diagnostic export, see the [log guide](scripts/README.md).

**Settings → Vehicle updates** shows the car’s software. Before starting a download,
installing, scheduling or cancelling, ZeekrMate checks the selected car and update
again. If the update changed, refresh and review the new version before proceeding.

> 🧪 **Beta — testing in progress.** This is an experimental research project
> under active development. It's usable and being tested by early users, but expect
> rough edges and changes without notice. **Support is best-effort** — this is not a
> commercial product (at least not for now), so there are no warranties, guarantees or
> SLAs. Use at your own risk.

A reverse-engineered Android companion app for a **Zeekr (overseas / EU) vehicle** —
remote control over the Geely/ECARX TSP cloud, and a working **offline BLE digital key**
(lock/unlock at the car), with proximity unlock and remote-parking research on the
same digital-key channel.

Emil developed OpenZeekr by studying his own vehicle and app for interoperability and research.

> ⚠️ **Authorized use only.** Use this only with a Zeekr account and vehicle that
> **you own or are explicitly authorized to access.** This is a research tool, not a
> way to access cars that aren't yours.

> 🌍 **EU verified; other regions experimental.** A **region selector** (EU / SEA / LA / ME)
> picks the right Zeekr servers, project-id, country and push region for your market. Only **EU**
> has been verified end-to-end on a real car and account; **SEA / LA / ME** are reconstructed
> from the stock app's own host tables and are **untested** — bring your region's own extracted
> secrets, and use Settings › Account › Region › Advanced to correct a host if login or the digital key
> fail for your market.

## ⚠️ Read this before you start

> **This app is vibecoded, as it still being actively developed and play around with it,
> code haven't been checked against performance / bug / leaks / etc !!!**

> 🔐 **You can only be signed in on one app at a time.** The Zeekr cloud allows **one
> active session per account** — signing into OpenZeekr signs you out of the official
> Zeekr app, and vice-versa. **Strongly recommended:** create a **secondary account**,
> **share your car to that second email** from your owner account, and use the secondary
> account in OpenZeekr. That way the official app stays logged in on your main account and
> the two don't keep kicking each other out.

> **Sharing your digital key with a watch is optional.** On the phone, open
> **Digital key → Share key with a watch** and select the nearby watch you trust.
> Anyone who can use that watch may now be able to unlock and use the car.
> If you lose the watch, revoke the shared digital key from the phone. An offline
> watch can receive the removal message when it reconnects.

## Credits & thanks 🙏

This project stands on the shoulders of the community that mapped the Zeekr/Geely
cloud first. Huge thanks to:

- **[Wysie/zeekr_key_extractor](https://github.com/Wysie/zeekr_key_extractor)** — extracting the per-region app keys.
- **[Fryyyyy/zeekr_homeassistant](https://github.com/Fryyyyy/zeekr_homeassistant)** — the login / HMAC / vehicle-list cloud flow.
- **[mescon/zeekr-7x-home-assistant](https://github.com/mescon/zeekr-7x-home-assistant)** — the 3.0.x EU signing recipe and the runtime-key insight.

OpenZeekr reimplements the cloud layer independently (Kotlin/Android) and adds the
BLE / digital-key research, but the account and signing groundwork was inspired by
their work. Following their convention, **no decrypted app secrets are published here.**

## Support OpenZeekr

If you’d like to support the work that made ZeekrMate possible, donations go directly to Emil, the creator of OpenZeekr.

[Donate to Emil](https://revolut.me/emilimpd)

## What it does

Legend: ✅ working & verified · 🟡 built but **unverified** (may or may not work) · 🔴 not working yet.

| Area | Status |
|------|--------|
| **Account login** (idaas → TSP bearer) | ✅ Working (EU) — logs in and obtains the TSP bearer token |
| **DK BLE digital key — pair + lock/unlock** | ✅ **Working & verified at the car.** Reverse-engineered handshake (cert exchange → ECDH → AES-128-GCM session) + control opcodes `0x110`/`0x111`; locks and unlocks over BLE, no native libs |
| **DK cloud provisioning** (enrol our own keypair → key-info) | ✅ Working — provisions OpenZeekr's own digital key and pairs to the car |
| **Cloud remote control** (lock/unlock, climate, engine, charge, windows, flash/horn, sentry, …) | ✅ **Core verified** — commands accepted (`000000`) via the stock body shape + `X-SIGNATURE`; some commands are vehicle-state gated (e.g. refused at low battery SOC) so remain effectively unverified |
| **Unified quick action** (BLE if a DK session is connected, else cloud) | ✅ Working |
| **Foreground service** (keeps the DK BLE session connected; approach unlock/lock) | ✅ **Working at the car.** Sole owner of the DK link — holds it connected and reconnects on drop; releases it on request so the watch companion can borrow the car's single BLE slot (pause → act → resume), then reclaims it. Screen-off approach uses a hardware-offloaded presence scan (zero-CPU wake) |
| **Proximity unlock / walk-away lock (RSSI)** | In Phone mode, ZeekrMate uses Bluetooth signal strength and motion to detect an approach or departure. See [how Phone mode works](#how-phone-mode-works) for timing, vehicle checks and exclusion zones. |
| **Vehicle status** | ✅ **Working (EU)** — single GET (`vehicle/status/latest?latest=false&target=new`), tolerant JSON map (lock/doors/SOC/range/climate/odometer/tyres/location). Handles this platform's quirks: SOC lives in `chargeLevel` (not blank `stateOfCharge`); charging derived from live `chargeIAct×chargeUAct` kW (the `isCharging` flag is wrong) |
| **SIM data balance (ZeekrMate)** | The Sevenfold SIM Store (`rf-mall-h5.sf-universe.com`) provides the combined allowance, remaining data, and active plans, including paid plans, when Zeekr returns an authenticated store session. Other providers show basic vehicle-reported data usage when available. |
| **Sentry footage / live view** | 🔴 **CN-only — not available on EU (or any overseas) gateway.** `sentinel-monitoring-service` is unrouted (gateway 404 `00A01`); our request is byte-identical to stock, so it's a server-side regional gap, not a client bug. **Hidden in the app for now; back-burner** — see below |
| **Remote parking (RPA/RSPA)** | 🔴 **Not working — gated by the car.** The full schema is reverse-engineered and implemented (flow, opcodes, 500 ms dead-man heartbeat, challenge auto-answer, RSSI stream, AES-CMAC frame trailer + ECIES `cmacKey` unwrap). But at the car every request is NAK'd (`0x100a`) even with an owner key, armed on the head unit — the car only authorizes RPA for a **DK 3.0 / Secure-Element key**, which a software key can't be. Schema is available; actuation is not reachable. **Breaktrough** on talking to car, **DK 3.0** might not be needed, but to early to conclude.  |
| **Wear OS companion** (standalone watch app) | After you share the digital key from your phone, the watch can lock and unlock the car directly over Bluetooth. The watch yields to the phone when phone proximity control is active. Otherwise it can borrow the connection for a manual action. |

The digital-key handshake and lock/unlock are real and verified. RPA rides the same
`DkSession` and is byte-complete — flow, opcodes and CMAC crypto are all
reverse-engineered — but the car **refuses remote parking for a software key** (it
requires a DK 3.0 / Secure-Element key), so it doesn't actuate. See `CMAC_FINDINGS.md`
(local) for the RPA crypto derivation and schema.

## How OpenZeekr differs from the official app

OpenZeekr isn't just a re-skin — a few things work here that the stock Zeekr app
either restricts or doesn't offer at all:

1. **Digital Key works on any BLE-capable phone.** The official app's offline key is
   gated to a whitelist of Zeekr-approved phone models; OpenZeekr's key pairs and
   locks/unlocks from **any** Android phone with Bluetooth LE — no model allow-list.
2. **Proximity unlock *and* walk-away lock actually work — without DK 3.0.** Hands-free
   approach unlock / walk-away lock run off the standard digital-key BLE session, so
   you don't need the newer DK 3.0 / UWB hardware the stock flow depends on.
3. **Seat ventilation (cooling), not just heating.** The climate screen can turn on
   seat **cooling/ventilation** — the hardware supports it, but the stock app only
   exposes seat heating.
4. **Journey log export to CSV.** The full trip history (date, times, distance, energy,
   start→end location + a Google Maps route link) exports to a spreadsheet — handy for
   anyone who needs trip logs for **mileage / accounting** purposes. The official app
   has no export.
5. **Standalone Wear OS companion.** A watch app that locks/unlocks the car **directly
   over BLE from the wrist** (one tap — no proximity), usable on its own once it has
   received the key you shared from the phone. The stock app has no equivalent.

## 🔑 Getting your own keys (required — none are shipped)

OpenZeekr **never** contains any account secret. To talk to the cloud you supply
**your own** keys, extracted from **your own** app install. There are six values,
in two groups:

**1. Static, per-region keys** — `hmac_access_key`, `hmac_secret_key`,
`password_public_key`. Extract these from the Zeekr APK with
**[Wysie/zeekr_key_extractor](https://github.com/Wysie/zeekr_key_extractor)**
(`--region EU` / `SEA` / `LA`).

**2. Runtime keys** — `prod_secret` (the `X-SIGNATURE` signing key), `vin_key`,
`vin_iv`. These are assembled at runtime and aren't plain strings in the APK, so
read them from **your own** running app with a dynamic-instrumentation tool (e.g.
Frida) by observing the standard crypto primitives it initializes
(`javax.crypto.Mac` / `SecretKeySpec` / `IvParameterSpec`). See the projects above
for the current recipe per app version.

Then put them into the app (nothing is compiled in):

- **Settings → Account** → paste each value, or
- **Import JSON** in the same shape as [`secrets.example.json`](secrets.example.json).

They're stored in `EncryptedSharedPreferences` on-device only.

```jsonc
// secrets.example.json — fill with YOUR OWN extracted values
{ "hmac_access_key":"", "hmac_secret_key":"", "password_public_key":"",
  "prod_secret":"", "vin_key":"", "vin_iv":"",
  "overseas_access_key":"", "overseas_secret_key":"",
  "email":"", "password":"", "vin":"" }
```

**Optional — notifications inbox.** The message inbox lives on a *different* backend
(the overseas-app Azure gateway) with its own HMAC AK/SK auth. To enable it, supply
`overseas_access_key` + `overseas_secret_key` — the native `getNativeApplicationId()` /
`getNativeSecret()` values from **your own** app's `libenv.so` (Frida-hook those, EU/PROD).
Leave them blank and everything else works; only the bell/inbox stays off.

Car notifications have separate categories in **Android Settings → Apps → ZeekrMate →
Notifications**: **Charging & battery**, **Security & parking**, **Vehicle controls**,
**Software updates**, **Service reminders**, **News & offers**, and **Car alerts (uncategorised)**.
The persistent **Digital key** notification remains separate. Each category can be muted or
given its own sound. On upgrade, new categories inherit the old Car notifications channel's
importance/mute, sound, vibration, lights and badge settings. Per-channel lock-screen and
Do Not Disturb overrides need configuring on the new categories; this app cannot copy them.

Routing uses descriptive message types where available, with English title matching as a
fallback. Unknown messages use **Car alerts (uncategorised)**. Background pushes displayed
directly by Firebase also use this category unless Zeekr's server supplies a matching channel ID;
the app does not receive those messages before display and cannot sort them itself. This can
include security alarms, so muting this category can silence background alarms too.

When Zeekr reports a switch change, ZeekrMate uses the feature details or a
matching command receipt to name it. If the setting is unclear, the report
stays in **Messages** without a separate Android alert. Open the message for
details. A nearby lock event alone cannot identify a Sentry change.

**How to check alert delivery.** Open **Settings → Logs and diagnostics → Car alerts**. ZeekrMate shows whether this build
supports push and whether the message service accepted registration. The last
push and inbox times refer to alerts ZeekrMate posted to Android for this account.
Silent updates, old inbox history and notifications displayed directly by Firebase
do not count. If both paths carry the same message ID, only the first post counts.

Without Firebase configuration, alerts rely on the inbox. While the digital key
service is running and the inbox is configured, ZeekrMate checks the summary every
five minutes, even when push is registered. It skips unchanged categories when
the summary identifies the latest message or confirms zero unread messages.
It rechecks each category at least every 30 minutes while online. Opening the
inbox still loads the full page.

## Proximity unlock / walk-away lock

The phone and watch check each Bluetooth advertisement against the vehicle
linked to your digital key before connecting. A nearby car with a stronger
signal or a similar Bluetooth name is ignored. If setup fails, ZeekrMate
closes the failed connection so it can try again.

Choose who handles passive entry under **Security → Digital key → Passive entry**.

- **Phone** uses Bluetooth signal strength and your distance settings. Approach
  unlock and walk-away lock can be enabled independently. Leaving walk-away
  lock on keeps the Bluetooth key active even when phone approach unlock is
  off. Keep the car’s own switches off to avoid duplicate actions.
- **Car (experimental)** keeps the Bluetooth key connected and lets the car decide
  when to lock and unlock. ZeekrMate sends no automatic lock or unlock commands,
  including cloud retries. The car decides its own distances.
- **Manual** stops background key connections and both automatic actions. Manual
  controls remain available. Choosing a mode never changes the car’s own switches.

Upgrading keeps your current phone settings. If passive entry was off, it stays
off in Manual. Switching modes preserves phone distances and calibration.

**Phone key activity** shows the last automatic approach and walk-away attempts
for this phone key in the current app session. Tap the row for the time, trigger
and outcome. Bluetooth acceptance means the car acknowledged the request.
A confirmed lock requires a vehicle report. No entry means the phone recorded
no attempt in this session. Actions by other keys or the car can happen independently.

### Testing car control

Near the car, tap **Car** and **Connect** if needed. The read-only **Bluetooth
report** shows the central lock, the key settings and the time the report arrived.
**Central lock** reads **Unknown** when the door locks disagree, the car sends
an unrecognised value or the reading is over 60 seconds old. A passive entry
feature reads **On** when both **Switch** and **Automatic** are on. The report
clears when the key disconnects.

**Refresh cloud** checks Zeekr’s cloud settings for this key. If the cloud has
no reading for a switch, **Key settings** shows the connected car’s Bluetooth
switch value when available. After an edit, that row waits for a new reading.
The Bluetooth report updates automatically as the car sends its settings.

Use **Set…** to choose a value when the cloud has no reading. Editing a switch
puts ZeekrMate in **Manual** before sending the change. Choose **Phone** again
to resume the phone’s automatic actions.

When one Bluetooth report less than a minute old shows both features **On**,
tap **Use car control**. Missing cloud values are fine. If the two sources
disagree about a switch, check the settings and tap **Refresh cloud**. Without
a recent Bluetooth report, ZeekrMate needs both cloud switches **On** and
checks them again when you tap.

ZeekrMate verifies the same key is still connected before switching modes.
The button leaves both switches unchanged. Switching vehicles or replacing
the key requires a new confirmation. To return to Phone, open **Check car
settings** and turn off both car switches first.

### Saved locations

Open **Saved locations** from **Security** or **Digital key**. Add a place
using your current location or a map pin. Tap the pencil to edit its name,
move the pin, change the radius or remove it from both screens.

- **Skip automatic Sentry** prevents ZeekrMate from automatically arming
  Sentry when the phone is inside the circle. It leaves an active Sentry session alone.
- **Pause hands-free locking and unlocking** pauses this phone’s background
  key while the car is parked there in either automatic mode. The car’s own
  rules and other keys can still operate.

Turn off the switch beside the place name to suspend both rules. Turning it
back on restores the choices you made. Existing places with the same name,
pin and radius merge automatically. Places with different radii or pins stay
separate. Test automatic entry outside the relevant zones with a backup key
and verify that the doors lock.

### How Phone mode works

**Auto-unlock on approach** starts checking as soon as the smoothed Bluetooth
signal reaches your chosen unlock distance. You can stop at the door. There
is no extra wait for the signal to stay strong and no minimum step count.

When the Bluetooth key authenticates, ZeekrMate can measure signal strength
for up to 12 seconds even if Android hasn't detected a step yet. If the
phone still reports no movement and there's no pending action, it then
goes back to waiting for movement or a change in the connection.

If the phone detects at least one second of walking while its background
Bluetooth scan is waiting for the car, the first close reading can start
the checks. The phone must detect the car and authenticate the same key
within 12 seconds of leaving that wait. No previous lock or unlock on
this phone is required.

Otherwise, the phone needs distant readings spanning at least one second
on the same authenticated connection, with the last one within 20 seconds.
Connecting or waking up close to the car alone is insufficient. Bluetooth
signal strength alone cannot reliably tell which side of the door the
phone is on.

ZeekrMate checks that the car is locked, stationary and outside any enabled
exclusion zone. **The car can be powered on.** A fresh authenticated Bluetooth
lock report (all four door locks engaged and all four doors closed, at most 60
seconds old) can authorize approach unlock offline unless a recent vehicle
report contradicts it (genuine movement, an open door, a newer unlock, or
powered on without confirmed zero speed). If the car is parked with the engine
off and electric parking brake engaged, bogus positive speed readings in the
cloud snapshot do not block Bluetooth unlock. If the Bluetooth lock reading is
older than 60 seconds, a newer vehicle report must confirm the car is locked
and stationary on the same uninterrupted approach.

When cloud confirmation is needed, ZeekrMate requests one update, sharing an
ongoing parking check when possible. It waits up to 10 seconds, discards the
buffered signal reading and checks that you’re still close. The unlock command
goes over Bluetooth (with bounded retry and one link-reset recovery if the
session goes silent, never retrying a car rejection). Leaving range, a door
opening, a manual door command (including during link recovery), a reconnect or
a report of movement cancels the attempt. If confirmation times out, unlock
manually or leave and approach again.

**Walk-away lock** can start after about half a second of consistently weak
Bluetooth readings while the key stays connected. After a drive or an unlock
by another key, ZeekrMate checks the car once before locking. The report must
be at most 60 seconds old and show the car unlocked, stationary and powered
off. If the reading is missing or too old, you’ll get a reminder to check the
lock. ZeekrMate can skip this extra check after its own confirmed auto-unlock.
If the car locks while you’re inside and then reports a fresh unlock over
Bluetooth, the phone checks for a walk-away again. Approach unlock stays
paused until you leave.

If a door is open when you walk away, the **Car not locked** alert offers
**Stop auto-lock** while ZeekrMate is retrying. Use it if someone is staying
with the car. It stops further retries for this departure. It cannot recall
a command the car already received. Check the doors and lock the car manually
when ready. Your next walk-away still uses your normal settings.

If you enable the **Lock-screen volume shortcut**, wake your locked phone
near the car. ZeekrMate checks for your selected car over Bluetooth for up
to two seconds. Once the shortcut appears, you have about four seconds to
double-press volume up to unlock or volume down to lock.

After a lock or unlock, a five-second cooldown helps prevent immediate reversals.
If Bluetooth disconnects, the phone allows five seconds for it to reconnect.

Some cars send one Bluetooth lock report and stay quiet until something changes.
If the cloud check is inconclusive, ZeekrMate can skip a duplicate lock when
the car reported locked and the phone recorded at least two distant signals
without ever coming closer. The lock report must have been fresh when received
on that same connection. A detected departure, an unlock or conflicting door
readings keep the backup lock active.

A brief dip in signal alone won’t enable another approach unlock after a drive
or a manual lock at the door. Both automatic actions pause when the car is
parked in an exclusion zone. The car’s own passive entry settings are separate.

A deliberate handover to a watch ends the phone’s current approach or departure.

When Bluetooth is already connected or waiting for the car to come into range,
the reconnect service waits for changes. It uses an eight-second retry delay
when a connection or scan needs another attempt. On phones without a working
pair of motion and stationary sensors, ZeekrMate can use significant motion to
wake up and step detection to track the walk. Five seconds without another
movement signal ends the walking state. This timer is separate from door locking.

On phones using significant motion or a passive movement sensor, steps can arrive
without a wake-up signal. If the key is idle and the car hasn’t been detected,
starting a walk can trigger a faster search for up to 15 seconds. These searches
start at least 20 seconds apart. A timeout leaves the low-power listener running
and doesn’t schedule another search. The phone still checks the vehicle identity
and authenticates the key before automatic controls can run.

When the car is parked in an exclusion zone or the watch has borrowed the key
connection, the phone keeps only low-power Bluetooth discovery. Walking during
that pause won’t start a high-power scan. When Bluetooth is off or there’s no key,
the phone stops discovery. A pending walk-away lock can still finish its checks.

## Android Auto head-unit certificates

If you use the optional Android Auto bridge, enable Wi-Fi before connecting.
The bridge waits up to 30 seconds for Wi-Fi and leaves the lock screen alone.

On the first projection attempt, open **Settings → Android Auto** in ZeekrMate. Match the displayed SHA-256 fingerprint to a trusted copy for your paired head unit, tap **Trust verified certificate**, then reconnect. Units that also use TLS for wireless setup have a separate certificate entry for that channel.

ZeekrMate checks the Bluetooth bond and the approved certificate on each new connection. A changed certificate blocks reconnection. After independently verifying a replacement, forget the old certificate, reconnect to review the new one, and approve it.

## Project structure

```
config/   SecretsConfig + ConfigStore (encrypted, import/export)
net/      Signing (X-SIGNATURE), interceptors, Retrofit TspApi, models
remote/   Command catalog (serviceIds) + repositories (auth, control, sentry)
ble/      DkSession (+placeholder), DkBleManager (GATT scaffold), DkLockController
ble/rpa/  RpaOpcodes + RpaController (heartbeat / challenge / flow)
ui/       Compose screens: Controls, Parking, Key (DK setup), Settings
          (Sentry screen exists but its tab is hidden — see back-burner note)
```

> Note: region, base URL and project-id are EU defaults baked into
> `SecretsConfig`/`ZeekrConst` — non-EU use would need these made configurable.

## Build

Open the folder in **Android Studio (Koala or newer)** and let it sync, or from the CLI:

```bash
./gradlew assembleDebug
```

Create `local.properties` with your SDK path (Android Studio does this for you):

```
sdk.dir=/path/to/Android/Sdk
```

The app is split into two modules: **`:core`** (all BLE/DK/crypto/cloud logic + baked
secrets) and **`:app`** (the Compose UI). The map uses **MapLibre + OpenFreeMap** — free,
no API key, no Google Play Services.

### Car renders

The home screen tints a paint "identity card" and lays the car's white render on top.
The press artwork for the 001, X, 7X, 7GT and 9X is a separate release input.
The phone APK includes the frames and image manifests under `assets/cars/`. GitHub's
source archive includes the renderer and the 009 frames. To use your own artwork, place a transparent PNG/WebP per model in
`app/src/main/assets/cars/` as `car_{001,x,7x,7gt,9x}.webp`. If absent, the hero simply
shows the coloured card with no car — the app still builds and runs.

The Zeekr 009 bundles paintable 360° renders for body-colour and chrome grilles.
The Grille setting uses an explicitly reported finish in Automatic mode, with
body colour as the default when the car supplies no finish. The WebP frames
were rendered in Blender from imperza911's licensed 2024 model and use
[separate artwork terms](app/src/main/assets/bundled-cars/hero3d/009/LICENSE.txt).

## Signing (`X-SIGNATURE`)

`X-SIGNATURE = base64(HMAC(prod_secret, stringToSign))`, where `stringToSign` is:

```
<x-api* headers, lowercased name:value, sorted, \n-joined>
<query sorted by key, k=v joined by &>
<hex MD5 of body, or "">
<HTTP METHOD>
<url path>
```

`X-TIMESTAMP` is a plain header and is **not** part of the signed string. The TSP
gateway uses **HMAC-SHA-256** (key = `prod_secret`); this is the EU recipe and is
what the app currently assumes.

## Roadmap

Done: ✅ DK BLE handshake + session-key/IV derivation · ✅ digital-key lock/unlock at
the car · ✅ GATT UUIDs + frame layout · ✅ RPA challenge-answer grid · ✅ RPA AES-CMAC
trailer + ECIES `cmacKey` unwrap (offline-validated) · ✅ vehicle status (EU) · ✅
first-run onboarding · ✅ two-stage low-power proximity policy.

Next:

1. **Proximity at the car** — tune the connect band / actuation thresholds on real
   approach/walk-away runs.
2. **Faster BLE reconnect.** Unlock works reliably, but when the DK session has gone
   stale the app currently tears the link down and does a full reconnect/handshake, so
   you can stand at the car waiting several seconds for nothing. Reconnect logic should
   detect the dead session sooner and re-establish (or keep the session warm) so the car
   responds the moment you reach it.

**Remote parking** is considered **closed** for this project: the schema is fully
reverse-engineered, but the car gates actuation behind a DK 3.0 / Secure-Element key
(every request is NAK'd `0x100a` even as owner, armed on the head unit), which a
software key structurally can't be. The reversed flow/crypto stays in the tree and in
`CMAC_FINDINGS.md` for reference, but it won't actuate without hardware we can't mint.

### Back-burner: Sentry / Sentinel (footage + live view) — CN-only

The `sentinel-monitoring-service` backend is **not deployed on the EU (or any
overseas) API gateway** — a live request returns HTTP 404 `00A01` ("no route
registered"). Our path, query and signing are **byte-identical to the stock app**
(verified against both `com.zeekr.overseas` 3.0.7 and `com.zeekr.global` 1.6.3 —
same interface class, same host table, same call-sites), so this is a **server-side
regional gap, not a client bug**. All five endpoints share one service prefix, so
footage list, snapshots and live view fall together. Auth is region-scoped (the
bearer token's issuer is the EU inner gateway; the VIN is registered EU-side), so an
EU account can't simply borrow another region's gateway. The feature is therefore
**hidden in the app for now and not testable on this vehicle** — parked here until a
workaround surfaces (e.g. a gateway that both routes the service and accepts the
credentials). Client code + reversed schemas are kept in `SENTRY_ENDPOINT_FINDINGS.md`
for when that day comes.

## License

MIT — see [LICENSE](LICENSE). Provided as-is, for authorized research on your own
vehicle. Not affiliated with Zeekr, Geely, or ECARX.
