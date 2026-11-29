create table project (
    id         integer primary key,
    name       text not null unique,
    created_at text not null default (strftime('%Y-%m-%dT%H:%M:%fZ', 'now'))
) strict;
