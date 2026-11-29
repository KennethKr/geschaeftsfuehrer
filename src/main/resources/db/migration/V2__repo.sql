-- One row per GitHub repo, however many projects point at it: from slice 3 the
-- poll cursor and the events hang off this row. github_id never changes;
-- owner and name do when a repo is renamed or transferred.
create table repo (
    id         integer primary key,
    github_id  integer not null unique,
    owner      text not null,
    name       text not null,
    private    integer not null check (private in (0, 1)),
    created_at text not null default (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
) strict;

create table project_repo (
    project_id integer not null references project (id),
    repo_id    integer not null references repo (id),
    primary key (project_id, repo_id)
) strict, without rowid;
