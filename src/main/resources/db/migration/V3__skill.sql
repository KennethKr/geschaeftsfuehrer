-- Skills belong to Shiftlead, not to a repo or the host. Each is one SKILL.md:
-- name and description become its header, instructions its body.
create table skill (
    id           integer primary key,
    name         text not null unique,
    description  text not null,
    instructions text not null,
    created_at   text not null default (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
) strict;
