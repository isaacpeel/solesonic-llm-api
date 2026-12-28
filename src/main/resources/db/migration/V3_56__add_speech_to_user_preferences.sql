-- Reading replies aloud (IB-223). The speed is a playback rate, so the bounds match the control in the UI.
alter table public.user_preferences add column auto_speak boolean not null default false;
alter table public.user_preferences add column speech_speed double precision not null default 0.9
    constraint user_preferences_speech_speed_check check (speech_speed between 0.5 and 1.5);
