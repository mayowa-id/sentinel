const { Migration } = require('@mikro-orm/migrations');

class Migration202612020001 extends Migration {
  up() {
    this.addSql(`create table user_account (
      id uuid primary key,
      github_user_id bigint unique
    )`);
    this.addSql(`create table organization (
      id uuid primary key,
      name text not null
    )`);
    this.addSql(`create table membership (
      organization_id uuid not null references organization (id),
      user_id uuid not null references user_account (id),
      role text not null check (role in ('owner', 'maintainer', 'viewer')),
      primary key (organization_id, user_id)
    )`);
    this.addSql(`create table github_installation (
      id uuid primary key,
      organization_id uuid not null references organization (id),
      github_installation_id bigint unique,
      unique (organization_id, id)
    )`);
    this.addSql(`create table repository (
      id uuid primary key,
      organization_id uuid not null,
      installation_id uuid not null,
      github_repository_id bigint,
      unique (installation_id, github_repository_id),
      foreign key (organization_id, installation_id)
        references github_installation (organization_id, id)
    )`);
  }

  down() {
    this.addSql('drop table repository');
    this.addSql('drop table github_installation');
    this.addSql('drop table membership');
    this.addSql('drop table organization');
    this.addSql('drop table user_account');
  }
}

module.exports = { Migration202612020001 };
