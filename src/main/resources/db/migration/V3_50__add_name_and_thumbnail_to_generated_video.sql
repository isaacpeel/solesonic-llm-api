-- User-supplied display name, distinct from the prompt, as generated_image.name. Null until renamed.
alter table public.generated_video
    add column name varchar(255);

-- MIME type of the thumbnail stored beside the clip as <id>.thumbnail. Null until the thumbnail is first
-- fetched from the video service (on first request, so videos made before thumbnails existed get one too).
alter table public.generated_video
    add column thumbnail_content_type varchar(64);

-- Supports the admin "every user's videos" listing, which has no user_id to order within.
create index generated_video_created_idx on public.generated_video (created desc);
