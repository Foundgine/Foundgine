-- Align the physical inventory source name with the shared Advanced Supply Chain YAML contract.
-- Keep V1 immutable: existing installations apply this migration after their original inventory_lots schema.
ALTER TABLE inventory_lots RENAME TO inventory;
ALTER INDEX ix_inventory_lots_product_warehouse RENAME TO ix_inventory_product_warehouse;
