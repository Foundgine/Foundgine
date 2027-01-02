-- Match the shared C# Advanced contract: HasIndex(Warehouse.BusinessUnitId) and HasIndex(Product.Category).
-- Names follow the Foundgine default ix_<table>_<columns> convention. V1/V2 stay immutable.
CREATE INDEX IF NOT EXISTS ix_warehouses_business_unit_id ON warehouses(business_unit_id);
CREATE INDEX IF NOT EXISTS ix_products_category ON products(category);
