-- {"id": 5, "name": "solesonic-llm-ui", "run": null, "message": null, "pipelineRunId": null}: the deploy approved to follow
-- this one; null when there is none.
alter table public.pipeline_run
    add column next jsonb;
