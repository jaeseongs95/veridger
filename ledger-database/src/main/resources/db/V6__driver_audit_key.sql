-- V6: the key of a driver registration in the audit trail (review finding TX-03).
-- A registration made while the schema is not ready is recorded in the owner's audit trail by the next migration or setup run.
-- Previously, that run looked for an existing row and wrote one if none was found.
-- Two concurrent runs could both find no row and write it twice, because nothing enforced uniqueness in the database.
-- Each registration is now claimed by a unique key.
-- The key is the SHA-256 (64 hex characters, fitting an index on every DBMS) of the driver class, its jar, the jar digest,
-- and the registration time.
-- A run that cannot insert the key knows another run recorded it.

CREATE TABLE driver_audit_key (
  registration_key VARCHAR(64) NOT NULL,
  CONSTRAINT pk_driver_audit_key PRIMARY KEY (registration_key)
);
