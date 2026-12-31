-- What the turn's tools showed the user as cards, as AG-UI activity snapshots: [{"messageId": "...", "activityType": "calendar", "content": {...}}].
alter table public.chat_message
    add column activities jsonb;
