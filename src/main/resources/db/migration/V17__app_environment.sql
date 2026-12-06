-- An agent can be given the app's environment: a phone (and later a database) of its own for each
-- run. A run whose environment would not start failed for reasons that are not the agent's, so it
-- is not counted against the agent.
alter table agent add column app_environment integer not null default 0 check (app_environment in (0, 1));
alter table run add column environment_failed integer not null default 0 check (environment_failed in (0, 1));
