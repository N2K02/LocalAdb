//! Pure, bounded command-assistant ranking. Only numeric term weights, masks
//! and preference bonuses cross JNI; no query text, package names, commands,
//! output, device identifiers or execution context in numeric rank packets.
//! Version 2 accepts only an isolated ASCII typo token and catalog names.
//! No storage or privileges.
use core::ffi::c_void;

const MAX_CANDIDATES: usize = 64;
const MAX_TERMS: usize = 80;
const MAX_RESULTS: usize = 7;
const HEADER: usize = 40;
const TERM_BYTES: usize = 32;
const MAX_BYTES: usize = HEADER + MAX_TERMS * TERM_BYTES + MAX_CANDIDATES * 8;
const INVALID: i64 = -1;

struct Reader<'a>(&'a [u8]);
impl Reader<'_> {
    fn take<const N: usize>(&mut self) -> Option<[u8; N]> {
        let bytes = self.0.get(..N)?.try_into().ok()?;
        self.0 = self.0.get(N..)?;
        Some(bytes)
    }
    fn u32(&mut self) -> Option<u32> {
        Some(u32::from_le_bytes(self.take()?))
    }
    fn u64(&mut self) -> Option<u64> {
        Some(u64::from_le_bytes(self.take()?))
    }
    fn f64(&mut self) -> Option<f64> {
        Some(f64::from_bits(self.u64()?))
    }
}

/// Returns up to seven one-based catalog indices, low byte first, in stable
/// descending score order. Zero is padding; -1 means use the exact fallback.
/// The floating-point operation order follows the former Kotlin implementation
/// (term order, then preference bonus, then missing-package penalty).
fn rank(input: &[u8]) -> Option<i64> {
    let mut r = Reader(input);
    if r.u32()? != 1 {
        return None;
    }
    let count = r.u32()? as usize;
    let term_count = r.u32()? as usize;
    let limit = r.u32()? as usize;
    let needed = r.f64()?;
    let app_mask = r.u64()?;
    let target = r.u32()?;
    if r.u32()? != 0
        || !(1..=MAX_CANDIDATES).contains(&count)
        || !(1..=MAX_TERMS).contains(&term_count)
        || !(1..=MAX_RESULTS).contains(&limit)
        || !needed.is_finite()
        || needed <= 0.0
        || target > 1
        || input.len() != HEADER + term_count * TERM_BYTES + count * 8
    {
        return None;
    }
    let valid = u64::MAX >> (MAX_CANDIDATES - count);
    if app_mask & !valid != 0 {
        return None;
    }
    let mut coverage = [0.0; MAX_CANDIDATES];
    let mut scores = [0.0; MAX_CANDIDATES];
    let mut qualifying = 0;
    for _ in 0..term_count {
        let weight = r.f64()?;
        let title = r.u64()?;
        let command = r.u64()?;
        let description = r.u64()?;
        if !weight.is_finite() || weight <= 0.0 || (title | command | description) & !valid != 0 {
            return None;
        }
        qualifying |= title | command;
        // Disjoint masks preserve title > command > description priority.
        // Compute each score contribution once per term, not per candidate.
        // A candidate receives exactly one addition in the original term order.
        for (mut found, contribution) in [
            (title, weight * 3.0),
            (command & !title, weight * 2.0),
            (description & !(title | command), weight),
        ] {
            while found != 0 {
                let i = found.trailing_zeros() as usize;
                found &= found - 1;
                coverage[i] += weight;
                scores[i] += contribution;
            }
        }
    }

    // Keep only top K. Iterate in catalog order and move a result only on a
    // strict improvement, preserving the Kotlin stable-sort behavior on ties.
    let mut picks = [0u8; MAX_RESULTS];
    let mut best = [f64::NEG_INFINITY; MAX_RESULTS];
    for (i, score) in scores.iter().enumerate().take(count) {
        let bonus = r.f64()?;
        if !bonus.is_finite() || !coverage[i].is_finite() || !score.is_finite() {
            return None;
        }
        let bit = 1u64 << i;
        if qualifying & bit == 0
            || coverage[i] / needed < 0.6
            || (target != 0 && app_mask & bit == 0)
        {
            continue;
        }
        let final_score = score + bonus
            - if target == 0 && app_mask & bit != 0 {
                0.5
            } else {
                0.0
            };
        if !final_score.is_finite() {
            return None;
        }
        for j in 0..limit {
            if final_score > best[j] {
                for k in (j + 1..limit).rev() {
                    best[k] = best[k - 1];
                    picks[k] = picks[k - 1];
                }
                best[j] = final_score;
                picks[j] = (i + 1) as u8;
                break;
            }
        }
    }
    if !r.0.is_empty() {
        return None;
    }
    let mut packed = 0u64;
    for (i, p) in picks.iter().enumerate() {
        packed |= u64::from(*p) << (i * 8);
    }
    Some(packed as i64)
}

/// JNI table slots 230/231 are GetDirectBufferAddress/Capacity in the
/// specification. The managed caller owns a thread-local direct ByteBuffer,
/// passes its initialized byte length, and never mutates it during this call.
/// No reference or pointer outlives the call, no borrowed buffer is written.
///
/// # Safety
/// The JVM provides a valid JNIEnv and local reference. The tables
/// are accessed only after non-null checks; capacity, length, and pointer
/// are checked before creating a slice. The private, typed Java declaration
/// and Kotlin owner ensure the direct buffer is not closed or mutated during
/// the synchronous call. A malformed packet itself is always safe to parse.
#[no_mangle]
pub unsafe extern "system" fn Java_dev_n2k02_localadb_NativeCommandRank_nativeRank(
    env: *mut *const *const c_void,
    _class: *mut c_void,
    buffer: *mut c_void,
    length: i32,
) -> i64 {
    if env.is_null() || buffer.is_null() || length < HEADER as i32 || length > MAX_BYTES as i32 {
        return INVALID;
    }
    // SAFETY: The JNIEnv table layout/function ABI are fixed by the JNI
    // specification; the pointers are used solely for these two documented
    // direct-buffer operations on the private local-reference argument.
    unsafe {
        let table = *env;
        if table.is_null() {
            return INVALID;
        }
        let addr_slot = *table.add(230);
        let capacity_slot = *table.add(231);
        if addr_slot.is_null() || capacity_slot.is_null() {
            return INVALID;
        }
        type Addr =
            unsafe extern "system" fn(*mut *const *const c_void, *mut c_void) -> *mut c_void;
        type Capacity = unsafe extern "system" fn(*mut *const *const c_void, *mut c_void) -> i64;
        let capacity: Capacity = core::mem::transmute(capacity_slot);
        if capacity(env, buffer) < i64::from(length) {
            return INVALID;
        }
        let address: Addr = core::mem::transmute(addr_slot);
        let bytes = address(env, buffer).cast::<u8>();
        if bytes.is_null() {
            return INVALID;
        }
        let input = core::slice::from_raw_parts(bytes, length as usize);
        if input.starts_with(&2u32.to_le_bytes()) {
            super::command_typo::closest(input).unwrap_or(INVALID)
        } else {
            rank(input).unwrap_or(INVALID)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn packet(
        needed: f64,
        apps: u64,
        target: u32,
        terms: &[(f64, u64, u64, u64)],
        bonuses: &[f64],
        limit: u32,
    ) -> Vec<u8> {
        let mut b = Vec::new();
        for n in [1, bonuses.len() as u32, terms.len() as u32, limit] {
            b.extend(n.to_le_bytes());
        }
        b.extend(needed.to_le_bytes());
        b.extend(apps.to_le_bytes());
        b.extend(target.to_le_bytes());
        b.extend(0u32.to_le_bytes());
        for &(w, t, c, d) in terms {
            b.extend(w.to_le_bytes());
            b.extend(t.to_le_bytes());
            b.extend(c.to_le_bytes());
            b.extend(d.to_le_bytes());
        }
        for &v in bonuses {
            b.extend(v.to_le_bytes());
        }
        b
    }

    // Previous per-candidate scoring, independently retained for parity.
    fn reference_rank(input: &[u8]) -> Option<i64> {
        let mut r = Reader(input);
        if r.u32()? != 1 {
            return None;
        }
        let count = r.u32()? as usize;
        let term_count = r.u32()? as usize;
        let limit = r.u32()? as usize;
        let needed = r.f64()?;
        let app_mask = r.u64()?;
        let target = r.u32()?;
        if r.u32()? != 0
            || !(1..=MAX_CANDIDATES).contains(&count)
            || !(1..=MAX_TERMS).contains(&term_count)
            || !(1..=MAX_RESULTS).contains(&limit)
            || !needed.is_finite()
            || needed <= 0.0
            || target > 1
            || input.len() != HEADER + term_count * TERM_BYTES + count * 8
        {
            return None;
        }
        let valid = u64::MAX >> (MAX_CANDIDATES - count);
        if app_mask & !valid != 0 {
            return None;
        }
        let mut coverage = [0.0; MAX_CANDIDATES];
        let mut scores = [0.0; MAX_CANDIDATES];
        let mut qualifying = 0;
        for _ in 0..term_count {
            let weight = r.f64()?;
            let title = r.u64()?;
            let command = r.u64()?;
            let description = r.u64()?;
            if !weight.is_finite() || weight <= 0.0 || (title | command | description) & !valid != 0
            {
                return None;
            }
            qualifying |= title | command;
            let mut found = title | command | description;
            while found != 0 {
                let i = found.trailing_zeros() as usize;
                let bit = 1u64 << i;
                found &= found - 1;
                coverage[i] += weight;
                scores[i] += weight
                    * if title & bit != 0 {
                        3.0
                    } else if command & bit != 0 {
                        2.0
                    } else {
                        1.0
                    };
            }
        }

        // Keep only top K. Iterate in catalog order and move a result only on a
        // strict improvement, preserving the Kotlin stable-sort behavior on ties.
        let mut picks = [0u8; MAX_RESULTS];
        let mut best = [f64::NEG_INFINITY; MAX_RESULTS];
        for (i, score) in scores.iter().enumerate().take(count) {
            let bonus = r.f64()?;
            if !bonus.is_finite() || !coverage[i].is_finite() || !score.is_finite() {
                return None;
            }
            let bit = 1u64 << i;
            if qualifying & bit == 0
                || coverage[i] / needed < 0.6
                || (target != 0 && app_mask & bit == 0)
            {
                continue;
            }
            let final_score = score + bonus
                - if target == 0 && app_mask & bit != 0 {
                    0.5
                } else {
                    0.0
                };
            if !final_score.is_finite() {
                return None;
            }
            for j in 0..limit {
                if final_score > best[j] {
                    for k in (j + 1..limit).rev() {
                        best[k] = best[k - 1];
                        picks[k] = picks[k - 1];
                    }
                    best[j] = final_score;
                    picks[j] = (i + 1) as u8;
                    break;
                }
            }
        }
        if !r.0.is_empty() {
            return None;
        }
        let mut packed = 0u64;
        for (i, p) in picks.iter().enumerate() {
            packed |= u64::from(*p) << (i * 8);
        }
        Some(packed as i64)
    }

    #[test]
    fn disjoint_term_masks_match_prior_ranking() {
        let mut seed = 47u64;
        let mut random = || {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
            seed
        };
        for case in 0..1024 {
            let count = 1 + (case % MAX_CANDIDATES);
            let valid = u64::MAX >> (MAX_CANDIDATES - count);
            let term_count = 1 + (case % MAX_TERMS);
            let terms: Vec<_> = (0..term_count)
                .map(|i| {
                    let title = random() & valid;
                    let command = random() & valid;
                    let description = random() & valid;
                    let weight = if case % 31 == 0 && i == 0 {
                        f64::MAX
                    } else {
                        ((random() % 128) + 1) as f64 / 8.0
                    };
                    (weight, title, command, description)
                })
                .collect();
            let bonuses: Vec<_> = (0..count).map(|_| (random() % 32) as f64 / 8.0).collect();
            let apps = random() & valid;
            let target = (case % 2) as u32;
            let needed = (term_count as f64) * 4.0;
            let p = packet(
                needed,
                apps,
                target,
                &terms,
                &bonuses,
                (1 + case % MAX_RESULTS) as u32,
            );
            assert_eq!(rank(&p), reference_rank(&p), "case {case}");
        }
        for masks in [(1, 1, 1), (0, 1, 1), (0, 0, 1)] {
            let (title, command, description) = masks;
            let p = packet(1.0, 0, 0, &[(1.0, title, command, description)], &[0.0], 1);
            assert_eq!(rank(&p), reference_rank(&p));
        }
    }

    #[test]
    fn stable_ties_coverage_title_and_target_filter() {
        let terms = [(1.0, 0b011, 0b100, 0b1000), (1.0, 0b111, 0, 0b1000)];
        let bonus = [0.0; 4];
        assert_eq!(rank(&packet(2.0, 0, 0, &terms, &bonus, 3)), Some(0x030201));
        assert_eq!(
            rank(&packet(2.0, 0b0101, 1, &terms, &bonus, 3)),
            Some(0x0301)
        );
        assert_eq!(
            rank(&packet(2.0, 0b0001, 0, &terms, &bonus, 3)),
            Some(0x030102)
        );
        assert_eq!(rank(&packet(4.0, 0, 0, &terms, &bonus, 3)), Some(0));
    }

    #[test]
    fn bonus_moves_preferred_and_limit_is_exact() {
        let terms = [(2.0, 0b101, 0b010, 0)];
        assert_eq!(
            rank(&packet(2.0, 0, 0, &terms, &[0.0, 3.0, 0.0], 2)),
            Some(0x0102)
        );
    }

    #[test]
    fn rejects_every_truncation_and_nonfinite_or_invalid_bits() {
        let p = packet(1.0, 0, 0, &[(1.0, 1, 0, 0)], &[0.0], 1);
        for n in 0..p.len() {
            assert_eq!(rank(&p[..n]), None, "length {n}");
        }
        let mut trailing = p.clone();
        trailing.push(0);
        assert_eq!(rank(&trailing), None);
        for bad in [f64::NAN, f64::INFINITY, -1.0, 0.0] {
            assert_eq!(rank(&packet(bad, 0, 0, &[(1.0, 1, 0, 0)], &[0.0], 1)), None);
            assert_eq!(rank(&packet(1.0, 0, 0, &[(bad, 1, 0, 0)], &[0.0], 1)), None);
        }
        assert_eq!(rank(&packet(1.0, 0, 0, &[(1.0, 2, 0, 0)], &[0.0], 1)), None);
        assert_eq!(
            rank(&packet(1.0, 0, 0, &[(1.0, 1, 0, 0)], &[f64::NAN], 1)),
            None
        );
        assert_eq!(rank(&packet(1.0, 2, 0, &[(1.0, 1, 0, 0)], &[0.0], 1)), None);
        assert_eq!(rank(&packet(1.0, 0, 2, &[(1.0, 1, 0, 0)], &[0.0], 1)), None);
    }

    #[test]
    fn handles_sign_bit_last_candidate_and_all_bounds() {
        let terms = [(1.0, 1u64 << 63, 0, 1); MAX_TERMS];
        assert_eq!(
            rank(&packet(
                80.0,
                1u64 << 63,
                1,
                &terms,
                &[0.0; MAX_CANDIDATES],
                7
            )),
            Some(64)
        );
        assert_eq!(
            rank(&packet(80.0, 0, 0, &terms, &[0.0; MAX_CANDIDATES + 1], 7)),
            None
        );
        assert_eq!(
            rank(&packet(80.0, 0, 0, &terms, &[0.0; MAX_CANDIDATES], 8)),
            None
        );
    }

    #[test]
    fn deterministic_malformed_packets_never_panic() {
        let mut x = 0x1234_5678u32;
        let p = packet(1.0, 0, 0, &[(1.0, 1, 0, 0)], &[0.0], 1);
        for i in 0..10_000 {
            x ^= x << 13;
            x ^= x >> 17;
            x ^= x << 5;
            let mut bytes = p.clone();
            let idx = (x as usize) % bytes.len();
            bytes[idx] ^= (x >> 24) as u8;
            bytes.truncate((i % (bytes.len() + 1)).min(bytes.len()));
            let _ = rank(&bytes);
        }
    }
}
