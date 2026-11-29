-- A repo may name its own container image; null means the default Shiftlead image.
alter table repo add column image text;

-- One execution of a skill on an issue. The skill columns are a snapshot taken at start,
-- so the record stays true after the skill is edited or deleted. Ids are never reused,
-- because each run owns a directory and a branch named after its id.
create table run (
    id                 integer primary key autoincrement,
    project_id         integer not null references project (id),
    repo_id            integer not null references repo (id),
    issue_number       integer not null,
    issue_title        text not null,
    issue_url          text not null,
    skill_name         text not null,
    skill_description  text not null,
    skill_instructions text not null,
    trigger            text not null,
    status             text not null
        check (status in ('running', 'succeeded', 'failed', 'stopped', 'timed_out', 'interrupted')),
    detail             text,
    result             text,
    comment_url        text,
    pull_request_url   text,
    branch             text,
    started_at         text not null default (strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    finished_at        text
) strict;

-- At most one active run per issue, enforced where it cannot be forgotten.
create unique index run_one_active_per_issue on run (repo_id, issue_number) where status = 'running';
