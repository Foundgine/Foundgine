-- One local PostgreSQL server hosting the five service databases of the Customer360 federation.
-- Each service still owns its own database (services.yaml: no shared persistence asset); the schemas and tables are created
-- by the generated migrations (codegen/output/<set>/sync/db/<service>/), not here.
CREATE DATABASE crm;
CREATE DATABASE finance;
CREATE DATABASE commerce;
CREATE DATABASE support;
CREATE DATABASE customer_health;
