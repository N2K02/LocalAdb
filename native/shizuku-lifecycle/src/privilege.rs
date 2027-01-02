//! Advisory only. A shell permission never authorizes a client operation.
use super::INVALID;

const MASK: i64 = (1 << 10) - 1;

// Two disjoint sets. Unknown is distinct from an explicit denial.
pub(super) fn snapshot(same_authority: i32, granted: i64, denied: i64) -> i64 {
    if same_authority != 1 || (granted | denied) & !MASK != 0 || granted & denied != 0 {
        return INVALID;
    }
    granted | (denied << 10)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserves_unknowns_and_rejects_conflicts_or_stale_sessions() {
        assert_eq!(snapshot(1, 0, 0), 0);
        for n in 0..10 {
            let bit = 1 << n;
            assert_eq!(snapshot(1, bit, 0), bit);
            assert_eq!(snapshot(1, 0, bit), bit << 10);
            assert_eq!(snapshot(1, bit, bit), INVALID);
        }
        assert_eq!(snapshot(1, 1, 2), 2049);
        for malformed in [-1, 1024, i64::MAX] {
            assert_eq!(snapshot(1, malformed, 0), INVALID);
            assert_eq!(snapshot(1, 0, malformed), INVALID);
        }
        for stale in [0, -1, 2] {
            assert_eq!(snapshot(stale, MASK, 0), INVALID);
        }
    }
}
