create table user_account (
    id uuid primary key,
    github_user_id bigint unique
);

create table organization (
    id uuid primary key,
    name text not null
);

create table membership (
    organization_id uuid not null references organization (id),
    user_id uuid not null references user_account (id),
    role text not null check (role in ('owner', 'maintainer', 'viewer')),
    primary key (organization_id, user_id)
);

create table github_installation (
    id uuid primary key,
    organization_id uuid not null references organization (id),
    github_installation_id bigint unique,
    unique (organization_id, id)
);

create table repository (
    id uuid primary key,
    organization_id uuid not null,
    installation_id uuid not null,
    github_repository_id bigint,
    unique (installation_id, github_repository_id),
    foreign key (organization_id, installation_id)
        references github_installation (organization_id, id)
);
