db.getSiblingDB('policies').createUser({
  user: 'policy_service', pwd: process.env.POLICY_DB_PASSWORD,
  roles: [{ role: 'readWrite', db: 'policies' }]
});
