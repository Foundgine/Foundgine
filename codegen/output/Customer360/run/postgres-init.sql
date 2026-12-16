-- One local PostgreSQL server for the 5 service databases of Customer360. Each service owns its own database;
-- schemas and tables come from the generated migrations (../sync/db/<service>/), applied by the services at start-up.
CREATE DATABASE crm;
CREATE DATABASE finance;
CREATE DATABASE commerce;
CREATE DATABASE support;
CREATE DATABASE customer_health;
