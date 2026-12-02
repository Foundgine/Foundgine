-- Shared legacy-style schema. Column names deliberately differ from the API model member names.
CREATE TABLE tbl_customer (
  cust_id    serial PRIMARY KEY,
  first_nm   varchar(100) NOT NULL,
  last_nm    varchar(100) NOT NULL,
  email_addr varchar(320) NOT NULL UNIQUE
);
CREATE TABLE tbl_product (
  prod_id    serial PRIMARY KEY,
  prod_sku   varchar(64) NOT NULL UNIQUE,
  prod_title varchar(200) NOT NULL,
  list_price numeric(12,2) NOT NULL CHECK (list_price >= 0)
);
CREATE TABLE tbl_order (
  ord_id     serial PRIMARY KEY,
  cust_id    int NOT NULL REFERENCES tbl_customer(cust_id),
  ord_status varchar(20) NOT NULL CHECK (ord_status IN ('PENDING','SHIPPED','DELIVERED')),
  ord_total  numeric(14,2) NOT NULL
);
CREATE INDEX ix_order_cust ON tbl_order(cust_id);
CREATE TABLE tbl_order_line (
  line_id    serial PRIMARY KEY,
  ord_id     int NOT NULL REFERENCES tbl_order(ord_id),
  prod_id    int NOT NULL REFERENCES tbl_product(prod_id),
  qty        int NOT NULL CHECK (qty > 0),
  unit_price numeric(12,2) NOT NULL
);
CREATE INDEX ix_line_ord ON tbl_order_line(ord_id);

