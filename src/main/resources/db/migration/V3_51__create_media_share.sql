-- A generated image or video shared by its owner with exactly one other user. The share's id is what the link
-- carries; the link opens only for the recipient (and the owner), so a forwarded link is a 404 for anyone else.
-- Exactly one of the two media columns is set. Both cascade, so deleting the image or video, by any path
-- (its own delete, its chat's, its message's, an admin's), takes its shares with it.
create table public.media_share
(
    id                 uuid                        not null primary key,
    generated_image_id uuid,
    generated_video_id uuid,
    owner_user_id      uuid                        not null,
    recipient_user_id  uuid                        not null,
    created            timestamp(6) with time zone not null,
    constraint media_share_image_fkey foreign key (generated_image_id) references public.generated_image (id) on delete cascade,
    constraint media_share_video_fkey foreign key (generated_video_id) references public.generated_video (id) on delete cascade,
    constraint media_share_one_media_check check (num_nonnulls(generated_image_id, generated_video_id) = 1),
    constraint media_share_users_check check (owner_user_id <> recipient_user_id)
);

-- One share per item and recipient: sharing it again with the same person returns the same link.
create unique index media_share_image_recipient_idx on public.media_share (generated_image_id, recipient_user_id)
    where generated_image_id is not null;
create unique index media_share_video_recipient_idx on public.media_share (generated_video_id, recipient_user_id)
    where generated_video_id is not null;

alter table public.media_share owner to "${DB_OWNER}";
