-- What each memory is about, as dotted paths the memory model chooses (tv.favorites), so memories can be
-- browsed by group. The kind is not part of the path: it can be edited and decides behaviour, so storing
-- it twice would let the two disagree. A path and everything under it is a group, found by prefix, which
-- is what text_pattern_ops is for.
create table public.user_memory_category
(
    memory_id uuid         not null,
    user_id   uuid         not null,
    path      varchar(128) not null,
    primary key (memory_id, path),
    constraint user_memory_category_memory_fkey
        foreign key (memory_id, user_id) references public.user_memory (id, user_id) on delete cascade
);

create index user_memory_category_path_idx on public.user_memory_category (path text_pattern_ops);

-- Only the categories an administrator added. They are listed even while unused, and offered to the
-- model for every user; a path the model made is offered only to the user whose memory it is on.
create table public.memory_category
(
    path    varchar(128)                not null primary key,
    created timestamp(6) with time zone not null
);

-- category_hash is md5 of the content that was categorised, so an edited memory is found again without
-- anything having to clear it. category_attempts counts failures on the content whose md5 is
-- category_attempt_hash, so failures on older text do not count against newer text.
alter table public.user_memory
    add column category_hash         varchar(32),
    add column category_attempts     int not null default 0,
    add column category_attempt_hash varchar(32);

alter table public.user_memory_category owner to "${DB_OWNER}";
alter table public.memory_category owner to "${DB_OWNER}";
