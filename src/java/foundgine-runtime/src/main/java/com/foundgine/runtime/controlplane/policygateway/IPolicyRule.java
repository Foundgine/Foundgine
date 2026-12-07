package com.foundgine.runtime.controlplane.policygateway;

import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.runtime.controlplane.riskscoring.RiskScore;
import com.foundgine.runtime.controlplane.toolregistry.ToolDescriptor;

import java.util.Optional;

/**
 * <p>A single policy concern. Rules abstain (return empty) rather than allow by default, so silence
 * never grants access — only an explicit {@link PolicyDecision#allow} from some rule, or the
 * gateway's own no-rules-registered default, does.
 *
 * <p>Returns {@code Optional<PolicyDecision>} rather than a nullable value so that abstention is explicit at every
 * call site.
 */
public interface IPolicyRule {
    Optional<PolicyDecision> evaluate(
            ToolDescriptor tool, SecurityExecutionContext security, RiskScore riskScore);
}
