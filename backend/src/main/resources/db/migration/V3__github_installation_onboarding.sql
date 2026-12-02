alter table organization add column github_account_id bigint unique;
alter table repository add column github_full_name text;
alter table repository add column github_private boolean;
alter table repository add column github_accessible boolean not null default true;
