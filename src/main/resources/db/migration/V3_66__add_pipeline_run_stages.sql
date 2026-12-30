-- [{"name": "build", "state": "running", "done": 0, "total": 1, "startedAt": "...", "finishedAt": null}]; null for runs last
-- read before this column, and while Woodpecker hasn't created the steps yet.
alter table public.pipeline_run
    add column stages jsonb;
