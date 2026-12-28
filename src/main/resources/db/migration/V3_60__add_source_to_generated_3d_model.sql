-- What a 3D model is a change of: an earlier model, or a model file the user uploaded. Both null for a new model. Not foreign
-- keys: deleting the source keeps this one.
alter table public.generated_3d_model
    add column previous_model_id uuid,
    add column source_attachment_id uuid;
