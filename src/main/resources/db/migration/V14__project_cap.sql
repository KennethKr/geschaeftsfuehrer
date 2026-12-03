-- A project may have a cap of its own on runs at once, below the overall one, so that one busy
-- project cannot take every slot. Null means it has none and only the overall cap counts.
alter table project add column runs_at_once integer check (runs_at_once is null or runs_at_once between 1 and 20);
