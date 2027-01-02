//! Bounded adjacent-transposition edit distance for offline command-name hints.
//! Only the isolated ASCII token and public catalog names are accepted; no
//! arguments, shell output, package names or execution context cross this path.
const MAX_NAME: usize = 64;
const MAX_NAMES: usize = 64;
const HEADER: usize = 40;

fn name(input: &[u8]) -> bool {
    !input.is_empty()
        && input.len() <= MAX_NAME
        && input
            .iter()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b"_.-".contains(b))
}

// The previous full-matrix optimal-string-alignment recurrence needs only
// the current row and its two predecessors. No heap or retained state.
fn distance(a: &[u8], b: &[u8]) -> usize {
    let mut older = [0; MAX_NAME + 1];
    let mut previous = [0; MAX_NAME + 1];
    let mut current = [0; MAX_NAME + 1];
    for (j, value) in previous.iter_mut().enumerate().take(b.len() + 1) {
        *value = j;
    }
    for (i, x) in a.iter().enumerate() {
        current[0] = i + 1;
        for (j, y) in b.iter().enumerate() {
            let col = j + 1;
            let mut score = (previous[col] + 1)
                .min(current[j] + 1)
                .min(previous[j] + usize::from(x != y));
            if i > 0 && j > 0 && *x == b[j - 1] && a[i - 1] == *y {
                score = score.min(older[j - 1] + 1);
            }
            current[col] = score;
        }
        core::mem::swap(&mut older, &mut previous);
        core::mem::swap(&mut previous, &mut current);
    }
    previous[b.len()]
}

fn u32_at(input: &[u8], offset: usize) -> Option<usize> {
    Some(u32::from_le_bytes(input.get(offset..offset + 4)?.try_into().ok()?) as usize)
}

// Packet: version 2, candidate count, token length, 28 zero bytes;
// isolated token followed by (length, name) records. Zero is a valid no-hint
// result, one-based index otherwise, None signals the managed fallback.
pub(super) fn closest(input: &[u8]) -> Option<i64> {
    if u32_at(input, 0)? != 2 || input.get(12..HEADER)?.iter().any(|&b| b != 0) {
        return None;
    }
    let count = u32_at(input, 4)?;
    let len = u32_at(input, 8)?;
    if !(1..=MAX_NAMES).contains(&count) || !(2..=MAX_NAME).contains(&len) {
        return None;
    }
    let query = input.get(HEADER..HEADER + len)?;
    if !name(query) {
        return None;
    }
    let reach = if len <= 4 { 1 } else { 2 };
    let mut tail = input.get(HEADER + len..)?;
    let mut best = reach + 1;
    let mut pick = 0;
    for i in 1..=count {
        let size = u32_at(tail, 0)?;
        if !(1..=MAX_NAME).contains(&size) {
            return None;
        }
        let candidate = tail.get(4..4 + size)?;
        if !name(candidate) {
            return None;
        }
        tail = tail.get(4 + size..)?;
        if len.abs_diff(size) > reach {
            continue;
        }
        let score = distance(query, candidate);
        if score == 0 || score > reach {
            continue;
        }
        match score.cmp(&best) {
            core::cmp::Ordering::Less => {
                best = score;
                pick = i;
            }
            // Equal distance is ambiguous; never guess a command.
            core::cmp::Ordering::Equal => pick = 0,
            core::cmp::Ordering::Greater => {}
        }
    }
    if !tail.is_empty() {
        return None;
    }
    Some(pick as i64)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn packet(query: &[u8], candidates: &[&[u8]]) -> Vec<u8> {
        let mut input = Vec::new();
        for n in [2u32, candidates.len() as u32, query.len() as u32] {
            input.extend(n.to_le_bytes());
        }
        input.resize(HEADER, 0);
        input.extend(query);
        for candidate in candidates {
            input.extend((candidate.len() as u32).to_le_bytes());
            input.extend(*candidate);
        }
        input
    }

    fn reference(a: &[u8], b: &[u8]) -> usize {
        let mut matrix = vec![vec![0; b.len() + 1]; a.len() + 1];
        for (i, row) in matrix.iter_mut().enumerate() {
            row[0] = i;
        }
        for (j, v) in matrix[0].iter_mut().enumerate() {
            *v = j;
        }
        for i in 1..=a.len() {
            for j in 1..=b.len() {
                let cost = usize::from(a[i - 1] != b[j - 1]);
                matrix[i][j] = (matrix[i - 1][j] + 1)
                    .min(matrix[i][j - 1] + 1)
                    .min(matrix[i - 1][j - 1] + cost);
                if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] {
                    matrix[i][j] = matrix[i][j].min(matrix[i - 2][j - 2] + 1);
                }
            }
        }
        matrix[a.len()][b.len()]
    }

    #[test]
    fn rolling_rows_match_previous_matrix() {
        let mut seed = 20270102u64;
        let mut random = || {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
            seed >> 32
        };
        for _ in 0..2048 {
            let a: Vec<_> = (0..random() % 65)
                .map(|_| b'a' + (random() % 7) as u8)
                .collect();
            let b: Vec<_> = (0..random() % 65)
                .map(|_| b'a' + (random() % 7) as u8)
                .collect();
            assert_eq!(distance(&a, &b), reference(&a, &b));
        }
        assert_eq!(distance(b"getporp", b"getprop"), 1);
    }

    #[test]
    fn unique_best_and_malformed_packets() {
        assert_eq!(closest(&packet(b"getporp", &[b"pm", b"getprop"])), Some(2));
        assert_eq!(closest(&packet(b"ab", &[b"ac", b"ad"])), Some(0));
        assert_eq!(closest(&packet(b"abcd", &[b"x", b"abcd"])), Some(0));
        assert_eq!(closest(&packet(b"abcd", &[b"azcd", b"axyd"])), Some(1));
        let valid = packet(b"ab", &[b"ac"]);
        for len in 0..valid.len() {
            assert_eq!(closest(&valid[..len]), None);
        }
        let mut extra = valid.clone();
        extra.push(0);
        assert_eq!(closest(&extra), None);
        let mut reserved = valid.clone();
        reserved[12] = 1;
        assert_eq!(closest(&reserved), None);
        assert_eq!(closest(&packet(b"ab", &[b"a/b"])), None);
        assert_eq!(closest(&packet(b"ab", &[&[b'a'; 65]])), None);
    }
}
