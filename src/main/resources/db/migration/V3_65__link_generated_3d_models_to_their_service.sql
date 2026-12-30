-- solesonic-3d-generation now keeps the 3D models: their state, files, names and owners. What stays here is which message of which chat a
-- model belongs to, under the id the service knows it by. New rows leave the other columns empty; they are dropped once the models
-- that were kept here have been copied to the service.
alter table public.generated_3d_model
    alter column kind drop not null,
    alter column prompt drop not null,
    alter column provider_model_id drop not null,
    alter column status drop not null,
    alter column progress drop not null;
