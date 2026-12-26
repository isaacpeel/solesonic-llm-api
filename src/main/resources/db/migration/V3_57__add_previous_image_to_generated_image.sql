-- The earlier image of the same chat this one was made from, when the user asked for a change to it. Null for an
-- image made from words or attachments alone. Not a foreign key: deleting the earlier image keeps this one.
alter table public.generated_image
    add column previous_image_id uuid;
