-- The model a skill's runs use; null leaves the choice to the Claude CLI.
alter table skill add column model text;

-- The model a run was started with: the skill's, or one chosen for that run. Null means the CLI's default.
alter table run add column model text;
