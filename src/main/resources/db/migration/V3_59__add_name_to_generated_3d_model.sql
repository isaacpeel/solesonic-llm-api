-- User-supplied display name, distinct from the prompt, as generated_video.name. Null until renamed.
alter table public.generated_3d_model
    add column name varchar(255);

-- The gallery listings: one user's models, and every user's for the admin section.
create index generated_3d_model_user_id_idx on public.generated_3d_model (user_id, created desc);
create index generated_3d_model_created_idx on public.generated_3d_model (created desc);
