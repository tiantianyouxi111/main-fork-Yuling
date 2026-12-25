// Estimated word timing for line-timed lyrics and the interlude lines placed in long gaps.

use folia_core::{INTERLUDE_TEXT, Line, Word};

const INTERLUDE_GAP: f64 = 3.0;
const MIN_WORD: f64 = 0.05;

/// Spreads a line's words over `start..end`, weighting CJK characters equally and longer Latin words more.
pub fn spread(text: &str, start: f64, end: f64) -> Vec<Word> {
    let mut tokens: Vec<(String, f64)> = Vec::new();
    for token in text.split_whitespace() {
        if token.chars().any(is_cjk) {
            tokens.extend(token.chars().map(|c| (c.to_string(), if is_cjk_punctuation(c) { 0.0 } else { 1.0 })));
        } else {
            tokens.push((token.to_owned(), 1.0 + token.chars().count() as f64 * 0.15));
        }
    }

    let total: f64 = tokens.iter().map(|(_, weight)| weight).sum();
    let per_weight = (end - start).max(0.1) * 0.9 / if total > 0.0 { total } else { 1.0 };
    let mut cursor = start;
    let mut words: Vec<Word> = tokens
        .into_iter()
        .map(|(text, weight)| {
            let duration = weight * per_weight;
            let word = Word { text, start: cursor, end: cursor + duration.max(MIN_WORD) };
            cursor += if weight > 0.0 { duration } else { MIN_WORD };
            word
        })
        .collect();

    if let Some(last_end) = words.last().map(|word| word.end)
        && last_end > end
    {
        let scale = (end - start) / (last_end - start);
        for word in &mut words {
            word.start = start + (word.start - start) * scale;
            word.end = start + (word.end - start) * scale;
        }
    }
    words
}

/// Inserts an interlude line before a late first line and into every gap longer than three seconds.
pub fn insert_interludes(lines: Vec<Line>) -> Vec<Line> {
    let mut out = Vec::with_capacity(lines.len() + 4);
    if let Some(first) = lines.first()
        && first.start > INTERLUDE_GAP
    {
        out.push(interlude(0.5, first.start - 0.5));
    }

    let mut lines = lines.into_iter().peekable();
    while let Some(line) = lines.next() {
        let gap_end = lines.peek().filter(|next| next.start - line.end > INTERLUDE_GAP).map(|next| next.start);
        let gap_start = line.end;
        out.push(line);
        if let Some(gap_end) = gap_end {
            out.push(interlude(gap_start + 0.05, gap_end - 0.05));
        }
    }
    out
}

fn interlude(start: f64, end: f64) -> Line {
    let step = (end - start) / 6.0;
    let words = (0..6)
        .map(|i| Word { text: ".".to_owned(), start: start + i as f64 * step, end: start + (i + 1) as f64 * step })
        .collect();
    Line { words, start, end, text: INTERLUDE_TEXT.to_owned(), ..Line::default() }
}

pub(crate) fn is_cjk(c: char) -> bool {
    matches!(c, '\u{4e00}'..='\u{9fa5}' | '\u{3040}'..='\u{30ff}' | '\u{ac00}'..='\u{d7af}')
}

pub(crate) fn is_cjk_punctuation(c: char) -> bool {
    matches!(c, '，' | '。' | '！' | '？' | '、' | '：' | '；' | '"' | '\'' | '）')
}

/// 日文假名（平假名 + 片假名）。日文一行常在 20 字上下，语速比汉字快不少。
pub(crate) fn is_kana(c: char) -> bool {
    matches!(c, '\u{3040}'..='\u{30ff}')
}

/// 这一句大概唱多久（秒）的上限：超过它就是间奏，不能摊进这一句的逐字进度。
///
/// 以前按「字符数 × 0.5 秒」估，拉丁字母和假名一多就会估出十几秒，于是整句的演唱时长
/// 被拉到下一句开头，逐字进度就一路慢下去（英文、日文歌最明显）。这里按语言分档：
/// 日文整句读得快、中文一板一眼、拉丁按词算，再各自留一点拖音余量。
pub(crate) fn singing_allowance(text: &str) -> f64 {
    let japanese = text.chars().any(is_kana);
    let mut script = 0.0;
    let mut latin = 0.0;
    for token in text.split_whitespace() {
        for c in token.chars() {
            if is_kana(c) || (japanese && is_cjk(c)) {
                script += 0.24;
            } else if is_cjk(c) {
                script += 0.42;
            } else if c.is_alphanumeric() || c == '\'' || c == '\u{2019}' {
                latin += 1.0;
            }
        }
        if latin > 0.0 {
            script += 0.28 + latin * 0.045;
            latin = 0.0;
        }
    }
    if script <= 0.0 {
        return 3.0;
    }
    if japanese {
        script * 1.25 + 0.8
    } else if text.chars().any(is_cjk) {
        script * 1.5 + 1.0
    } else {
        script * 1.3 + 0.5
    }
}
