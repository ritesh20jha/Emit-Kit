package dev.emitkit.domain;

import org.springframework.data.jpa.repository.JpaRepository;

/** Audit log rows, keyed by ULID. Rows are append-only: the database refuses UPDATE and DELETE. */
public interface AuditEventRepository extends JpaRepository<AuditEvent, String> {}
