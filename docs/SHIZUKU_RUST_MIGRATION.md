# LocalADB native Shizuku migration

**Status: Stage 1 native lifecycle foundation is verified; Stage 2 permission-observation migration is experimental, not a replacement Shizuku server.** The app identity, permissions, signature, existing consent, ADB
authorization, embedded payload and external clients remain unchanged. A complete
native replacement must not be advertised until all compatibility and security
gates below pass on real devices.

## Verified baseline and boundaries

- LocalADB experimental baseline `c36500dec76d97112080639d544d2b2f922a0d00`:
  four exact PR workflows green (including actual minified startup, LocalADB
  console, verified UID 2000, automation, Quit and restart).
- Bundled Shizuku-Next v14.0.31-next source tag
  `c97dc7d23c94cee90748128160c4a3366983aa12`, payload SHA-256
  `f75b8b74727d281f3d7fd242298f676bfb4ee81d2feb5298aa719b05284fa149`.
  Its API submodule is the Next fork at
  `59be73fda4b173b36ba06ff58e0c74e98cd112fa`, protocol server 13 / patch 6.
  The separately consumed Android client API/provider is 13.1.5. APK version
  14 does **not** mean API 14.
- The existing native Next starter, ART server, Rish module and provider remain
  pinned and checksum-verified in this stage. See THIRD_PARTY_NOTICES.md.
- Framework manager permission ownership and actual grants are checked by
  Android, Binder proof is live and UID 2000, and the ADB transport requires a
  fresh authorized shell. No native function can start a process, send a Binder
  transaction, read credentials, grant a permission, access another app's data,
  or perform a shell command. No root, private Binder driver, SELinux policy
  changes, impersonation or widened permission surface.
- The upstream Shizuku README explicitly restricts use of its official app name,
  application ID and manager permission namespace, while code is Apache-2.0.
  The current LocalADB compatibility configuration already uses the shared
  permission namespace with one owner; this stage adds no such declaration.
  Do not assume a derivative can reproduce every legacy discovery or permission
  identity. Clarify redistribution/namespace permission before a new compatible
  broker is shipped, or use the distinct N2K02 namespace with opt-in client
  adapters. Never remove or impersonate another manager automatically.

Public reference material (reviewed for interfaces, not copied implementation):

- [Shizuku source and namespace conditions](https://github.com/RikkaApps/Shizuku/blob/master/README.md)
- [Pinned Next fork](https://github.com/rushiranpise/Shizuku-Next/tree/c97dc7d23c94cee90748128160c4a3366983aa12)
- [Pinned Next API fork](https://github.com/rushiranpise/Shizuku-API/tree/59be73fda4b173b36ba06ff58e0c74e98cd112fa)
- [Shizuku API](https://github.com/RikkaApps/Shizuku-API)
- [Android NDK Binder](https://developer.android.com/ndk/reference/group/ndk-binder)
- [Android AIDL language backends](https://source.android.com/docs/core/architecture/aidl/aidl-backends)
- [AOSP Rust module patterns](https://source.android.com/docs/setup/build/rust/building-rust-modules/android-rust-patterns)

Android NDK Binder's public API begins at API 29; the AOSP Rust Binder backend
is system/build integration, not a drop-in app crate. LocalADB minSdk 26 must
retain managed compatibility. Android Bundle, Intent, ParcelFileDescriptor,
Binder callbacks and ART class loading need the established managed boundary.

## Stage 1: implemented

Original `native/shizuku-lifecycle` crate (no third-party crates, no heap,
stateless, scalar JNI, no JNI object calls). Pinned Rust 1.85.1/NDK
28.2.13676358, Cargo.lock, API 26 and all four existing ABIs. Actual app routes
start decisions, defer/resume state, recovery backoff, health-check pacing,
live Binder UID/API observation, adbd restart guard and extra same-user
predicate through Rust. Kotlin evaluates the same decision as a migration
safety monitor; a mismatch or missing native library disables Rust and retains
Kotlin for this app process. Android authorization checks are independent.
A real verified Binder and the authenticated shell remain necessary; a native
boolean cannot authorize a grant or launch.

Explicit Stop still cancels pending starts and never triggers recovery; Quit
also discards a pending deferred explicit start. Healthy monitoring stays
bounded (10–60s existing pace, minimum 90s retry). The UI distinguishes
**bundled Shizuku-Next server** from **Rust lifecycle policy** (only shown after
actual native invocation with parity), and shows verified launch duration when
measured. Existing eligible-app count is labeled accurately, not represented
as active Binder clients. No fake user-service count, uptime or physical
battery result; raw startup output stays in the existing bounded local
diagnostics rather than being echoed into logcat.

Local reference runs (host and actual Android link, not phone tests):
- Rust fmt, release Clippy (warnings denied), 4 native unit tests.
- Actual host JNI: 19 Kotlin/JUnit tests, including tens of thousands of
  scalar combinations, unknown opcode/flags, extreme bounds, authorization
  observations, explicit Stop/Retry, exact fallback, independent platform
  guard source tests; 14 tests without native.
- Four locally linked Android ELFs: 15,052 bytes total / 6,665 bytes deflated,
  all PT_LOAD 16KiB aligned, libc explicit, exact JNI symbol.
- 100,000 synthetic host decisions: Kotlin 0.19ms, shadow-protected Rust
  0.92ms in one run. The extra cost is expected for dual evaluation/JNI; this
  is a migration correctness stage, not an optimization or battery claim.
- APK verifier checks exact generated bytes, ABI architecture, no missing or
  extra libraries, ELF alignment; malformed synthetic regression cases cover
  mutation, missing/extra ABI, wrong machine and alignment. CI tests existing
  minified runtime via ordinary Home UI after ADB and real Next server startup.
  No actual phone, APK size delta or power result until measured.

## Stage 2: protected permission observations and readback

Stage 1 exact head `0fa405c2541dd435359bf281dc2c560bf12e8f45` passed all
four workflows, including real signed/minified emulator proof of Rust policy
inside the actual controller plus retained Next server, large ADB console
response, automation and restart. Published 4.9-experimental.6-debug
(versionCode 100492) was independently downloaded and verified:
41,171,313 bytes, SHA-256
`ed3baa54c3679f3107ffccb2eedab4bfd46d31cabbf52945959a8591cd96962f`,
matching signer/manifest and exact four ELF/16KiB and ZIP alignment.
The APK delta was +82,281 bytes (+0.20025%), not a CPU/battery benefit.
Stage 2 is independently evaluated against that working baseline.

This stage adds native decoding of the actual upstream permission bitmask:
zero = not decided, 2 = allowed, 4 = denied; contradictory or unknown bits
are unavailable. A successful revoke requires explicit denied readback, not
merely lack of an allowed bit. The typed operation uses the
existing published Java AIDL `IShizukuService` on the original Binder, never a
new transaction identifier or new permission endpoint. The Apps scan uses one
fresh manager-owned verified live Binder for bounded unique UID readbacks;
replacement or dead authority invalidates the batch.

Before a manual grant/revoke confirmation, the app resolves the currently
installed package from Android, exact UID/user, declared API, current
signing identity, install/update/version and membership. A single-app prompt
cannot mutate a shared/ambiguous UID-wide grant. The user sees the re-resolved
app label and package. At confirmation the manager revalidates the snapshot,
fresh typed UID2000/API proof, original Binder captured before the dialog and lifecycle epoch; operations
serialize, require the existing user confirmation, and verify the exact
readback with the same target/Binder afterward. A changed target/on-going
Stop/Quit/restart fails closed rather than retrying or rolling back onto a
possibly different app. Native code sees only bounded scalar observations, no
certificate, grant storage, shell access, or privileged API.

The existing manifest-protected approval Activity keeps its original identity
and verified Binder across rotation, rejects stale process-restored requests,
and checks the target again before allowing. Invalid identity can be answered
*only with denial* on the same verified Binder; the upstream server still
validates its actual pending request UID/PID/code. This is not a new replay
protocol: UID-only updates cannot make PackageManager identity checks and
server state mutation atomic across processes. The existing server remains
responsible for package-removal/reinstall cleanup and pending request
validation; post-change mismatch is explicitly unconfirmed. A replacement
must enforce these properties at its own trusted Binder ingress.

The CI-only `permission-smoke` module is absent from shipped LocalADB.
It declares only the same client SDK uses-permission and checks/requests its
own access without any privileged command. The disposable release emulator
must receive the existing protected prompt and actual Deny/Allow callback,
then use the ordinary Apps-page consent to revoke/grant/revoke and verify the
real client after fresh process starts. No external app, device or user's
private grant is changed. Local Stage2 evidence: five native Rust unit tests, strict release Clippy, 29
linked JNI Kotlin/source tests, 16 fallback tests, exact Android API35 compile
checks of the test fixture and PackageManager/AIDL boundary with published
13.1.5 interface, and all four local Android ELF builds (15,700 raw / 6,964
deflated, 16KiB). Stage 2 exact c890c853 also passed all four CI checks and its signed
minified emulator proved real Deny/Allow, manual Revoke/Grant/Revoke and
fresh independent client readback. Physical compatibility remains required.

## Stage 3: bounded helper recovery policy

The Rust policy computes the cumulative failure retry window (90, 180, 360,
720, then at most 900 seconds), shadow-checked against Kotlin. The helper
watchdog preserves the first attempt and explicit Start/Restart. It polls
less often during long failure backoff, never changing ADB core's health
policy. A verified live Binder resets failure history; an explicit retry
can clear a confirmed integrity pause but does not weaken verification.
The managed scheduler uses elapsed monotonic time from the completed failed
start, not its beginning. A definite payload digest mismatch pauses automatic
extraction until explicit retry. Missing/ambiguous digest readback cannot be
accepted. No privileges, enrollment, permissions, existing server endpoint or
consent path change. Stop and Quit remain authoritative.

Local Stage 3 evidence: six Rust unit tests; strict release Clippy/format;
26 linked JNI/source tests and 21 Kotlin-unavailable fallback tests. Native
four-ABI ELF links all use 16KiB page alignment (16,612 bytes raw total,
7,662 deflated). A synthetic one-hour repeated immediate failure workload
changes helper polls from 360 to 68 and restarts from 40 to 7. These are
simulation results, **not** actual phone battery or latency measurements.
Stage 3 exact 9e6f5b2 also passed all four CI jobs and signed/minified
release emulator: exact updater runtime edge, digest and native payload,
actual Installed/build and channel restore, existing real client consent
and manual Revoke/Grant/Revoke, live ADB and boot/recovery. Physical device
coverage remains required; this does not replace the existing Shizuku server.

## Stage 4: one-use, time-bounded in-memory confirmation

Rust evaluates a five-minute monotonic freshness bound (with an identical
Kotlin shadow fallback and fail-closed malformed/backwards time). The
existing Android manager holds one process-local atomic ticket bound to the
original UID/PID/request code and Binder epoch. A manual manager decision
has only its existing UID and Binder epoch; it does not impersonate a
protected request. Different or repeated events cannot authorize or resend
an action. A confirmed protected request that has expired may only receive
an explicit denial on its original verified Binder; there is no new
persistent grant, new prompt entrypoint, permission API, or authorization
registry. Android package/certificate/install identity and upstream pending
request validation remain authoritative. Reopening a manual confirmation is
required after expiry. Rotation retains the original ticket; process death
cannot restore it. No wall clock adjustment can refresh a ticket.

Local evidence: seven Rust tests and strict format/release Clippy, 30 linked
JNI/source tests and 30 missing-JNI fallback tests, including 64 concurrent
claims with exactly one successful consumption; different UID/PID/code/epoch,
replay, expiry/clock rollback and extreme scalar tests. All four linked
Android ELF builds use 16KiB page alignment. Full Android manager compilation,
signed minified emulator consent and physical parity still required; the
existing Shizuku-Next server is not replaced.

## Stage 5: original Rust shell-side launch supervisor

The existing manager now prepares the signed four-ABI Rust supervisor using
its existing ADB transport, manager ownership and fresh shell UID 2000 check.
Four fixed own payload files are staged with a temporary regular file, no
symlink/foreign owner destination, exact digest verification before move, and
final exact digest readback. The existing read-only payload provider exposes
only the checked-in/generated own assets to existing shell UID 2000. The Rust
supervisor independently validates the fixed directory, owner/mode/regular
file/link count, open descriptors, exact pinned APK/starter/Rish digests via
Android's system checksum tool and final same inode/metadata before launching
**only the original unmodified Next executor**. This is genuine shell-side
Rust supervision, not yet replacement of the Next starter's Android/ART work
or the actual server/protocol. It does not implement hidden API flags,
namespace entry, cgroup changes, SELinux changes, root/system UID routes,
user-service loading or another privileged endpoint. The exact original
upstream source review (v14.0.31-next `c97dc7d` native starter) confirmed that
those compatibility tasks are integrated with the pinned original executor.

Only three fixed modes accept one validated 128-bit generation (32 lower-hex
characters generated and stored in LocalADB before prepare); arbitrary paths,
commands, PIDs and unknown parameters are rejected. The supervisor holds its
own generation launch lock, claims each generation at most once, uses a
separate exact generation cancellation marker, bounds child checksum and
starter waits, and kills/reaps only its own child handle on timeout/cancel.
The app requires the exact child completion marker and actual live verified
Binder readiness before showing the Rust launch supervisor as observed.
After process death/boot, a previous generation must be canceled and its old
server stopped before a new payload launch. Old or mismatched generations
cannot cancel new ones. Stop/Quit require the matching cancel acknowledgement;
acknowledgement of a generation that may have spawned is not enough to claim
the detached Next server stopped. The managed existing verified Binder exit,
its already-recorded own PID's stop proof, or verified newer boot is required.
An ambiguous/malformed/security outcome pauses automatic launch; no direct
legacy fallback occurs after failure. Existing user Stop and explicit Restart
are retained. If proof is unavailable, the UI states it is unconfirmed.

Same-UID adversaries are not a separate security boundary: Android shell
UID 2000 is shared, so path rechecks cannot make a malicious same-UID actor
impossible, or turn the manager into a different OS identity. The system's
existing authorized ADB/Binder/UI/SELinux restrictions remain authoritative.
No direct replacement of the upstream starter is proposed until actual
Android/client/hardware and namespace/licensing parity. The Rust std executable
uses only pinned libc for public system constants/FFI; original implementation,
no upstream starter code was copied. Added native size and launch/energy cost
will be measured from exact APK/hardware, not inferred from Rust alone.

The local tests exercise wrong/missing owner, symlink/FIFO/hardlink, path
replacement, exact checksum output, one lock/one generation, stale replay,
concurrent cancellation of harmless owned children, bounded timeout/reap,
and separate idle-vs-may-spawn acknowledgements. The disposable signed emulator
must observe the actual native marker + Binder, reject malformed arguments
without affecting the existing server, stop through the existing UI/automation,
reject a deliberately altered synthetic starter before spawn, restore original
payload, and repeat the full real permission, updater, boot and Quit suite.
No physical phone test or performance gain claimed yet.

## Compatibility and staged parity matrix

| Area | Current stage | Required parity evidence and next phase |
|---|---|---|
| App/package, signer, permissions and API/provider | Unchanged | Verify update preserves UID/package/signing lineage, no new namespace declaration. |
| Embedded server selection | Next only, original Rust policy | A distinct opt-in broker can be considered only after identity/licensing and protocol review. One verified running provider/engine only; no automatic fallback following security/identity failure. |
| ADB pairing/TLS/JCA, USB/wireless, UID 2000 | Existing shared ADB core, unchanged | Physical authorization, wireless rejoin after boot/unlock/revoke; no implicit privilege upgrade. |
| Lifecycle queue, retry/backoff, pending start, sticky Stop/Quit | Rust and parity guard; existing coroutine owner | Stress duplicate start, cancellation, late callback, crash/timeout, old-process ownership, no orphan/false-ready; benchmark actual launch/recovery. |
| Server launcher, starter, process detachment | Stage 5 original Rust shell-side supervisor, exact pinned Next compatibility executor unchanged | Separate owned process validation and atomic integrity checks, explicit authorized start/stop, no PID-only or name-only process action; preserve platform restrictions. Test API26/28/29/31/34/35/37. |
| Main service Binder interface | Existing Next unchanged | Review pinned IShizukuService descriptor and method IDs, matching Parcel/wire semantics, callbacks and interface version. Use managed Java AIDL boundary for Android framework types; Rust typed policy inside confirmed boundary. Unknown/malformed or stale calls fail closed. |
| Client attach, Binder listeners, request/check permission, UID/version/SELinux | Existing API/provider unchanged | Actual client SDK13.1.5 and intentional supported legacy clients, callback liveness, reconnect and permission revocation. Do not claim universal discovery or compatibility with hard-coded official manager identity. |
| Manager-only operations (grant/revoke, flags, status, exit) | Stage 2 exact Rust flag decoding, fresh authority and short-lived signed package consent snapshot; existing server remains authority | Verify trusted ingress caller UID/package/signing, shared UID ambiguity, user/profile, package replacement/uninstall/reinstall, revocation during call; explicit consent only. No import of old grants to a new broker. |
| Permission registry, sessions, storage | Next unchanged; no new persistent grants or registry | New Rust registry only after authenticated typed boundary and immutable caller identity available. Bounded input/versioned atomic storage, reject stale/duplicate/replayed requests; cap resources and handle death. No auto-allow or unrestricted fallbacks. |
| UserService and ART loading | Existing ServiceStarter/JNI classpath and handshake unchanged, release R8 existing contract | Validate one-time pending service record, caller package/signature, classpath and UID, callback death/late attach, stop and FD closure; native service only as supported by framework. |
| Rish / remote process / PTY | Existing pinned Rish; no new shell endpoint | Preserve exact streaming/FD ownership, bounded session shutdown, explicit user authorization and existing permissions. Synthetic harmless fixture only; no broad shell access. |
| Platform services | Existing authorized framework integrations | Same UID permissions/SELinux, no root or bypass, no new undocumented access. |
| UI and app lifecycle | Existing Home/Apps/automation and policy engine indicator | Physical consent, authorize/deny/revoke, disable autostart, quit, reconnect, launcher/helper test, boot/unlock, app updates. Connected client counts/user-service records/uptime marked unavailable until measured from authenticated provider. |
| N2K02 consumers | Existing VREC/MCP Logger plus future NShield, not switched to native broker | Test actual authorized helper connection, service callbacks/death, recording/import or diagnostics/vpn behavior without accessing private data. Include representative supported third-party client; retired SEQ excluded. |
| ABI/API/signature | Native 4 ABIs, minSDK26, 16KiB local link; CI exact release proof required | Release 4KiB and 16KiB emulators, signed package upgrade and actual physical arm64; test API26/28 managed compatibility, API29+ public NDK optional, higher APIs without private Binder. |
| Efficiency | Local host microbenchmark, native byte count only | Same build/input/device A/B APK and compressed bytes, PSS/RSS, CPU, startup/recovery latency, long-running wakelocks/battery. No claim from microbenchmark alone. |

## Exit criteria for replacement

1. Resolve namespace/redistribution and compatibility conditions. Independently
   establish a distinct authorized protocol, not an impersonation.
2. Build a bounded authenticated Binder/managed bridge and original Rust
   registry/session logic with exhaustive negative tests before any process or
   permission-changing call is supported. Keep one live engine, explicit
   opt-in and verified stop; no silent takeover.
3. Bring supported client and user-service/Rish features to real-device parity,
   prove clean stop/revoke and compatibility with APK upgrades and Android
   permission boundaries. Verify all exact CI lanes, minified runtime, signing
   identity and artifact hash.
4. Only with owner review and successful hardware/client parity, remove
   obsolete bundled APK/starter/Rish/API/provider dependencies and maintain
   required notices. Until then the existing Next server and fallback remain.
