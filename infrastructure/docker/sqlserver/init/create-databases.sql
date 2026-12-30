-- One logical database per service. No service reads another service's database.
IF DB_ID('customer_db') IS NULL CREATE DATABASE customer_db;
GO
IF DB_ID('account_db') IS NULL CREATE DATABASE account_db;
GO
IF DB_ID('transaction_db') IS NULL CREATE DATABASE transaction_db;
GO
IF DB_ID('ledger_db') IS NULL CREATE DATABASE ledger_db;
GO
IF DB_ID('notification_db') IS NULL CREATE DATABASE notification_db;
GO
