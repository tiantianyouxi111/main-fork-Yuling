// LRC-style time tags such as `[01:23.45]` and `<01:23.456>`.

/// A time tag found in a string; `start..end` is its byte range including the brackets.
pub struct Tag {
    pub time: f64,
    pub start: usize,
    pub end: usize,
}

/// Parses `mm:ss.xx` and the looser variants found in the wild: `m:ss` without a fraction,
/// one-digit minutes or seconds, and one to three fraction digits after a `.` or `:`.
pub fn parse_clock(s: &str) -> Option<f64> {
    let s = s.trim();
    let (minutes, rest) = s.split_once(':')?;
    let (seconds, fraction) = match rest.find(['.', ':']) {
        Some(index) => (&rest[..index], Some(&rest[index + 1..])),
        None => (rest, None),
    };
    let valid = |part: &str, len: std::ops::RangeInclusive<usize>| {
        len.contains(&part.len()) && part.bytes().all(|b| b.is_ascii_digit())
    };
    if !valid(minutes, 1..=3) || !valid(seconds, 1..=2) {
        return None;
    }

    let number = |part: &str| part.parse::<f64>().ok();
    let fraction = match fraction {
        Some(part) => {
            if !valid(part, 1..=3) {
                return None;
            }
            number(part)? / 10f64.powi(part.len() as i32)
        }
        None => 0.0,
    };
    Some(number(minutes)? * 60.0 + number(seconds)? + fraction)
}

/// Finds every `open`…`close` tag whose body is a clock, in order.
pub fn scan(s: &str, open: char, close: char) -> Vec<Tag> {
    let mut tags = Vec::new();
    let mut from = 0;
    while let Some(offset) = s[from..].find(open) {
        let start = from + offset;
        let Some(len) = s[start + 1..].find(close) else { break };
        let end = start + 1 + len + 1;
        match parse_clock(&s[start + 1..end - 1]) {
            Some(time) => {
                tags.push(Tag { time, start, end });
                from = end;
            }
            None => from = start + 1,
        }
    }
    tags
}

/// Splits a line that opens with one or more `[mm:ss.xx]` tags into the first tag's time and the text after the tags.
pub fn leading(line: &str) -> Option<(f64, &str)> {
    let mut time = None;
    let mut rest = line;
    while let Some(body) = rest.strip_prefix('[') {
        let Some((clock, after)) = body.split_once(']') else { break };
        let Some(tag_time) = parse_clock(clock) else { break };
        time.get_or_insert(tag_time);
        rest = after;
    }
    Some((time?, rest))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_standard_and_compact_timestamps() {
        assert_eq!(parse_clock("01:23.45"), Some(83.45));
        assert_eq!(parse_clock("00:12.5"), Some(12.5));
        assert_eq!(parse_clock("0:02"), Some(2.0));
        assert_eq!(parse_clock("0:02:500"), Some(2.5));
        assert_eq!(parse_clock("100:00.000"), Some(6000.0));
        assert_eq!(parse_clock("0:2"), Some(2.0));
        assert_eq!(parse_clock(" 00:02 "), Some(2.0));
    }

    #[test]
    fn rejects_non_clocks() {
        assert_eq!(parse_clock("ti:title"), None);
        assert_eq!(parse_clock("12"), None);
        assert_eq!(parse_clock("0:02.1234"), None);
        assert_eq!(parse_clock("ab:cd"), None);
        assert_eq!(parse_clock("0:123"), None);
    }
}
