-- Each user's GitHub connection. The token holds the access and refresh tokens as JSON, encrypted with the same
-- BytesEncryptor as the stored Atlassian and Google tokens. It has its own table, not a column in user_preferences,
-- because a GitHub refresh token works once: the row is locked while it is used, and saving a preference must never
-- write a used one back.
create table public.github_connection
(
    user_id      uuid                        not null primary key,
    token        bytea                       not null,
    github_login varchar(100)                not null,
    created      timestamp(6) with time zone not null,
    updated      timestamp(6) with time zone not null
);

alter table public.github_connection owner to "${DB_OWNER}";
