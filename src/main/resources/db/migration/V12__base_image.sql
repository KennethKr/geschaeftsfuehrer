-- A repo names the image its runs are built on, not a finished image: the agent's own tools go on
-- top. Null means the default base. A suggestion is what the repo's files point to, and the
-- file that gave it away; it is only ever a suggestion.
alter table repo rename column image to base_image;
alter table repo add column suggested_image text;
alter table repo add column suggested_by text;
