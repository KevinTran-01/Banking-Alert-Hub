#!/bin/bash
# MySQL sources non-executable init scripts. Keep strict mode local so the
# entrypoint can still read its own optional environment variables afterward.
(
set -eu
# These bootstrap credentials are generated as hexadecimal strings by tools/init-env.js.
for value in "$REGISTRATION_DB_PASSWORD" "$SITUATIONS_DB_PASSWORD" "$DELIVERY_DB_PASSWORD"; do
    [[ "$value" =~ ^[0-9a-f]{64}$ ]] || exit 1
done
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot <<SQL
CREATE DATABASE registration CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE situations CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE DATABASE delivery CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE USER 'registration'@'%' IDENTIFIED BY '${REGISTRATION_DB_PASSWORD}';
CREATE USER 'situations'@'%' IDENTIFIED BY '${SITUATIONS_DB_PASSWORD}';
CREATE USER 'delivery'@'%' IDENTIFIED BY '${DELIVERY_DB_PASSWORD}';
GRANT ALL ON registration.* TO 'registration'@'%';
GRANT ALL ON situations.* TO 'situations'@'%';
GRANT ALL ON delivery.* TO 'delivery'@'%';
SQL
)
