use crate::FfiSyncBatch;
use postbox_hub::{HubClient, HubError, SseEvent, SseParser};
use std::time::Duration;
use tokio::time::{Instant, timeout_at};

const RESET_KIND: &str = "reset";

const BURST_GAP: Duration = Duration::from_millis(250);

#[derive(Debug, Default)]
pub struct Polled {
    pub events: Vec<SseEvent>,
    pub last_event_id: Option<String>,
}

pub async fn read_events(
    client: &HubClient,
    cursor: Option<&str>,
    window: Duration,
) -> Result<Polled, HubError> {
    let mut stream = client.connect_events(cursor).await?;
    let mut parser = SseParser::new();
    let mut events = Vec::new();
    let mut deadline = Instant::now() + window;
    while let Ok(Some(chunk)) = timeout_at(deadline, stream.next_chunk()).await {
        match chunk.and_then(|bytes| parser.push_bytes(&bytes)) {
            Ok(batch) => events.extend(batch),
            Err(err) if events.is_empty() => return Err(err),
            Err(_) => break,
        }
        if !events.is_empty() {
            deadline = deadline.min(Instant::now() + BURST_GAP);
        }
    }
    let last_event_id = parser.last_event_id().map(str::to_owned);
    Ok(Polled {
        events,
        last_event_id,
    })
}

pub fn into_batch(cursor: Option<String>, polled: Polled) -> FfiSyncBatch {
    let reset_required = polled.events.iter().any(is_reset);
    let next_last_event_id = if reset_required {
        polled.last_event_id.or(cursor)
    } else {
        advance(cursor, polled.last_event_id)
    };
    let mut changed_chat_ids: Vec<String> = Vec::new();
    for event in &polled.events {
        let fresh = !changed_chat_ids.contains(&event.chat);
        if fresh && !is_reset(event) && !event.chat.is_empty() {
            changed_chat_ids.push(event.chat.clone());
        }
    }
    let event_count = u32::try_from(polled.events.len()).unwrap_or(u32::MAX);
    FfiSyncBatch {
        next_last_event_id,
        reset_required,
        event_count,
        changed_chat_ids,
    }
}

fn is_reset(event: &SseEvent) -> bool {
    event.kind == RESET_KIND
}

fn advance(cursor: Option<String>, seen: Option<String>) -> Option<String> {
    match (cursor, seen) {
        (Some(old), Some(new)) if event_number(&new) < event_number(&old) => Some(old),
        (old, new) => new.or(old),
    }
}

fn event_number(id: &str) -> u128 {
    id.parse().unwrap_or(0)
}
