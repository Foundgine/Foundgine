package com.enterprise.erp.integration;

import com.enterprise.erp.foundgine.ErpOrm;
import com.enterprise.erp.security.ErpCaller;
import com.foundgine.core.semantic.query.SemanticSortDirection;
import com.foundgine.providers.storage.orm.jpa.FoundgineOrm;
import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Runs one open-intent read fragment through Foundgine. The fragment is untrusted data: {@link ErpIntentSpec} accepts only
 * a small fixed grammar, and this class hands the names to Foundgine, which resolves them against the ERP semantic model
 * and authorizes them for the caller. It never builds SQL or JPQL, and the tenant scope comes from the trusted caller
 * (the activity's tenantId, same trust as the other ERP activities), never from the intent.
 */
@Component
public final class ErpIntentReader {
    /** The orchestration service identity; granted tenant-scoped reads only (see ErpFoundgineModel). */
    public static final String ORCHESTRATOR_ROLE = "erp-orchestrator";

    private final FoundgineOrm<ErpCaller> orm;
    private final EntityManagerFactory entityManagerFactory;

    public ErpIntentReader(FoundgineOrm<ErpCaller> orm, EntityManagerFactory entityManagerFactory) {
        this.orm = orm;
        this.entityManagerFactory = entityManagerFactory;
    }

    @Autowired
    public ErpIntentReader(EntityManagerFactory entityManagerFactory) {
        this(ErpOrm.build(), entityManagerFactory);
    }

    public List<Map<String, Object>> read(String tenantId, Map<String, Object> intent) {
        if (tenantId == null || tenantId.isBlank())
            throw new ErpIntentSpec.IntentRejectedException("tenantId is required.");
        var spec = ErpIntentSpec.parse(intent);
        var caller = new ErpCaller("orchestration", tenantId, List.of(ORCHESTRATOR_ROLE));
        var rows = orm.reader(entityManagerFactory).read(caller, spec.entity(), query -> {
            query.select(spec.select().toArray(String[]::new));
            spec.where().forEach((field, value) -> {
                if (value instanceof List<?> list) query.whereIn(field, list.toArray());
                else query.whereEq(field, value);
            });
            spec.orderBy().forEach(o -> query.orderBy(o.field(), o.descending() ? SemanticSortDirection.DESC : SemanticSortDirection.ASC));
            query.take(spec.take());
        });
        var out = new ArrayList<Map<String, Object>>(rows.size());
        for (var row : rows) out.add(portable(row.values()));
        return out;
    }

    /** Language-neutral JSON: scalars as they are, anything else (dates, enums, other number types' wrappers) as its string form. */
    static Map<String, Object> portable(Map<String, Object> values) {
        var out = new LinkedHashMap<String, Object>();
        values.forEach((k, v) -> out.put(k,
                v == null || v instanceof String || v instanceof Number || v instanceof Boolean ? v : v.toString()));
        return out;
    }
}
