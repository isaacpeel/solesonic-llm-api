-- What a user asked to happen later: a reminder, or a prompt run for them while they are away. A repeating one keeps its row; a
-- one-time one is deleted once it has run, because the chat it wrote is the record. starts_at is local time in the user's own
-- zone, so a daily action keeps its hour when the clocks change. No foreign keys, consistent with the schema.
create table public.scheduled_action
(
    id            uuid                        not null primary key,
    user_id       uuid                        not null,
    kind          varchar(32)                 not null,
    title         varchar(120)                not null,
    instructions  varchar(4000)               not null,
    starts_at     timestamp(6)                not null,
    repeats       varchar(32)                 not null,
    status        varchar(32)                 not null,
    web_allowed   boolean                     not null,
    gmail_allowed boolean                     not null,
    next_run_at   timestamp(6) with time zone not null,
    last_run_at   timestamp(6) with time zone,
    last_chat_id  uuid,
    failures      int                         not null,
    created       timestamp(6) with time zone not null,
    updated       timestamp(6) with time zone not null
);

create index scheduled_action_due_idx on public.scheduled_action (kind, next_run_at) where status = 'ACTIVE';
create index scheduled_action_user_idx on public.scheduled_action (user_id);

alter table public.scheduled_action owner to "${DB_OWNER}";

alter table public.push_preference add column scheduled_actions boolean not null default true;
