# LocalAdb

LocalAdb is an on-device Android ADB client and native Shizuku-compatible
manager. It uses the N2K02 theme and updater, the canonical mRadio single
header and VRec-style Home status cards.

## Navigation

- **Home**: three compact, live-status cards for ADB, the embedded
  Shizuku manager, and LocalAdb's verified Android permissions. Only Home has
  the Shizuku **Stop / Restart** actions, automatic recovery details, and
  selectable startup diagnostics. The permissions card names the **actual
  Android read-back grants** (Nearby Wi-Fi, Local network, Secure settings
  when eligible); no placeholder/mock permissions are shown. Counts of
  Shizuku clients and eligible Android grants are populated from a live scan.
- **Home > Shizuku package installer**: choose a signed APK and select **AA via Shizuku**, **System install**, or **Direct ADB**. The first two open Android's confirmation prompt. LocalADB reports the recorded install source and the installer activity it selected.
- **Apps**: matching gradient-accented client cards, verified color-coded
  Shizuku authorization badges, compact app statistics, search and
  User/System/Disabled/Hidden and Android grant filters. Shizuku API access
  and Android development permissions retain separate confirmation and
  readback, with expandable per-app Android permission details. No redundant
  Shizuku server status/control card is rendered here.
- **Adb**: aShell You-inspired command console with a colored connection
  status card, a dedicated command-entry card, and green/red result cards
  showing actual exit codes; searchable bounded history, bookmarks,
  copy/paste and interrupt are preserved. **Inline, context-aware autocomplete**
  suggests shell commands, installed package names, and Android permission
  names as you type. Tap a suggestion or press Tab on a physical keyboard
  to insert it at the cursor without executing anything. Saved bookmarks and
  recent session commands are suggested before built-in command examples.
  Package names and declared permissions are loaded read-only from Android's
  PackageManager; no additional ADB shell commands or Shizuku calls occur
  while typing. Enter/Send still explicitly runs the chosen command.
  The familiar `adb shell <command>` prefix is accepted as a compatible
  alias and removed before execution inside LocalAdb's verified UID 2000
  shell. Host-only `adb devices/connect/pair/push/pull` actions are never
  presented as runnable commands. Typing `adb` suggests valid `adb shell`
  examples instead of suppressing autocomplete.
- **Smart suggestions (offline)**: plain words such as `stop youtube` or
  `how much space` become one of LocalAdb's own documented commands, with the
  installed package filled in. A failed command gets a plain reason and, when
  it is certain, a fix. Everything is computed on the phone, no model is
  downloaded, only counts of chosen built-in commands are stored, and nothing
  runs until **Run** is pressed. The bounded original Rust ranking kernel
  processes only weights, numeric catalog masks and preference bonuses; no
  command text or installed package names cross JNI. Kotlin owns the catalog,
  input validation and package matching, and provides the tested fallback.
  Host synthetic benchmarks are reported in the tests; phone resource gains
  still require physical-device measurements.
- **Commands submenu**: a searchable, categorized built-in command reference
  accessed through **Adb → Commands**, with descriptions and read-only,
  modifies-device or host-only badges. **Use in console** pre-fills the
  existing Adb command field and returns without executing. Host-only ADB
  commands are copyable reference examples but cannot be selected to run.
- **Command results**: newest output appears first; the latest result is
  expanded automatically and older results are collapsed. Tapping another
  result opens it while closing the previously expanded result, preserving
  copy actions, exit status, duration, errors and output search.
- **Settings > ADB connection**: pairing, watchdog, boot/reboot restore,
  TCP/5555. This remains a submenu; the console is the main Adb tab.
- **Settings > Start on boot**: one switch, on by default. After a restart and
  the first unlock, also after Quit, Android holds the work until Wi-Fi connects; LocalAdb then
  turns Wireless debugging back on, connects and starts Shizuku without being
  opened. The page says what would stop that and what came of the last restart.
  "Restore after restart" under ADB connection is the same choice.
- **Settings > Updates**: shared updater. No duplicate Apps or Adb commands
  entry in Settings; Logs and Diagnostics remain hidden.
- **Quit**: interrupts commands, stops native Shizuku, cancels recovery
  and closes ADB.

Main navigation order: **Home · Apps · Adb · Settings · Quit**.
The page header has one aligned icon/title and a compact, constrained
LocalAdb logo/name; it never renders the 108dp launcher icon full-size.

## Shared updater experimental dependency

This experimental branch uses independently verified immutable updater
`0.1.0-exp-118da9bb39a9` and its explicitly substituted lightweight transitive NetworkCore
`0.1.0-exp-1052b244eaee`. The build checks the exact original AAR hashes,
updater on all four debug/release classpaths, exact transitive NetworkCore
runtime dependency edge, exact lightweight native JNI bytes and 16KiB ELF
alignment (no native TLS lab). This exact exception cannot publish a main
build; switch to a reviewed stable shared release before stable approval.
The disposable minified emulator is manual-only. In Actions → Build APK → Run workflow, enable `emulator_smoke` to exercise the actual Installed/build UI, restore the initial update channel, and perform startup/navigation/reboot checks. This run uploads artifacts but publishes no release. Normal PR and main builds skip emulator setup and boot, while retaining unit tests, lint, R8 minification, signed APK identity/signature and native alignment/payload checks. Real-device runtime testing remains necessary.

## Native Shizuku (no extra manager app installed)

The first original Rust migration stage runs LocalADB's bounded lifecycle
policy with exact Kotlin parity protection. It does **not** replace the
bundled Next server, provider or Rish/ART user-service implementation yet.
Home shows which lifecycle policy actually ran, the current server engine,
and measured start duration when available. No new privilege or permission
surface is introduced. The next permission-observation stage checks exact
UID-scoped grant readback and the current package/signing identity before an
explicit change; shared or unverified identities remain blocked. The original
Rust shell-side launch supervisor now checks exact owned payloads and bounds
one-use generation launch/cancellation, while retaining the unmodified
Shizuku-Next compatibility executor and actual verified Binder authority.
No replacement server, manager namespace, privilege or permission endpoint
is introduced. See [native migration and parity gates](docs/SHIZUKU_RUST_MIGRATION.md).

After LocalAdb verifies a live shell UID 2000 it:

1. Starts the native Shizuku manager **automatically and independently of
   Android permission bootstrap**, even if an optional grant is unavailable.
2. Verifies LocalAdb owns the globally named Shizuku manager permission.
3. Exposes the checksum-verified bundled Shizuku-Next APK through a
   **read-only seekable file descriptor** from a UID-2000-restricted
   ContentProvider, avoiding a long-lived streaming pipe that could stall
   shell extraction. Only the same verified shell may read the payload.
4. Stages only exact own regular files using the signed supervisor and
   per-ABI hashes of the bundled APK, original `libshizuku.so` and `librish.so`.
   The Rust launch supervisor verifies the files/owner and original checksum
   again from open descriptors, then invokes only the pinned existing Next
   starter. The upstream executor retains Android/ART process setup and
   detachment. A bounded one-use launch generation and matching cancellation
   acknowledgement prevent overlapping or stale supervisor starts.
5. The matching `lib/<native ABI>/librish.so` beside `base.apk` remains the
   original checksum-verified dependency required by the existing Java
   server. The supervisor is not a replacement for that server or Rish.
6. Waits for a **verified live Binder under UID 2000**; a successful shell
   command by itself never counts as Shizuku readiness.
7. Uses server permission flags for Shizuku grant/revoke and explicit approval
   requests from compatible apps. Never claims a grant without readback.

**Native dependency preflight:** the pinned Shizuku-Next APK must contain
both `libshizuku.so` and `librish.so` for every supported ABI it ships. CI
checks the JNI entries and ELF magic bytes before building. LocalAdb installs
the required arm64 library as
`/data/local/tmp/dev.n2k02.localadb-shizuku/lib/arm64/librish.so`
before launching the native starter, and reports a launch failure if any exact verified copy, generation or
supervisor child completion fails.

In **Home → Shizuku manager**, **Stop** attempts to shut down only this
LocalAdb-owned server; it persists a manual-stop choice so the ADB watchdog
does not immediately restart it. A matching native cancellation ack alone
is not detached server stop proof: the existing Binder/owned-PID or new boot
must confirm it. **Restart** clears that choice only through the controlled
stop/start path; an unconfirmed old generation pauses new launch. No external Shizuku manager is needed.
The verified ADB watchdog checks Shizuku health too, with a minimum 90-second
retry interval to avoid reconnect loops. While LocalAdb is closed, Android
freezes its process soon after a job ends, so every background job stays in
`UnattendedRecovery.run` until Shizuku answers, no ADB listener can exist, or
its time is up. A server that already answers is never restarted by a check.
After a restart a late Wi-Fi or Wireless debugging is waited for, and Android
switching the setting off again is answered six times over five minutes. Only
Shizuku's own answer counts as Shizuku being back; a connected ADB with Shizuku
stopped by hand is reported as exactly that.

When server startup fails, Home exposes **Show server diagnostics**
with bounded excerpts from the native starter output, staged APK metadata and
Shizuku server phases. During the Binder wait, progress is updated every
five seconds and the operation ends with a visible failure after 60 seconds.
A bounded failure marker is also reported under the Android logcat tag
`LocalAdbShizuku`. Raw startup output stays in the local diagnostics card. A missing Binder can still reflect
Android/OEM restrictions or incompatibility; these changes improve startup
and diagnostics, but require on-device verification.

The payload is bundled as an APK asset, NOT installed as a separate Android app.
See THIRD_PARTY_NOTICES.md for the source, license and SHA-256.

Important compatibility limits: globally named MANAGER/API_V23 permissions can
be owned by only one installed Shizuku manager. If another manager owns these,
LocalAdb fails closed and reports the conflict. Resolve it manually; LocalAdb
will not uninstall or impersonate another manager. Older Shizuku clients that
hard-code the official manager package moe.shizuku.privileged.api may not find
the LocalAdb manager (dev.n2k02.localadb). Real-device testing is necessary
before calling it fully drop-in compatible.

## Android Auto package installer

The **Shizuku package installer** card is on Home. Choose a single signed APK
and select an installation method.

- **AA via Shizuku** opens the verified Android package installer through the
  embedded Shizuku shell. Start Shizuku and wait for it to be ready, then
  approve the system confirmation.
- **System install** opens the verified installer from LocalADB. Android may
  ask for permission to install unknown apps.
- **Direct ADB** uses the existing shell package session.

LocalADB checks the installed version and signing key before launch. The system
installer receives read access to the selected APK. After an attempt, expand
the result for the method, installer activity, initiator, and installer of
record. If a verified installer explicitly rejects the launch, LocalADB can try the
next verified handler. When the launch outcome is unclear, use **Check result**
or **Stop waiting**. An open Shizuku install keeps its APK available for up to
10 minutes.

Android Auto launcher visibility depends on the installed app and head unit.
Play Protect can scan the APK. Test with the car parked and check the actual
launcher after reconnecting.

## ADB command privacy and safety

On Home, **Test LocalHelper** starts a dedicated Shizuku user service and checks
that it returns UID 2000 and echoes a fresh challenge over Binder IPC. A running
manager Binder alone cannot pass this test. The temporary service is removed
after each test, including timeout or cancellation. This checks LocalAdb's user
service path; each third-party client's own helper still needs its own check.

The console executes user-entered commands only after re-verifying a live shell
UID 2000 under the transport mutex. These commands may change device state.
Console history and captured output remain in memory; only explicit bookmarks
persist in private storage. Quit stops command execution and clears history.
ADB TLS pairing identity is persisted privately. TCP/5555 may be reachable on
the network even though LocalAdb connects only to localhost.

## CI

Keep changes in experimental PR #1 until reviewed. Existing workflows provide
test/lint, signed experimental and stable APKs, updater version guard and
Dependabot. CI cannot verify OEM-specific behavior or third-party Shizuku
client compatibility on physical devices.

### Installation history

Settings → Installation history stores recent LocalADB APK attempts privately on the device, with versions, method, timestamps, result and expandable details. Entries expire after 72 hours; expired records are pruned on access and by periodic WorkManager cleanup (Android may defer background work). History includes the Home APK installer and APK-opening dialog, using Shizuku or Android installation. A maximum of 200 records is kept, outside Android backups. No APK files or release notes are retained. A pending attempt is not proof of successful installation.

Shizuku stop/restart: a manual stop pauses automatic start, serializes against the previous launch, and reports unverified shutdown separately. A known prior-boot generation still requires the exact supervisor cancellation acknowledgement; old PID files are not used to kill current-boot processes. The Home and Settings UI use N2K02Theme directly without a local dark palette override.

Explicit Shizuku Restart requests queued while ADB is disconnected retain their restart semantics when the verified shell returns (including when automatic start is disabled). Manual Stop cancels deferred starts and restarts, and a later verified ADB reconnect retries unresolved shutdown rather than starting the server. Pending launch generations remain visibly unverified until shutdown proof is obtained. Installation progress details are reset for each new session.

Shell directory recovery: LocalADB verifies its fixed shell-owned staging directories after reconnect. Legacy modes are normalized to 0700 only after confirming directory type, non-symlink identity and shell UID 2000; the parent directory is never modified. Startup reports the exact failed stage (parent/root/lib/ABI) and bounded reason. No broad Android storage permission or root access is required.

APK storage: the pinned N2K02Updater downloads and validates APKs in app-private cache (`n2k02-updates`), and LocalADB stages imported APKs in its own private cache (`apk_install`). No broad shared-storage permission is requested. The existing verified Shizuku installation path streams the staged file using a read-only descriptor. External APKs must be shared with a valid Android read grant; if access is missing, choose the file through Android Files. No guessing a filename or scanning Downloads, no automatic installation merely from an exported intent, and no change to the updater’s manual install authorization.

Rust supervisor ownership diagnostics now distinguish fixed launch stages (root, generation, libraries, APK, starter, hash checks and server log). An existing ordinary shell-owned, single-link log can have its mode normalized to 0600 on the open descriptor, with identity rechecked before truncation. Foreign files, symlinks, hardlinks, special bits and unverified executable payloads remain rejected. No bypass of the pinned starter or generation cancellation checks is introduced.

Temporary APK lifecycle: private Home selections and session copies are removed after verified success, failure, cancellation or the existing ten-minute installer-session expiry. Result metadata and installation history are retained; retry requires selecting the APK again. Popup staging removes temporary files on terminal results, times out an unanswered native installer after ten minutes while the model lives, and periodically prunes abandoned snapshots/partials at least 30 minutes old, except active foreground Shizuku transfers. Original files supplied by external providers are never deleted. Android may still complete a previously dispatched installation; expiration does not prove cancellation.
