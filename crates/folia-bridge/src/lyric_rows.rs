//! 歌词行 → 逐词区间（码点偏移）的纯计算，与平台无关，方便在桌面上直接测。

/// 一句歌词算完的结果：每个词的起点毫秒、每个词的结束码点、以及「最后一个词唱完」的时刻。
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Rows {
    pub times: Vec<i64>,
    pub ends: Vec<i32>,
    /// End time of every covered token (same length as `times`). Keeping the parser's word
    /// durations lets the renderer hold a long note for its real length instead of stretching
    /// the sweep to the next word or cutting a fast rap word short.
    pub end_times: Vec<i64>,
    pub word_end_ms: i64,
    pub line_end_ms: i64,
}

/// 把一句的逐词数据翻译成「码点区间 + 毫秒」。
///
/// * `text` 是这一句的完整文字，`words` 是 (词文本, 起点秒, 终点秒)。
/// * 词的结束用**码点数**表示，这样宿主只要按码点切一遍就能还原每个词的字。
/// * 词文本在句子里找不到时（被改写、多了空格、编码差异），不能直接丢掉这个词：
///   一丢，它的字会被并进下一个词的区间、时间却用下一个词的起点 —— 屏幕上就是「这几个字晚出来/像漏了」。
///   这里把它记成待并入的一段：起点留最早的，字并进下一个能找到的词里。
pub(crate) fn cover(text: &str, line_start: f64, line_end: f64, words: &[(String, f64, f64)]) -> Rows {
    let ms = |seconds: f64| (seconds * 1000.).round() as i64;
    let mut bytes = 0;
    let mut points = 0;
    let total_points = text.chars().count() as i32;
    let mut times = Vec::with_capacity(words.len());
    let mut ends = Vec::with_capacity(words.len());
    let mut end_times = Vec::with_capacity(words.len());
    // Start/end of a run of words that could not be matched verbatim. They are merged into the
    // next match so their characters still get sung at the right moment, never skipped.
    let mut pending: Option<(f64, f64)> = None;
    let mut last_time = i64::MIN;
    for (word, start, end_time) in words {
        if word.is_empty() {
            continue;
        }
        let Some(rest) = text.get(bytes..) else { break };
        let Some(at) = rest.find(word.as_str()) else {
            let slot = pending.get_or_insert((*start, *end_time));
            slot.0 = slot.0.min(*start);
            slot.1 = slot.1.max(*end_time);
            continue;
        };
        let end = at + word.len();
        points += rest[..end].chars().count() as i32;
        bytes += end;
        let (token_start, token_end) = match pending.take() {
            Some((pending_start, pending_end)) => (pending_start.min(*start), pending_end.max(*end_time)),
            None => (*start, *end_time),
        };
        let stamp = ms(token_start).max(last_time);
        let stop = ms(token_end).max(stamp);
        last_time = stamp;
        times.push(stamp);
        ends.push(points);
        end_times.push(stop);
    }
    if times.is_empty() && !text.is_empty() {
        let last_word_end = words.last().map_or(line_end, |(_, _, end)| *end);
        times.push(ms(line_start));
        ends.push(total_points);
        end_times.push(ms(last_word_end).max(ms(line_start)));
    } else if let Some(&last_end) = ends.last() {
        if last_end < total_points {
            if let Some((pending_start, pending_end)) = pending {
                let stamp = ms(pending_start).max(last_time);
                times.push(stamp);
                ends.push(total_points);
                end_times.push(ms(pending_end).max(stamp));
            } else if let Some(last_end_slot) = ends.last_mut() {
                // Only trailing spaces/punctuation were left after the final matched word.
                *last_end_slot = total_points;
            }
        }
    }
    let last_word_end = words.last().map_or(line_end, |(_, _, end)| *end);
    let last_covered_end_ms = end_times.iter().copied().max();
    let word_end_ms = last_covered_end_ms.unwrap_or_else(|| ms(last_word_end));
    Rows {
        times,
        ends,
        end_times,
        word_end_ms,
        line_end_ms: ms(line_end.max(last_word_end)).max(word_end_ms),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn chars(text: &str) -> i32 {
        text.chars().count() as i32
    }

    /// 逐字时间（中文客户端常见）要逐字盖满，一个字都不能漏。
    #[test]
    fn covers_every_character_with_word_times() {
        let text = "当糖果色的天空把整座城市都染成甜的";
        let list: Vec<char> = text.chars().collect();
        let words: Vec<(String, f64, f64)> = list
            .iter()
            .enumerate()
            .map(|(index, ch)| {
                let start = index as f64 * 0.2;
                (ch.to_string(), start, start + 0.2)
            })
            .collect();
        let rows = cover(text, 0.0, 6.0, &words);
        assert_eq!(rows.ends.len(), list.len());
        assert_eq!(*rows.ends.last().unwrap(), chars(text));
        assert!(rows.times.windows(2).all(|window| window[0] <= window[1]));
    }

    /// 没有逐字时间时（纯 LRC）整句算一个词，也要盖满。
    #[test]
    fn covers_whole_line_without_word_times() {
        let text = "我们就在这条街上来回走了一整夜";
        let words = vec![(text.to_owned(), 8.0, 12.0)];
        let rows = cover(text, 8.0, 12.0, &words);
        assert_eq!(rows.ends, vec![chars(text)]);
        assert_eq!(rows.times, vec![8000]);
    }

    /// 词文本对不上（多空格 / 被改写）时，仍然要盖满整句，起点不能倒退，时间不能整段丢。
    #[test]
    fn survives_mismatched_words() {
        let text = "糖果 派对歌词测试";
        let words = vec![
            ("糖果".to_owned(), 0.0, 0.4),
            ("不存在的词".to_owned(), 0.4, 0.8),
            ("歌词".to_owned(), 0.8, 1.2),
            ("测试".to_owned(), 1.2, 1.6),
        ];
        let rows = cover(text, 0.0, 1.6, &words);
        assert_eq!(*rows.ends.last().unwrap(), chars(text));
        assert!(rows.times.windows(2).all(|window| window[0] <= window[1]));
        // 找不到的那个词的起点被并进下一个词，而不是把这一段字推到后面
        assert_eq!(rows.times, vec![0, 400, 1200]);
    }

    /// 开头就找不到的词：起点用最早的词，别让整句推迟。
    #[test]
    fn keeps_earliest_start_when_leading_words_miss() {
        let text = "糖果派对";
        let words = vec![
            ("XX".to_owned(), 0.5, 0.8),
            ("糖果".to_owned(), 0.8, 1.2),
            ("派对".to_owned(), 1.2, 1.6),
        ];
        let rows = cover(text, 0.5, 1.6, &words);
        assert_eq!(rows.times, vec![500, 1200]);
        assert_eq!(*rows.ends.last().unwrap(), chars(text));
    }

    /// 末尾有词对不上时，尾部文字也必须被最后一个区间盖住，并保留自己的结束时间。
    #[test]
    fn covers_trailing_unmatched_words_and_keeps_end_times() {
        let text = "握住我的手";
        let words = vec![
            ("握住".to_owned(), 1.0, 1.4),
            ("我的".to_owned(), 1.4, 1.8),
            ("手不匹配".to_owned(), 1.8, 2.8),
        ];
        let rows = cover(text, 1.0, 2.8, &words);
        assert_eq!(*rows.ends.last().unwrap(), chars(text));
        assert_eq!(rows.times.len(), rows.end_times.len());
        assert_eq!(rows.end_times.last().copied(), Some(2800));
        assert!(rows.end_times.windows(2).all(|w| w[1] >= w[0]));
    }

    /// 词级时长（长音）要逐一保留，不能在桥接层丢掉。
    #[test]
    fn preserves_word_durations_for_long_notes() {
        let text = "爱";
        let words = vec![("爱".to_owned(), 2.0, 5.5)];
        let rows = cover(text, 2.0, 5.5, &words);
        assert_eq!(rows.end_times, vec![5500]);
    }

    /// 尾词长音超过句末/下一句起点时，桥接层也要保住真实结束时刻，不能被句末时间截短。
    #[test]
    fn keeps_terminal_long_note_past_line_end() {
        let text = "爱";
        let words = vec![("爱".to_owned(), 2.0, 4.5)];
        let rows = cover(text, 2.0, 3.0, &words);
        assert_eq!(rows.end_times, vec![4500]);
        assert_eq!(rows.word_end_ms, 4500);
        assert!(rows.line_end_ms >= 4500);
    }

    /// 空句不能崩，也不能返回垃圾区间。
    #[test]
    fn empty_line_is_safe() {
        let rows = cover("", 0.0, 1.0, &[]);
        assert!(rows.times.is_empty() && rows.ends.is_empty());
        assert_eq!(rows.line_end_ms, 1000);
    }
}
