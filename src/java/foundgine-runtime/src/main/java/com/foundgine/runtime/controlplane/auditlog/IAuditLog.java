package com.foundgine.runtime.controlplane.auditlog;

import java.util.List;

public interface IAuditLog {
    void record(AuditEvent auditEvent);

    List<AuditEvent> query(String toolName, String tenant);

    default List<AuditEvent> query(String toolName) {
        return query(toolName, null);
    }

    default List<AuditEvent> query() {
        return query(null, null);
    }
}
