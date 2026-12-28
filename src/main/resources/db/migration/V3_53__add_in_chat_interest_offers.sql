-- In-chat interest offers (~/plans/solesonic-llm-api/in-chat-interest-offers): an offer is now made
-- either by background discovery from memories or during a conversation from what the user said in it.
-- No foreign key to chat or chat_message, as in V3_37: deleting a chat withdraws its offer in code.

alter table public.interest_offer add column channel varchar(16) not null default 'DISCOVERY';
alter table public.interest_offer add column chat_id uuid;
alter table public.interest_offer add column source_message_ids uuid[];

-- One offer per chat, ever, whatever became of it.
create unique index interest_offer_one_per_chat_idx on public.interest_offer (chat_id) where chat_id is not null;

alter table public.user_preferences add column interest_suggestions_in_chat boolean not null default true;
