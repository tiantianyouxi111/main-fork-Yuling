// How each platform decides a search page continues. The formulas are the original providers' own.

/// NetEase `searchSongs`: `songCount` of 0 is ignored, as `songCount || items.length` does, and
/// `hasMore` is `offset + items < total`.
pub fn netease_search_page(offset: u32, len: u32, song_count: Option<u64>) -> (bool, u32, u64) {
    let total = match song_count {
        Some(count) if count != 0 => count,
        _ => u64::from(len),
    };
    let next = offset.saturating_add(len);
    (u64::from(next) < total, next, total)
}

/// QQ session search: `hasMore` is the answer's `more`, and the next page starts at `page * pageSize`.
pub fn qq_session_search_page(more: bool, page: u32, page_size: u32) -> (bool, u32) {
    (more, page.saturating_mul(page_size))
}

/// QQ anonymous search: a page that came back full has another, at `page * pageSize`.
pub fn qq_anonymous_search_page(len: u32, page: u32, page_size: u32) -> (bool, u32) {
    (len == page_size, page.saturating_mul(page_size))
}

/// KuGou `pageOfWithRawItemCount`: the raw row count advances the offset, and a missing total means a full page.
pub fn kugou_search_page(offset: u32, raw_count: u32, limit: u32, total: Option<u64>) -> (bool, u32) {
    let next = offset.saturating_add(raw_count);
    let has_more = match total {
        Some(total) => u64::from(next) < total,
        None => raw_count == limit,
    };
    (has_more, next)
}
