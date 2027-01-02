//! Original LocalADB lifecycle policy. No Binder, process control, permissions
//! or privileged execution crosses this ABI; Android remains the authority.
#![cfg_attr(not(test), no_std)]
#![deny(unsafe_op_in_unsafe_fn)]
use core::ffi::c_void;

mod command_rank;
mod command_typo;
mod privilege;

const INVALID: i64 = i64::MIN;
const RETRY_MS: i64 = 90_000;
const FIRST_MS: i64 = 10_000;
const SLOWEST_MS: i64 = 60_000;

// This versioned primitive contract is intentionally small. Bits are booleans
// from the authorized platform controller; unknown operations/bits fail closed.
const RECOVER: i32 = 1;
const PENDING: i32 = 2;
const PACE: i32 = 3;
const QUEUE_START: i32 = 4;
const BINDER_READY: i32 = 5;
const ADB_RETRY: i32 = 6;
const SAME_ANDROID_USER: i32 = 7;
const PERMISSION_READBACK: i32 = 8;
const PERMISSION_TARGET: i32 = 9;
const RETRY_DELAY: i32 = 10;
const RECOVERY_POLL: i32 = 11;
const CONSENT_FRESH: i32 = 12;
const CONSENT_MAX_AGE_MS: i64 = 300_000;
const RECOVERY_ROUTE: i32 = 15;
const ROUTE_PATIENCE: i32 = 16;
const MISSED_RECOVERY_DUE: i32 = 17;

fn bit(flags: i32, n: u32) -> bool {
    flags & (1 << n) != 0
}

fn evaluate(op: i32, flags: i32, a: i64, b: i64) -> i64 {
    match op {
        14 => privilege::snapshot(flags, a, b),
        // ADB verified, auto enabled, manual stop, busy, live Binder.
        RECOVER if flags & !31 == 0 && a >= 0 && b == 0 => {
            (bit(flags, 0)
                && bit(flags, 1)
                && !bit(flags, 2)
                && !bit(flags, 3)
                && !bit(flags, 4)
                && a >= RETRY_MS) as i64
        }
        PENDING if flags & !3 == 0 && a == 0 && b == 0 => (bit(flags, 0) && !bit(flags, 1)) as i64,
        // Saturating math makes even malformed extreme health intervals bounded.
        PACE if flags & !1 == 0 && a >= 0 && b == 0 => {
            if bit(flags, 0) {
                a.saturating_mul(2).clamp(FIRST_MS, SLOWEST_MS)
            } else {
                FIRST_MS
            }
        }
        // wanted, auto, manually stopped, busy. Explicit authenticated resume
        // is represented by wanted only after the Kotlin controller gates it.
        QUEUE_START if flags & !15 == 0 && a == 0 && b == 0 => {
            if !bit(flags, 0) && (!bit(flags, 1) || bit(flags, 2)) {
                0 // disabled/stopped
            } else if !bit(flags, 0) && bit(flags, 3) {
                1 // already queued
            } else {
                2 // queue existing authorized controller action
            }
        }
        BINDER_READY
            if flags & !1 == 0
                && (0..=i64::from(i32::MAX)).contains(&a)
                && (0..=i64::from(i32::MAX)).contains(&b) =>
        {
            (bit(flags, 0) && a == 2000 && b >= 13) as i64
        }
        ADB_RETRY if flags & !3 == 0 && a == 0 && b == 0 => {
            (!(bit(flags, 0) && bit(flags, 1))) as i64
        }
        SAME_ANDROID_USER
            if flags == 0
                && (0..=i64::from(i32::MAX)).contains(&a)
                && (0..=i64::from(i32::MAX)).contains(&b) =>
        {
            // Merely an additional isolation predicate, never a grant.
            (a / 100_000 == b / 100_000) as i64
        }
        // The observed upstream permission mask is 0 (not yet decided),
        // 2 (allowed), or 4 (denied). Both bits and unknown bits are ambiguous,
        // never a grant or evidence that a revoke succeeded.
        PERMISSION_READBACK if flags == 0 && b == 0 => match a {
            0 => 0,
            2 => 1,
            4 => 2,
            _ => INVALID,
        },
        // Trusted managed-side observations, not a privilege decision:
        // authority current, single UID package, exact package/UID,
        // declared API, matching installation/signers, explicit user
        // consent, and operation not stopped/restarting.
        PERMISSION_TARGET
            if flags & !127 == 0
                && (0..=i64::from(i32::MAX)).contains(&a)
                && (0..=i64::from(i32::MAX)).contains(&b) =>
        {
            (flags == 127 && a / 100_000 == b / 100_000) as i64
        }
        // First failure retains the original 90-second retry. Further
        // identical automatic failures back off with a fixed 15-minute cap.
        RETRY_DELAY if flags == 0 && (0..=8).contains(&a) && b == 0 => match a {
            0 | 1 => 90_000,
            2 => 180_000,
            3 => 360_000,
            4 => 720_000,
            _ => 900_000,
        },
        // Poll the local service less often only while a verified transport is
        // already present and a known retry is not due. Intentional Stop or
        // definite integrity failure never triggers additional launch attempts.
        RECOVERY_POLL if flags & !1 == 0 && (0..=8).contains(&a) && b >= 0 => {
            if bit(flags, 0) {
                SLOWEST_MS
            } else if a < 2 {
                FIRST_MS
            } else {
                b.clamp(FIRST_MS, SLOWEST_MS)
            }
        }
        // Monotonic, process-local consent freshness only. Actual user,
        // package and original Binder identity are checked in Android.
        CONSENT_FRESH if flags == 0 && a >= 0 && b >= a => (b - a <= CONSENT_MAX_AGE_MS) as i64,
        // TCP consent/listener, Wi-Fi, wireless listener, restore already
        // permitted by the managed platform controller. This is not a grant.
        RECOVERY_ROUTE if flags & !31 == 0 && a == 0 && b == 0 => {
            if (bit(flags, 0) && bit(flags, 1)) || (bit(flags, 2) && bit(flags, 3)) {
                0 // OPEN
            } else if !bit(flags, 2) {
                2 // NO_WIFI
            } else if bit(flags, 4) {
                1 // SOON
            } else {
                3 // CLOSED
            }
        }
        ROUTE_PATIENCE if flags & !1 == 0 && (0..=3).contains(&a) && b == 0 => {
            match (a, bit(flags, 0)) {
                (1 | 2, true) => i64::MAX,
                (1, false) => 20_000,
                (3, true) => 45_000,
                _ => 0,
            }
        }
        MISSED_RECOVERY_DUE
            if flags == 0 && (i64::from(i32::MIN)..=i64::from(i32::MAX)).contains(&a) && b == 0 =>
        {
            (a < 4 || a % 8 == 0) as i64
        }
        _ => INVALID,
    }
}

/// Scalar JNI ABI only: no object references are accessed, no native allocation,
/// no thread or native state. The JVM supplies env/class pointers which are unused.
#[no_mangle]
pub extern "system" fn Java_dev_n2k02_localadb_NativeShizukuLifecycle_nativeEvaluate(
    _env: *mut c_void,
    _clazz: *mut c_void,
    op: i32,
    flags: i32,
    a: i64,
    b: i64,
) -> i64 {
    evaluate(op, flags, a, b)
}

// A panic is not expected: all inputs are scalar and operations bounded. No
// unwind can cross FFI. Explicitly link system libc on Android (DT_NEEDED).
#[cfg(not(test))]
#[link(name = "c")]
extern "C" {
    fn abort() -> !;
}
#[cfg(not(test))]
#[panic_handler]
fn panic(_: &core::panic::PanicInfo<'_>) -> ! {
    // SAFETY: system libc abort never returns/unwinds through JNI.
    unsafe { abort() }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn consent_freshness_is_bounded_and_monotonic() {
        assert_eq!(evaluate(CONSENT_FRESH, 0, 0, 0), 1);
        assert_eq!(evaluate(CONSENT_FRESH, 0, 10, 300_010), 1);
        assert_eq!(evaluate(CONSENT_FRESH, 0, 10, 300_011), 0);
        assert_eq!(evaluate(CONSENT_FRESH, 0, 10, 9), INVALID);
        assert_eq!(evaluate(CONSENT_FRESH, 0, -1, 5), INVALID);
        assert_eq!(evaluate(CONSENT_FRESH, 0, 0, i64::MAX), 0);
        assert_eq!(evaluate(CONSENT_FRESH, 0, i64::MAX, i64::MAX), 1);
        assert_eq!(evaluate(CONSENT_FRESH, 1, 0, 0), INVALID);
    }

    #[test]
    fn exhaustive_boolean_contracts() {
        for f in 0..32 {
            for elapsed in [0, 89_999, 90_000, i64::MAX] {
                assert_eq!(
                    evaluate(RECOVER, f, elapsed, 0),
                    (f == 3 && elapsed >= RETRY_MS) as i64
                );
            }
        }
        for f in 0..16 {
            let wanted = f & 1 != 0;
            let paused = f & 2 == 0 || f & 4 != 0;
            let busy = f & 8 != 0;
            let expected = if !wanted && paused {
                0
            } else if !wanted && busy {
                1
            } else {
                2
            };
            assert_eq!(evaluate(QUEUE_START, f, 0, 0), expected);
        }
        for f in 0..4 {
            assert_eq!(evaluate(PENDING, f, 0, 0), (f == 1) as i64);
            assert_eq!(evaluate(ADB_RETRY, f, 0, 0), (f != 3) as i64);
        }
    }

    #[test]
    fn pacing_saturates_bounds() {
        for (input, expected) in [
            (0, FIRST_MS),
            (10_000, 20_000),
            (20_000, 40_000),
            (40_000, SLOWEST_MS),
            (60_000, SLOWEST_MS),
            (i64::MAX, SLOWEST_MS),
        ] {
            assert_eq!(evaluate(PACE, 1, input, 0), expected);
            assert_eq!(evaluate(PACE, 0, input, 0), FIRST_MS);
        }
    }

    #[test]
    fn authorization_observations_fail_closed() {
        for uid in [0, 1000, 1999, 2000, 2001, 102000, i64::from(i32::MAX)] {
            for version in [0, 12, 13, 14, i64::from(i32::MAX)] {
                assert_eq!(evaluate(BINDER_READY, 0, uid, version), 0);
                assert_eq!(
                    evaluate(BINDER_READY, 1, uid, version),
                    (uid == 2000 && version >= 13) as i64
                );
            }
        }
        for uid in [0, 10_000, 112_345, 999_999, i64::from(i32::MAX)] {
            for peer in [0, 19_999, 112_345, 999_998, i64::from(i32::MAX)] {
                assert_eq!(
                    evaluate(SAME_ANDROID_USER, 0, uid, peer),
                    (uid / 100_000 == peer / 100_000) as i64
                );
            }
        }
    }

    #[test]
    fn exact_permission_observations_and_all_required_target_proofs() {
        for raw in -32..=32 {
            let expected = match raw {
                0 => 0,
                2 => 1,
                4 => 2,
                _ => INVALID,
            };
            assert_eq!(evaluate(PERMISSION_READBACK, 0, raw, 0), expected);
        }
        for flags in 0..128 {
            assert_eq!(
                evaluate(PERMISSION_TARGET, flags, 10_000, 10_001),
                (flags == 127) as i64
            );
            assert_eq!(evaluate(PERMISSION_TARGET, flags, 110_000, 10_001), 0);
        }
        assert_eq!(evaluate(PERMISSION_READBACK, 1, 2, 0), INVALID);
        assert_eq!(evaluate(PERMISSION_TARGET, 127, -1, 10_001), INVALID);
    }

    #[test]
    fn adaptive_failure_pace_keeps_first_attempt_and_caps_repeats() {
        let expected = [
            90_000, 90_000, 180_000, 360_000, 720_000, 900_000, 900_000, 900_000, 900_000,
        ];
        for (n, delay) in expected.into_iter().enumerate() {
            assert_eq!(evaluate(RETRY_DELAY, 0, n as i64, 0), delay);
            for remaining in [0, 1, 10_000, 30_000, 60_000, i64::MAX] {
                assert_eq!(evaluate(RECOVERY_POLL, 1, n as i64, remaining), SLOWEST_MS);
                assert_eq!(
                    evaluate(RECOVERY_POLL, 0, n as i64, remaining),
                    if n < 2 {
                        FIRST_MS
                    } else {
                        remaining.clamp(FIRST_MS, SLOWEST_MS)
                    }
                );
            }
        }
        assert_eq!(evaluate(RETRY_DELAY, 0, 9, 0), INVALID);
        assert_eq!(evaluate(RECOVERY_POLL, 0, 0, -1), INVALID);
    }

    #[test]
    fn recovery_route_and_patience_match_original_wait_policy() {
        for flags in 0..32 {
            let expected = if flags & 3 == 3 || flags & 12 == 12 {
                0
            } else if flags & 4 == 0 {
                2
            } else if flags & 16 != 0 {
                1
            } else {
                3
            };
            assert_eq!(evaluate(RECOVERY_ROUTE, flags, 0, 0), expected);
        }
        let short = [0, 20_000, 0, 0];
        let long = [0, i64::MAX, i64::MAX, 45_000];
        for route in 0..4 {
            assert_eq!(evaluate(ROUTE_PATIENCE, 0, route, 0), short[route as usize]);
            assert_eq!(evaluate(ROUTE_PATIENCE, 1, route, 0), long[route as usize]);
        }
        assert_eq!(evaluate(RECOVERY_ROUTE, 32, 0, 0), INVALID);
        assert_eq!(evaluate(ROUTE_PATIENCE, 1, 4, 0), INVALID);
        for misses in -8..=100 {
            assert_eq!(
                evaluate(MISSED_RECOVERY_DUE, 0, misses, 0),
                (misses < 4 || misses % 8 == 0) as i64
            );
        }
        assert_eq!(evaluate(MISSED_RECOVERY_DUE, 0, i64::MAX, 0), INVALID);
    }

    #[test]
    fn malformed_scalar_abi_is_rejected() {
        for op in 0..10 {
            assert_eq!(evaluate(op, -1, 0, 0), INVALID);
            assert_eq!(evaluate(op, 0, -1, 0), INVALID);
        }
        assert_eq!(evaluate(BINDER_READY, 1, 2000, -1), INVALID);
        assert_eq!(evaluate(BINDER_READY, 1, i64::MAX, 14), INVALID);
        assert_eq!(evaluate(SAME_ANDROID_USER, 0, 2000, i64::MAX), INVALID);
        assert_eq!(evaluate(RECOVER, 3, RETRY_MS, 1), INVALID);
        assert_eq!(evaluate(PENDING, 4, 0, 0), INVALID);
    }
}
