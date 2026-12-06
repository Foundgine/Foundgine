package com.foundgine.providers.storage.orm.jpa;

import com.foundgine.providers.storage.orm.IOrmMutationSource;
import com.foundgine.providers.storage.orm.OrmEntityMapping;
import com.foundgine.providers.storage.orm.OrmPredicate;
import com.foundgine.providers.storage.orm.OrmPredicateValidator;
import com.foundgine.core.execution.ExecutionContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;

import java.util.List;
import java.util.Objects;

/**
 * Resource-local JPA {@link IOrmMutationSource}. One {@code EntityManager} must be used by one
 * batch at a time. If the persistence context already has an active transaction the batch joins it
 * (and on failure only marks it rollback-only); otherwise the batch owns begin/commit/rollback.
 *
 * <p>Matching rows are loaded as managed entities and changed through setters, so lifecycle
 * callbacks and optimistic version checks run as usual. Version-fenced batches additionally lock
 * the Foundgine lifecycle row through commit; this is separate from locking the business entities.
 */
public final class JpaOrmMutationSource implements IOrmMutationSource {
    private final EntityManager em;

    public JpaOrmMutationSource(EntityManager em) {
        this.em = Objects.requireNonNull(em, "em");
    }

    @Override
    public void validateVersionFence(ExecutionContext context) {
        Objects.requireNonNull(context, "context");
        if (!context.hasVersionFence()) return;

        String version = context.versionFenceVersion()
                .orElseThrow(() -> new IllegalStateException("Incomplete version fence: version is missing."));
        long epoch = context.versionFenceEpoch()
                .orElseThrow(() -> new IllegalStateException("Incomplete version fence: epoch is missing."));
        String leaseId = context.versionFenceLeaseId()
                .orElseThrow(() -> new IllegalStateException("Incomplete version fence: lease identifier is missing."));

        EntityTransaction tx = em.getTransaction();
        if (!tx.isActive()) {
            throw new IllegalStateException("Version-fenced JPA mutations require an active resource-local transaction.");
        }
        final Object result;
        try {
            result = em.createNativeQuery(
                            "SELECT state, fencing_epoch FROM foundgine_version_lifecycle WHERE version_key = ? FOR SHARE")
                    .setParameter(1, version.toUpperCase(java.util.Locale.ROOT))
                    .getSingleResult();
        } catch (jakarta.persistence.NoResultException missing) {
            throw new IllegalStateException(
                    "Mutation rejected: version lifecycle state or fencing epoch is no longer active.", missing);
        }
        if (!(result instanceof Object[] row)
                || row.length < 2
                || !"ACTIVE".equals(row[0])
                || !(row[1] instanceof Number currentEpoch)
                || currentEpoch.longValue() != epoch) {
            throw new IllegalStateException("Mutation rejected: version lifecycle state or fencing epoch is no longer active.");
        }
        Object activeLease;
        try {
            activeLease = em.createNativeQuery(
                            "SELECT lease_id FROM foundgine_version_lifecycle_lease WHERE version_key = ? AND lease_id = ? AND fencing_epoch = ? AND expires_at > clock_timestamp() FOR SHARE")
                    .setParameter(1, version.toUpperCase(java.util.Locale.ROOT))
                    .setParameter(2, leaseId)
                    .setParameter(3, epoch)
                    .getSingleResult();
        } catch (jakarta.persistence.NoResultException missing) {
            throw new IllegalStateException(
                    "Mutation rejected: distributed version lease is missing, expired, or fenced.", missing);
        }
        if (!leaseId.equals(activeLease)) {
            throw new IllegalStateException("Mutation rejected: distributed version lease is missing, expired, or fenced.");
        }
    }

    @Override
    public Transaction begin() {
        EntityTransaction tx = em.getTransaction();
        boolean owns = !tx.isActive();
        if (owns) tx.begin();
        return new Transaction() {
            boolean done;

            @Override
            public void commit() {
                if (done) return;
                done = true;
                if (owns) tx.commit();
            }

            @Override
            public void rollback() {
                if (done) return;
                done = true;
                if (owns) {
                    if (tx.isActive()) tx.rollback();
                } else {
                    tx.setRollbackOnly();
                }
            }

            @Override
            public void close() {
                if (!done) rollback();
            }
        };
    }

    @Override
    public List<Object> find(OrmEntityMapping map, OrmPredicate where) {
        CriteriaBuilder cb = em.getCriteriaBuilder();
        @SuppressWarnings("unchecked")
        Class<Object> type = (Class<Object>) map.type();
        CriteriaQuery<Object> cq = cb.createQuery(type);
        Root<Object> root = cq.from(type);
        var bindings = new JpaParameterBindings();
        OrmPredicateValidator.validate(where);
        Predicate predicate = JpaPredicates.translate(cb, cq, root, map, where, bindings);
        cq.select(root).where(predicate);
        var query = em.createQuery(cq);
        bindings.bind(query);
        return query.getResultList();
    }

    @Override
    public void persist(OrmEntityMapping map, Object entity) {
        em.persist(entity);
    }

    @Override
    public void remove(OrmEntityMapping map, Object entity) {
        em.remove(entity);
    }

    @Override
    public void flush() {
        em.flush();
    }
}
