-- An agent on a column may have a second column to work in: it takes an issue there as it
-- starts on it, so the board shows what is being worked on and not only what is waiting.
-- Both columns are the agent's own: a comment or a card arriving in either wakes it.
alter table agent add column working_column text;
