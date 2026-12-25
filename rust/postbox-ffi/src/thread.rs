use crate::{FfiExtraMedia, FfiMessage, FfiQuotedReply, FfiReaction};
use postbox_core::{ExtraMediaItem, Message, Provider, Reaction};
use std::collections::HashMap;

const REPLY_QUOTE_MAX_CHARS: usize = 160;

pub fn strip_msg_account_prefix(id: &str) -> &str {
    let Some((prefix, suffix)) = id.split_once(':') else {
        return id;
    };
    let valid_prefix = !prefix.is_empty() && prefix.bytes().all(is_prefix_byte);
    if valid_prefix && !suffix.is_empty() {
        suffix
    } else {
        id
    }
}

fn is_prefix_byte(byte: u8) -> bool {
    byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-'
}

fn reply_quote_line_text(line: &str) -> Option<&str> {
    let trimmed_start = line.trim_start();
    if trimmed_start == ">" {
        Some("")
    } else {
        line.strip_prefix("> ")
    }
}

pub fn split_leading_reply_quote(body: &str) -> (Option<String>, String) {
    let lines: Vec<&str> = body.split('\n').map(trim_cr).collect();
    let first = lines.first().copied().and_then(reply_quote_line_text);
    if first.is_none() {
        return (None, body.to_owned());
    }
    let mut quote_parts = Vec::new();
    let mut idx = 0;
    while idx < lines.len() {
        let Some(text) = reply_quote_line_text(lines[idx]) else {
            break;
        };
        let text = text.trim();
        if !text.is_empty() {
            quote_parts.push(text.to_owned());
        }
        idx += 1;
    }
    if idx < lines.len() && lines[idx].trim().is_empty() {
        idx += 1;
    }
    let remaining = lines[idx..].join("\n");
    (Some(quote_parts.join(" ")), remaining)
}

fn trim_cr(line: &str) -> &str {
    line.strip_suffix('\r').unwrap_or(line)
}

fn truncate_quote(snippet: &str) -> String {
    if snippet.chars().count() <= REPLY_QUOTE_MAX_CHARS {
        return snippet.to_owned();
    }
    let mut chars = snippet.char_indices();
    let cut = chars.nth(REPLY_QUOTE_MAX_CHARS - 1);
    let cut = cut.map_or(snippet.len(), |(ix, _)| ix);
    let prefix = snippet[..cut].trim_end();
    format!("{prefix}…")
}

fn parent_snippet(msg: &Message) -> String {
    let (_, stripped) = split_leading_reply_quote(&msg.body);
    let source = if stripped.trim().is_empty() {
        msg.body.as_str()
    } else {
        stripped.as_str()
    };
    let collapsed = source.split_whitespace().collect::<Vec<_>>();
    let collapsed = collapsed.join(" ");
    if collapsed.is_empty() {
        let trimmed = msg.filename.as_deref().map(str::trim);
        let non_empty = trimmed.filter(|name| !name.is_empty());
        return non_empty.unwrap_or("[Media]").to_owned();
    }
    collapsed
}

pub fn to_ffi_messages(
    messages: &[Message],
    extra_media: &HashMap<String, Vec<ExtraMediaItem>>,
) -> Vec<FfiMessage> {
    let mut by_exact: HashMap<&str, &Message> = HashMap::with_capacity(messages.len());
    let mut by_stripped: HashMap<&str, &Message> = HashMap::with_capacity(messages.len());
    for msg in messages {
        by_exact.insert(msg.msg_id.as_str(), msg);
        let bare = strip_msg_account_prefix(&msg.msg_id);
        by_stripped.entry(bare).or_insert(msg);
    }
    let mut out = Vec::with_capacity(messages.len());
    for msg in messages {
        let extras = extra_media.get(&msg.msg_id).map_or(&[][..], Vec::as_slice);
        out.push(to_ffi_message(msg, extras, &by_exact, &by_stripped));
    }
    out
}

pub fn to_ffi_message(
    msg: &Message,
    extras: &[ExtraMediaItem],
    by_exact: &HashMap<&str, &Message>,
    by_stripped: &HashMap<&str, &Message>,
) -> FfiMessage {
    let (inline_quote, clean_body) = split_leading_reply_quote(&msg.body);
    let reply_id = msg.reply_to_id.as_deref().filter(|id| !id.is_empty());
    let parent = reply_id.and_then(|id| resolve_parent(id, by_exact, by_stripped));
    let quoted = build_quoted(reply_id, parent, inline_quote);
    let body = if quoted.is_some() {
        clean_body
    } else {
        msg.body.clone()
    };
    let mut reactions = Vec::with_capacity(msg.reactions.len());
    for reaction in &msg.reactions {
        reactions.push(FfiReaction {
            emoji: reaction.emoji.clone(),
            count: reaction.count,
            from_me: reaction.from_me,
        });
    }
    let mut extra_items = Vec::with_capacity(extras.len());
    for item in extras {
        let idx = u32::try_from(item.file_index).unwrap_or(u32::MAX);
        extra_items.push(FfiExtraMedia {
            file_index: idx,
            media_kind: item.media_kind.as_str().to_owned(),
            mime_type: item.mime_type.clone(),
            filename: item.filename.clone(),
            file_size: item.file_size,
        });
    }
    FfiMessage {
        provider: msg.chat.provider.as_str().to_owned(),
        account_id: msg.chat.account.clone(),
        chat_id: msg.chat.id.clone(),
        msg_id: msg.msg_id.clone(),
        sender_id: msg.sender_id.clone(),
        sender_name: msg.sender_name.clone(),
        from_me: msg.from_me,
        ts: msg.ts.clone(),
        body,
        reply_to_id: msg.reply_to_id.clone(),
        reply_broadcast: msg.reply_broadcast,
        quoted,
        media_kind: msg.media_kind.map(|k| k.as_str().to_owned()),
        mime_type: msg.mime_type.clone(),
        filename: msg.filename.clone(),
        file_size: msg.file_size,
        extra_media: extra_items,
        reactions,
        read_status: msg.read_status.as_str().to_owned(),
        deleted: msg.deleted,
    }
}

fn resolve_parent<'a>(
    id: &str,
    by_exact: &HashMap<&str, &'a Message>,
    by_stripped: &HashMap<&str, &'a Message>,
) -> Option<&'a Message> {
    if let Some(found) = by_exact.get(id) {
        return Some(*found);
    }
    let bare = strip_msg_account_prefix(id);
    if let Some(found) = by_exact.get(bare) {
        return Some(*found);
    }
    by_stripped.get(bare).copied()
}

fn build_quoted(
    reply_id: Option<&str>,
    parent: Option<&Message>,
    inline_quote: Option<String>,
) -> Option<FfiQuotedReply> {
    if reply_id.is_none() && inline_quote.is_none() {
        return None;
    }
    let sender = parent.map(|p| p.sender_name.trim().to_owned());
    let sender_name = sender.filter(|s| !s.is_empty() && s != "message");
    let inline = inline_quote.map(|s| s.trim().to_owned());
    let inline = inline.filter(|s| !s.is_empty());
    let parent_text = parent.map(parent_snippet).filter(|s| !s.is_empty());
    let fallback = || "Original message".to_owned();
    let snippet = inline.or(parent_text).unwrap_or_else(fallback);
    let parent_id = parent.map(|p| p.msg_id.clone());
    let target_id = parent_id.or_else(|| reply_id.map(str::to_owned));
    let target_id = target_id.unwrap_or_default();
    Some(FfiQuotedReply {
        msg_id: target_id,
        sender_name,
        snippet: truncate_quote(&snippet),
    })
}

pub fn reaction_wire_args(provider: Provider, emoji: &str, remove: bool) -> (String, bool) {
    if provider == Provider::Slack {
        (emoji.to_owned(), remove)
    } else if remove {
        (String::new(), false)
    } else {
        (emoji.to_owned(), false)
    }
}

pub fn apply_local_reaction(
    reactions: &mut Vec<Reaction>,
    provider: Provider,
    emoji: &str,
    remove: bool,
) {
    if provider == Provider::Slack {
        apply_slack_reaction(reactions, emoji, remove);
    } else {
        apply_single_reaction(reactions, emoji, remove);
    }
}

fn apply_slack_reaction(reactions: &mut Vec<Reaction>, emoji: &str, remove: bool) {
    if remove {
        if let Some(pos) = reactions.iter().position(|r| r.emoji == emoji) {
            reactions[pos].from_me = false;
            if reactions[pos].count <= 1 {
                reactions.remove(pos);
            } else {
                reactions[pos].count -= 1;
            }
        }
        return;
    }
    if emoji.is_empty() {
        return;
    }
    if let Some(existing) = reactions.iter_mut().find(|r| r.emoji == emoji) {
        if !existing.from_me {
            existing.count = existing.count.saturating_add(1);
            existing.from_me = true;
        }
        return;
    }
    reactions.push(Reaction {
        emoji: emoji.to_owned(),
        count: 1,
        from_me: true,
    });
}

fn apply_single_reaction(reactions: &mut Vec<Reaction>, emoji: &str, remove: bool) {
    let mut idx = 0;
    while idx < reactions.len() {
        if reactions[idx].from_me {
            reactions[idx].from_me = false;
            if reactions[idx].count <= 1 {
                reactions.remove(idx);
                continue;
            }
            reactions[idx].count -= 1;
        }
        idx += 1;
    }
    if remove || emoji.is_empty() {
        return;
    }
    if let Some(existing) = reactions.iter_mut().find(|r| r.emoji == emoji) {
        existing.count = existing.count.saturating_add(1);
        existing.from_me = true;
        return;
    }
    reactions.push(Reaction {
        emoji: emoji.to_owned(),
        count: 1,
        from_me: true,
    });
}

pub fn format_utc_iso(unix_secs: i64) -> String {
    let secs = unix_secs.max(0);
    let days = secs / 86_400;
    let rem = secs % 86_400;
    let hour = rem / 3_600;
    let minute = (rem % 3_600) / 60;
    let second = rem % 60;
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = y + i64::from(month <= 2);
    format!("{year:04}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}Z")
}
