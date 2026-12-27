-- Printable 3D models made through solesonic-3d-generation. A row is written when the job is accepted and polled until it
-- ends; the finished files are downloaded once to local disk (solesonic.llm.model3d.storage-directory), never stored in the
-- database. Chat binding works as for generated_video: chat_message_id is null until the assistant message is written.
create table public.generated_3d_model
(
    id                      uuid                        not null primary key,
    user_id                 uuid                        not null,
    chat_id                 uuid,
    chat_message_id         uuid,
    kind                    varchar(16)                 not null
        constraint generated_3d_model_kind_valid check (kind in ('SCULPT', 'PART')),
    prompt                  text                        not null,
    -- The 3D service's own id for the job.
    provider_model_id       uuid                        not null,
    status                  varchar(16)                 not null
        constraint generated_3d_model_status_valid check (status in ('QUEUED', 'IN_PROGRESS', 'COMPLETED', 'FAILED')),
    progress                integer                     not null default 0,
    error_code              varchar(64),
    -- Measured size along X, Y and Z; null until completed.
    width_mm                double precision,
    depth_mm                double precision,
    height_mm               double precision,
    reference_attachment_id uuid,
    created                 timestamp(6) with time zone not null,
    completed               timestamp(6) with time zone
);

create index generated_3d_model_chat_id_idx on public.generated_3d_model (chat_id);
-- The poller's work list, and the count of a user's running jobs.
create index generated_3d_model_pending_idx on public.generated_3d_model (created)
    where status in ('QUEUED', 'IN_PROGRESS');

alter table public.generated_3d_model owner to "${DB_OWNER}";
