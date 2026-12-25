// Generate DIFFERENT credentials per role and backend for this local Compose project.
const { randomBytes } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const file = path.join(__dirname, '..', '.env');
const keys = [
  'MYSQL_ROOT_PASSWORD', 'REGISTRATION_DB_PASSWORD', 'SITUATIONS_DB_PASSWORD', 'DELIVERY_DB_PASSWORD',
  'MONGO_ROOT_PASSWORD', 'POLICY_DB_PASSWORD', 'REDIS_PASSWORD',
  'OPERATOR_TOKEN', 'ADMIN_TOKEN', 'MERIDIAN_TOKEN', 'APEX_TOKEN', 'CREST_TOKEN', 'ATLAS_TOKEN', 'HARBOR_TOKEN'
];
if (fs.existsSync(file)) {
  console.log('Keeping existing .env credentials.');
} else {
  fs.writeFileSync(file, keys.map(k => k + '=' + randomBytes(32).toString('hex')).join('\n') + '\n',
    { flag: 'wx', mode: 0o600 });
  console.log('Created .env. Use the OPERATOR_TOKEN value to view the dashboard. Keep .env private.');
}
