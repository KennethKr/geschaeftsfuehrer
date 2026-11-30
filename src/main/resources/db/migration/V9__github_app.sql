-- A private GitHub App belonging to one organisation: Shiftlead's bot identity there.
-- Its private key is in the keychain, never here.
create table github_app (
    id              integer primary key autoincrement,
    owner           text not null unique collate nocase,
    app_id          integer not null,
    slug            text not null,
    html_url        text not null,
    bot_id          integer,
    installation_id integer
) strict;

-- Which identity a project acts with on GitHub: the personal token, or its organisation's app.
alter table project add column identity text not null default 'token' check (identity in ('token', 'app'));

-- Who the run acted as on GitHub.
alter table run add column acted_as text;
