-- The LiteLLM session (the trace id of the turn that asked for the video) that the create, every status poll and the
-- download are sent under, so all of a video's spend lands in one session in LiteLLM's logs. Null for rows made
-- before it was recorded: their polls get a session of their own, as before.
alter table public.generated_video
    add column litellm_session_id varchar(128);
