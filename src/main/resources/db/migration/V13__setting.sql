-- What a person has changed about the whole of Geschäftsführer, such as how many runs may go at
-- once. A setting that is not here has its default, from application.properties.
create table setting (
    name  text primary key,
    value text not null
) strict, without rowid;
