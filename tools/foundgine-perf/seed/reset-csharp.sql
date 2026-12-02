-- Benchmark data for the C# group. Applied by the HARNESS (psql) after each arm's own migrations, identically for both arms,
-- so no arm's data depends on another arm's tooling. Never touches the migration history tables.
--
-- Random but reproducible (setseed): every entity has at least 1000 rows and the relationship fan-out is random per
-- parent: 1 to 4 inventory positions per product, 1 to 5 lines per order, 0 to 2 shipments per order, and orders spread
-- over all customers (some customers have none). What the scenarios rely on is fixed on purpose:
--   customers 1 (alice), 2 (bob), 3 (cara) exist; orders 1..100 alternate alice/bob, so `salesOrder(first: 50)` is a full page
--   for either of them; products 1 and 2 exist (the create-order scenario orders them); product ids 1..99 are all present.
-- To change the data shape, change the setseed value below (the same value always gives the same data).
SELECT setseed(0.20261202);
TRUNCATE shipments, order_items, orders, inventory, products, carriers, warehouses, categories, suppliers, customers RESTART IDENTITY CASCADE;

INSERT INTO customers (customer_id, first_name, last_name, email) OVERRIDING SYSTEM VALUE VALUES
  (1,'Alice','Anders','alice@example.com'),(2,'Bob','Brandt','bob@example.com'),(3,'Cara','Cole','cara@example.com');
INSERT INTO customers (customer_id, first_name, last_name, email) OVERRIDING SYSTEM VALUE
  SELECT n, (ARRAY['Dana','Eli','Fay','Gus','Hana','Ivo','Jun','Kai','Lena','Milo'])[1 + n % 10],
            (ARRAY['Archer','Bishop','Cruz','Dunn','Evans','Frost','Gray','Hale'])[1 + (n / 10) % 8], 'customer' || n || '@example.com'
  FROM generate_series(4, 1500) n;

INSERT INTO suppliers (supplier_id, supplier_name, email) OVERRIDING SYSTEM VALUE
  SELECT n, 'Supplier ' || n, 'sales' || n || '@supplier.example' FROM generate_series(1, 1000) n;
INSERT INTO categories (category_id, category_name) OVERRIDING SYSTEM VALUE
  SELECT n, 'Category ' || n FROM generate_series(1, 1000) n;
INSERT INTO warehouses (warehouse_id, warehouse_name, location) OVERRIDING SYSTEM VALUE
  SELECT n, 'Warehouse ' || n, 'Location ' || n FROM generate_series(1, 1000) n;
INSERT INTO carriers (carrier_id, carrier_name) OVERRIDING SYSTEM VALUE
  SELECT n, 'Carrier ' || n FROM generate_series(1, 1000) n;

INSERT INTO products (product_id, product_name, sku, unit_price, supplier_id, category_id) OVERRIDING SYSTEM VALUE
  SELECT n, 'Product ' || n, 'SKU-' || (100 * n), round((1 + random() * 499)::numeric, 2),
         1 + floor(random() * 1000)::int, 1 + floor(random() * 1000)::int
  FROM generate_series(1, 1500) n;

-- 1 to 4 inventory positions per product; the warehouse is spread by a stride coprime with 1000, so
-- (warehouse, product) stays unique.
INSERT INTO inventory (inventory_id, warehouse_id, product_id, quantity_on_hand, reorder_level) OVERRIDING SYSTEM VALUE
  SELECT row_number() OVER (ORDER BY p, k), 1 + (p * 7 + k * 131) % 1000, p, floor(random() * 500)::int, 20
  FROM (SELECT p, 1 + floor(random() * 4)::int AS cnt FROM generate_series(1, 1500) p) x, LATERAL generate_series(0, x.cnt - 1) k;

-- 3000 orders: the first 100 alternate alice/bob, the rest land on any customer.
INSERT INTO orders (order_id, customer_id, status, total_amount) OVERRIDING SYSTEM VALUE
  SELECT n, CASE WHEN n <= 100 THEN 1 + n % 2 ELSE 1 + floor(random() * 1500)::int END,
         (ARRAY['Pending','Shipped','Delivered','Cancelled'])[1 + floor(random() * 4)::int], 0
  FROM generate_series(1, 3000) n;

-- 1 to 5 lines per order on random products.
INSERT INTO order_items (order_item_id, order_id, product_id, quantity, unit_price) OVERRIDING SYSTEM VALUE
  SELECT row_number() OVER (ORDER BY o, l), o, 1 + floor(random() * 1500)::int, 1 + floor(random() * 10)::int,
         round((1 + random() * 499)::numeric, 2)
  FROM (SELECT o, 1 + floor(random() * 5)::int AS cnt FROM generate_series(1, 3000) o) x, LATERAL generate_series(1, x.cnt) l;
UPDATE orders o SET total_amount = t.total FROM (SELECT order_id, sum(quantity * unit_price) AS total FROM order_items GROUP BY order_id) t WHERE t.order_id = o.order_id;

-- 0 to 2 shipments per order.
INSERT INTO shipments (shipment_id, order_id, carrier_id, warehouse_id, tracking_number, shipping_status) OVERRIDING SYSTEM VALUE
  SELECT row_number() OVER (ORDER BY o, s), o, 1 + floor(random() * 1000)::int, 1 + floor(random() * 1000)::int,
         'TRK-' || lpad((row_number() OVER (ORDER BY o, s))::text, 7, '0'),
         (ARRAY['In Transit','Out for Delivery','Delivered','Delayed'])[1 + floor(random() * 4)::int]
  FROM (SELECT o, floor(random() * 3)::int AS cnt FROM generate_series(1, 3000) o) x, LATERAL generate_series(1, x.cnt) s;

-- New rows (the create-order and update scenarios) must get ids above everything seeded.
SELECT setval(pg_get_serial_sequence('customers','customer_id'), (SELECT max(customer_id) + 1000 FROM customers), false);
SELECT setval(pg_get_serial_sequence('suppliers','supplier_id'), (SELECT max(supplier_id) + 1000 FROM suppliers), false);
SELECT setval(pg_get_serial_sequence('categories','category_id'), (SELECT max(category_id) + 1000 FROM categories), false);
SELECT setval(pg_get_serial_sequence('products','product_id'), (SELECT max(product_id) + 1000 FROM products), false);
SELECT setval(pg_get_serial_sequence('warehouses','warehouse_id'), (SELECT max(warehouse_id) + 1000 FROM warehouses), false);
SELECT setval(pg_get_serial_sequence('carriers','carrier_id'), (SELECT max(carrier_id) + 1000 FROM carriers), false);
SELECT setval(pg_get_serial_sequence('inventory','inventory_id'), (SELECT max(inventory_id) + 1000 FROM inventory), false);
SELECT setval(pg_get_serial_sequence('orders','order_id'), (SELECT max(order_id) + 1000 FROM orders), false);
SELECT setval(pg_get_serial_sequence('order_items','order_item_id'), (SELECT max(order_item_id) + 1000 FROM order_items), false);
SELECT setval(pg_get_serial_sequence('shipments','shipment_id'), (SELECT max(shipment_id) + 1000 FROM shipments), false);
