-- An agent on a column can remember its conversation on each issue: the next run on the issue
-- continues the Claude session of the last one, and is told only what is new.
alter table agent add column remembers integer not null default 0 check (remembers in (0, 1));

-- One conversation: an agent's on an issue. Its files live under data/sessions/<id>; the row holds
-- what is needed to continue it. A conversation ends when the issue leaves the agent's column.
create table session (
    id            integer primary key autoincrement,
    repo_id       integer not null references repo (id) on delete cascade,
    issue_number  integer not null,
    agent_id      integer not null references agent (id) on delete cascade,
    -- The Claude CLI's name for the session; null until a run has said it.
    session_id    text,
    -- When the newest comment the agent has been shown was written.
    read_to       text,
    -- A fingerprint of the issue's title and body as the agent last read them.
    issue_text    text,
    last_run_id   integer,
    used_at       text not null,
    unique (repo_id, issue_number, agent_id)
) strict;

-- Whether a run started a conversation or continued one, in words; null for an agent that does not remember.
alter table run add column memory text;
