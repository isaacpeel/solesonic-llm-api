-- Deploy runs (Woodpecker) shown as a progress card in a chat, one row per run and chat. The state is Woodpecker's own,
-- read through the MCP server when the card asks for it, so a row stays as last read while nobody looks. Chat binding
-- works as for generated_video: chat_message_id is null until the assistant message is written.
create table public.pipeline_run
(
    id              uuid                        not null primary key,
    user_id         uuid                        not null,
    chat_id         uuid                        not null,
    chat_message_id uuid,
    repository_id   bigint                      not null,
    name            varchar(255)                not null,
    run_number      bigint                      not null,
    state           varchar(16)                 not null,
    progress        integer                     not null default 0,
    activity        varchar(255),
    -- [{"name": "nba-agent", "state": "running"}]; null for a pipeline without agents.
    agents          jsonb,
    branch          varchar(255),
    commit_sha      varchar(64),
    url             varchar(1024),
    started         timestamp(6) with time zone,
    finished        timestamp(6) with time zone,
    created         timestamp(6) with time zone not null,
    constraint pipeline_run_once_per_chat unique (chat_id, repository_id, run_number)
);

create index pipeline_run_chat_message_id_idx on public.pipeline_run (chat_message_id);

alter table public.pipeline_run owner to "${DB_OWNER}";
