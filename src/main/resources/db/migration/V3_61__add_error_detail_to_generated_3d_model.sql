-- What the 3D service said was wrong with a change that failed, shown in place of the error code's own text. Null otherwise.
alter table public.generated_3d_model
    add column error_detail text;
