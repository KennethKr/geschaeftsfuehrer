-- Where a person keeps their own checkout of a repo on this machine, so that an issue can be
-- picked up by hand in Claude there. Null means nobody has said, and Claude asks.
alter table repo add column local_folder text;
