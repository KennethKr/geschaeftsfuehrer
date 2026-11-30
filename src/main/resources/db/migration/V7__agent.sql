-- The Projects board whose columns are the project's issue states.
alter table project add column board_url text;

-- A skill put to work in a project. Either on a schedule, as a job on one repo and branch,
-- or on the issues in a board column. An agent that keeps failing switches itself off.
create table agent (
    id              integer primary key autoincrement,
    project_id      integer not null references project (id),
    name            text not null,
    skill_id        integer not null references skill (id),
    instructions    text not null default '',
    model           text,
    kind            text not null check (kind in ('schedule', 'state')),
    repo_id         integer references repo (id),
    branch          text,
    cron            text,
    board_column    text,
    enabled         integer not null default 1 check (enabled in (0, 1)),
    failures        integer not null default 0,
    disabled_reason text,
    -- The latest scheduled moment already dealt with, so a moment is neither run twice nor forgotten.
    last_due_at     text not null,
    unique (project_id, name),
    check ((kind = 'schedule') = (repo_id is not null and cron is not null)),
    check ((kind = 'state') = (board_column is not null))
) strict;

-- Which agent started a run. The name is kept so the record survives the agent being deleted.
alter table run add column agent_id integer references agent (id) on delete set null;
alter table run add column agent_name text;
