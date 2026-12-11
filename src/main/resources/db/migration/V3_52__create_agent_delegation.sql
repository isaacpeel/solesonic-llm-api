-- Agentic identity, Phase 5: a user's standing consent for an A2A agent to act for them when they are not
-- signed in (the jobs agent's background alerts through POST /agent-updates). Keycloak won't issue offline
-- tokens by token exchange, so the grant lives here: the agent authenticates as its own Keycloak client, and
-- llm-api accepts the delivery only while an unrevoked row for (user, agent) exists. Revoking keeps the row
-- (revoked set) as a record; granting again adds a new one. No foreign keys, consistent with the schema.
create table public.agent_delegation
(
    id        uuid                        not null primary key,
    user_id   uuid                        not null,
    agent     varchar(64)                 not null,
    created   timestamp(6) with time zone not null,
    last_used timestamp(6) with time zone,
    revoked   timestamp(6) with time zone
);

create unique index agent_delegation_active_unique on public.agent_delegation (user_id, agent) where revoked is null;
create index agent_delegation_user_idx on public.agent_delegation (user_id);

alter table public.agent_delegation owner to "${DB_OWNER}";
