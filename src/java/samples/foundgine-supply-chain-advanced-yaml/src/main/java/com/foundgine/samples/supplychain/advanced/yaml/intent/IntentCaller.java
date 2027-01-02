package com.foundgine.samples.supplychain.advanced.yaml.intent;

import com.foundgine.samples.supplychain.advanced.yaml.authorization.SupplyChainAuthorization.Role;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The host-owned identity behind an intent request: tenant and role.
 *
 * <p>This is deliberately <em>not</em> part of the intent. The canonical intent says what is wanted;
 * who is asking is decided by the host and handed to the semantic authorization policy. Anything
 * identity-shaped inside an intent body is rejected by the intent adapter as an unknown property.
 *
 * <p>DEMO ONLY: {@link #resolve} reads the identity from two plain HTTP headers so the sample can
 * show the same intent returning different results per role. A real host derives tenant and role
 * from an authenticated principal (OIDC token, mTLS, signed warrant) and never from a header the
 * client can set. The defaults are the least privileged role and the first fixture tenant, and every
 * response echoes the effective caller so the choice is never silent.
 */
public record IntentCaller(String tenantId, Role role, String userId) {
    /** DEMO ONLY: names the person, so two-person approval can tell the approver from the executor. */
    public static final String USER_HEADER = "X-Foundgine-User";

    private static final Pattern USER = Pattern.compile("[a-z0-9][a-z0-9._@-]{0,63}");
    public static final String TENANT_HEADER = "X-Foundgine-Tenant";
    public static final String ROLE_HEADER = "X-Foundgine-Role";
    public static final String DEFAULT_TENANT = "tenant-a";
    public static final Role DEFAULT_ROLE = Role.CUSTOMER;

    private static final Pattern TENANT = Pattern.compile("[a-z0-9][a-z0-9-]{0,31}");

    /**
     * @param tenantHeader value of {@link #TENANT_HEADER}, or {@code null}/blank for the default
     * @param roleHeader value of {@link #ROLE_HEADER}, or {@code null}/blank for the default
     * @param knownTenants tenants that exist in the data; an unknown tenant is refused rather than
     *     treated as an empty tenant, and it also bounds anything keyed by tenant
     * @throws SecurityException for an unknown tenant or role
     */
    public static IntentCaller resolve(String tenantHeader, String roleHeader, Set<String> knownTenants) {
        String tenant = blank(tenantHeader) ? DEFAULT_TENANT : tenantHeader.strip();
        if (!TENANT.matcher(tenant).matches() || !knownTenants.contains(tenant)) {
            throw new SecurityException("Unknown tenant for header " + TENANT_HEADER + ".");
        }
        Role role = DEFAULT_ROLE;
        if (!blank(roleHeader)) {
            try {
                role = Role.valueOf(roleHeader.strip().toUpperCase(Locale.ROOT).replace('-', '_'));
            } catch (IllegalArgumentException e) {
                throw new SecurityException(
                        "Unknown role for header "
                                + ROLE_HEADER
                                + ". Expected one of "
                                + java.util.Arrays.toString(Role.values())
                                + ".");
            }
        }
        return new IntentCaller(tenant, role);
    }

    /** A caller with a tenant and role but no named person. Such a caller can neither approve nor execute. */
    public IntentCaller(String tenantId, Role role) {
        this(tenantId, role, null);
    }

    /** {@link #resolve(String, String, Set)} plus the optional {@link #USER_HEADER}. */
    public static IntentCaller resolve(
            String tenantHeader, String roleHeader, String userHeader, Set<String> knownTenants) {
        IntentCaller caller = resolve(tenantHeader, roleHeader, knownTenants);
        if (blank(userHeader)) return caller;
        // Lower-cased so that "Alice" and "alice" cannot pass as two people.
        String user = userHeader.strip().toLowerCase(Locale.ROOT);
        if (!USER.matcher(user).matches()) {
            throw new SecurityException("Invalid value for header " + USER_HEADER + ".");
        }
        return new IntentCaller(caller.tenantId(), caller.role(), user);
    }

    public boolean named() {
        return userId != null;
    }

    /** The person when the host named one, otherwise the tenant and role. */
    public String subject() {
        return tenantId + ":" + (userId == null ? role.name() : userId);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
