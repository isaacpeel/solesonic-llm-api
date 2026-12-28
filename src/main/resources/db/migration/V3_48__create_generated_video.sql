-- Videos made through solesonic-video-generation (LiteLLM model solesonic-video). Rendering takes minutes, so a row
-- is written when the job is accepted and polled until it ends; the finished MP4 is downloaded once to local disk
-- (solesonic.llm.video.storage-directory), never stored in the database. Chat binding works as for generated_image:
-- a row made mid-turn has chat_id set and chat_message_id null until the assistant message is written.
create table public.generated_video
(
    id                      uuid                        not null primary key,
    user_id                 uuid                        not null,
    chat_id                 uuid,
    chat_message_id         uuid,
    prompt                  text                        not null,
    revised_prompt          text,
    model                   varchar(255)                not null,
    -- LiteLLM's video id (it wraps the service's own id); what status and content are fetched with.
    provider_video_id       varchar(1024)               not null,
    status                  varchar(16)                 not null
        constraint generated_video_status_valid check (status in ('queued', 'in_progress', 'completed', 'failed')),
    progress                integer                     not null default 0,
    error_code              varchar(64),
    seconds                 integer                     not null,
    size                    varchar(32)                 not null,
    reference_attachment_id uuid,
    reference_image_id      uuid,
    content_type            varchar(64),
    file_size_bytes         bigint,
    sha256                  varchar(64),
    created                 timestamp(6) with time zone not null,
    completed               timestamp(6) with time zone
);

create index generated_video_user_id_idx on public.generated_video (user_id, created desc);
create index generated_video_chat_id_idx on public.generated_video (chat_id);
-- The poller's work list.
create index generated_video_pending_idx on public.generated_video (created)
    where status in ('queued', 'in_progress');

alter table public.generated_video owner to "${DB_OWNER}";
