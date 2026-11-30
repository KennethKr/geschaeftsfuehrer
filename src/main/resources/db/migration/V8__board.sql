-- What Shiftlead last saw on each project's board: every issue and the column it was in.
-- The board has no "changed since", so a move is noticed by comparing with this.
create table board_item (
    project_id   integer not null references project (id),
    item_id      text not null,
    repo_id      integer not null references repo (id),
    issue_number integer not null,
    column_name  text,
    primary key (project_id, item_id)
) strict, without rowid;

-- Null until the board has been looked at once. That first look only takes note.
alter table project add column board_seen_at text;

-- How far the repo's comments have been read.
alter table repo add column comments_seen_to text;

-- The trail: everything noticed that an agent might care about, and what was done about it.
-- Each thing is recorded once, by where it came from, never by when.
create table event (
    id           integer primary key autoincrement,
    project_id   integer not null references project (id),
    repo_id      integer not null references repo (id),
    issue_number integer not null,
    kind         text not null check (kind in ('entered', 'commented', 'moved', 'all')),
    source       text not null,
    what         text not null,
    happened_at  text not null,
    outcome      text not null,
    seen_at      text not null default (strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    unique (project_id, kind, source)
) strict;

-- An agent that has been woken for an issue and has not started yet. One per issue, so
-- several things in a row lead to one run, and something arriving during a run to one more.
create table issue_wake (
    repo_id      integer not null references repo (id),
    issue_number integer not null,
    agent_id     integer not null references agent (id) on delete cascade,
    event_id     integer not null references event (id),
    not_before   text not null,
    primary key (repo_id, issue_number)
) strict, without rowid;

-- How many times agents have moved an issue since a person last touched it.
create table issue_hops (
    repo_id      integer not null references repo (id),
    issue_number integer not null,
    hops         integer not null,
    primary key (repo_id, issue_number)
) strict, without rowid;

-- "If the agent's run ends with this status, move the issue to that column."
create table agent_rule (
    agent_id    integer not null references agent (id) on delete cascade,
    status      text not null,
    column_name text not null,
    primary key (agent_id, status)
) strict;

-- A column is a state, and a state has one agent.
create unique index agent_one_per_column on agent (project_id, board_column) where kind = 'state';
