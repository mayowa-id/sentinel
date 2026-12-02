const { join } = require('node:path');
const { Migrator } = require('@mikro-orm/migrations');
const { MikroORM } = require('@mikro-orm/postgresql');

async function main() {
  const action = process.argv[2];
  if (action !== 'up' && action !== 'down') {
    throw new Error('Choose the up or down migration command.');
  }
  const clientUrl = process.env.SENTINEL_DATABASE_URL;
  if (!clientUrl) {
    throw new Error('SENTINEL_DATABASE_URL is required.');
  }

  const orm = await MikroORM.init({
    clientUrl,
    discovery: { warnWhenNoEntities: false },
    extensions: [Migrator],
    migrations: { path: join(__dirname, 'sql'), glob: '*.cjs', snapshot: false },
  });
  try {
    const migrator = orm.getMigrator();
    const changes = action === 'up' ? await migrator.up() : await migrator.down();
    console.log(`Applied ${changes.length} migration change(s).`);
  } finally {
    await orm.close(true);
  }
}

main().catch((error) => {
  if (!process.env.SENTINEL_DATABASE_URL || !['up', 'down'].includes(process.argv[2])) {
    console.error(error.message);
  } else {
    console.error('Migration failed. Check database connectivity and migration SQL.');
  }
  process.exitCode = 1;
});
