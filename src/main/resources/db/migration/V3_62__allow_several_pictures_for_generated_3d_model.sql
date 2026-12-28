-- A 3D model can be made from several pictures, as an image can. Null without any.
alter table public.generated_3d_model
    add column reference_attachment_ids uuid[];

update public.generated_3d_model
set reference_attachment_ids = array[reference_attachment_id]
where reference_attachment_id is not null;

alter table public.generated_3d_model
    drop column reference_attachment_id;
