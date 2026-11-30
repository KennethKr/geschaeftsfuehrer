-- A run is now either on an issue or a job on a branch, so the issue columns become optional
-- and a job records the branch it ran on. SQLite cannot relax a column, hence the copy.
create table run_v5 (
    id                 integer primary key autoincrement,
    project_id         integer not null references project (id),
    repo_id            integer not null references repo (id),
    issue_number       integer,
    issue_title        text,
    issue_url          text,
    target_branch      text,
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
    finished_at        text,
    -- Exactly one of the two: an issue, or a branch to work on.
    check ((issue_number is null) <> (target_branch is null)),
    check ((issue_number is null) = (issue_title is null) and (issue_number is null) = (issue_url is null))
) strict;

insert into run_v5 (id, project_id, repo_id, issue_number, issue_title, issue_url, skill_name, skill_description,
                    skill_instructions, trigger, status, detail, result, comment_url, pull_request_url, branch,
                    started_at, finished_at)
select id, project_id, repo_id, issue_number, issue_title, issue_url, skill_name, skill_description,
       skill_instructions, trigger, status, detail, result, comment_url, pull_request_url, branch,
       started_at, finished_at
from run;

drop table run;
alter table run_v5 rename to run;

create unique index run_one_active_per_issue on run (repo_id, issue_number) where status = 'running';

-- The issues a run raised on GitHub.
create table run_filed_issue (
    run_id integer not null references run (id),
    url    text not null,
    title  text not null,
    primary key (run_id, url)
) strict, without rowid;
