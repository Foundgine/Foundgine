-- Physical schema for the YAML-driven Advanced Supply Chain sample.
-- Generated from definitions/supply-chain/yaml-only/models/*.yaml (propertyMappings, key, nullable); keep the two in step.
-- Not the same schema as the Java Advanced sample's Flyway V1 (its suppliers/purchase_orders tables belong to the
-- ambiguity demo and use different columns). Use a separate database or schema for this sample.
-- product_components has no primary key: the YAML key (parent_product_id) identifies the semantic entity, but a parent
-- has many component rows, so it is indexed instead of constrained.

CREATE TABLE IF NOT EXISTS business_units (
  id INT NOT NULL,
  company_id INT NOT NULL,
  name TEXT NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS companies (
  id INT NOT NULL,
  name TEXT NOT NULL,
  tenant_id TEXT NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS compliance_incidents (
  id INT NOT NULL,
  supplier_id INT NOT NULL,
  severity TEXT NOT NULL,
  occurred_on DATE NOT NULL,
  description TEXT NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS customer_order_lines (
  id INT NOT NULL,
  customer_order_id INT NOT NULL,
  product_id INT NOT NULL,
  quantity NUMERIC(18,4) NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS customer_orders (
  id INT NOT NULL,
  business_unit_id INT NOT NULL,
  placed_on DATE NOT NULL,
  status TEXT NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS inventory (
  lot_id INT NOT NULL,
  warehouse_id INT NOT NULL,
  product_id INT NOT NULL,
  on_hand NUMERIC(18,4) NOT NULL,
  reserved NUMERIC(18,4) NOT NULL,
  quarantined NUMERIC(18,4) NOT NULL,
  received_on DATE NOT NULL,
  PRIMARY KEY (lot_id)
);
CREATE TABLE IF NOT EXISTS inventory_movements (
  id INT NOT NULL,
  lot_id INT NOT NULL,
  quantity NUMERIC(18,4) NOT NULL,
  reason TEXT NOT NULL,
  occurred_at TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS product_components (
  parent_product_id INT NOT NULL,
  component_product_id INT NOT NULL,
  quantity_per_parent NUMERIC(18,4) NOT NULL,
  effective_from DATE NULL,
  effective_to DATE NULL,
  revision TEXT NOT NULL,
  is_phantom BOOLEAN NOT NULL,
  yield_loss_percent NUMERIC(18,4) NOT NULL,
  scrap_factor NUMERIC(18,4) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_product_components_parent ON product_components(parent_product_id);
CREATE INDEX IF NOT EXISTS ix_product_components_component ON product_components(component_product_id);
CREATE TABLE IF NOT EXISTS products (
  product_id INT NOT NULL,
  sku TEXT NOT NULL,
  product_name TEXT NOT NULL,
  category TEXT NOT NULL,
  safety_stock NUMERIC(18,4) NOT NULL,
  PRIMARY KEY (product_id)
);
CREATE TABLE IF NOT EXISTS production_outputs (
  id INT NOT NULL,
  production_order_id INT NOT NULL,
  product_id INT NOT NULL,
  quantity NUMERIC(18,4) NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS purchase_order_lines (
  id INT NOT NULL,
  purchase_order_id INT NOT NULL,
  product_id INT NOT NULL,
  quantity NUMERIC(18,4) NOT NULL,
  unit_price NUMERIC(18,4) NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS purchase_orders (
  id INT NOT NULL,
  supplier_id INT NOT NULL,
  warehouse_id INT NOT NULL,
  status TEXT NOT NULL,
  ordered_on DATE NOT NULL,
  expected_arrival DATE NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS shipments (
  id INT NOT NULL,
  purchase_order_id INT NOT NULL,
  expected_arrival DATE NOT NULL,
  actual_arrival DATE NULL,
  status TEXT NOT NULL,
  quantity NUMERIC(18,4) NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS supplier_certifications (
  id INT NOT NULL,
  supplier_id INT NOT NULL,
  type TEXT NOT NULL,
  valid_from DATE NOT NULL,
  valid_to DATE NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS supplier_sites (
  id INT NOT NULL,
  supplier_id INT NOT NULL,
  country TEXT NOT NULL,
  name TEXT NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS suppliers (
  id INT NOT NULL,
  name TEXT NOT NULL,
  country TEXT NOT NULL,
  risk_score NUMERIC(18,4) NOT NULL,
  tenant_id TEXT NOT NULL,
  PRIMARY KEY (id)
);
CREATE TABLE IF NOT EXISTS warehouses (
  warehouse_id INT NOT NULL,
  business_unit_id INT NOT NULL,
  warehouse_name TEXT NOT NULL,
  tenant_id TEXT NOT NULL,
  PRIMARY KEY (warehouse_id)
);
