-- An agent on a column normally waits until an issue has been quiet for a while before it starts.
-- An eager one starts on the look that sees the move or the comment: for a skill that talks with
-- a person, such as one that asks a question at a time. Its project's board is looked at more often.
alter table agent add column eager integer not null default 0 check (eager in (0, 1));
