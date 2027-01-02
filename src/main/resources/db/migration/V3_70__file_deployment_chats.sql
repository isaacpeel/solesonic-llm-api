-- Chats that use the deploy tools are filed under their owner's "Deployments" group (DeploymentChatService). This does the
-- same for the chats from before that. A chat that is already in a group stays there.
create temporary table deployment_chat on commit drop as
select chat.id, chat.user_id
  from public.chat
 where chat.chat_group_id is null
   and chat.user_id is not null
   and (exists (select 1 from public.pipeline_run run where run.chat_id = chat.id)
        or exists (select 1
                     from public.chat_message message
                    where message.chat_id = chat.id
                      and (message.tool_calls @> '[{"name": "woodpecker_start_pipeline"}]'
                           or message.tool_calls @> '[{"name": "woodpecker_get_pipeline_status"}]')));

insert into public.chat_group (id, user_id, name, timestamp)
select gen_random_uuid(), owner.user_id, 'Deployments', now()
  from (select distinct user_id from deployment_chat) owner
 where not exists (select 1
                     from public.chat_group
                    where chat_group.user_id = owner.user_id
                      and lower(chat_group.name) = 'deployments');

update public.chat
   set chat_group_id    = (select chat_group.id
                             from public.chat_group
                            where chat_group.user_id = chat.user_id
                              and lower(chat_group.name) = 'deployments'
                            order by chat_group.sort_order nulls last, chat_group.name, chat_group.id
                            limit 1),
       group_sort_order = null
 where chat.id in (select id from deployment_chat);
