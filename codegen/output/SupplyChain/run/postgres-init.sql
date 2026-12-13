-- One local PostgreSQL server for the 4 service databases of SupplyChain. Each service owns its own database;
-- schemas and tables come from the generated migrations (../sync/db/<service>/), applied by the services at start-up.
CREATE DATABASE procurement;
CREATE DATABASE logistics;
CREATE DATABASE compliance;
CREATE DATABASE supplier_health;
