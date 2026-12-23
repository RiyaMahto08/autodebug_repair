package com.autodebug.repair.ai;

import com.autodebug.repair.pipeline.RepairContext;
import com.autodebug.repair.pipeline.RepairPlan;

import java.util.Optional;

/**
 * Abstraction for an actual LLM-backed repair provider.
 *
 * <p>Implementations must NEVER fabricate AI responses or pretend rule-based
 * transformations are AI-powered. When credentials or network access are
 * unavailable, {@link #isAvailable()} must return {@code false} and
 * {@link #getUnavailableReason()} must explain why.
 */
public interface AIRepairProvider {

    /** Human-readable provider name (e.g. "OpenAI (gpt-4o-mini)"). */
    String getProviderName();

    /** Returns {@code true} only if valid API credentials are configured. */
    boolean isAvailable();

    /** Human-readable reason explaining why AI repair is currently unavailable. */
    String getUnavailableReason();

    /**
     * Analyses the supplied {@link RepairContext} using an external LLM API and
     * returns a syntax-validated {@link RepairPlan} containing the corrected Java
     * code and root-cause explanation, or {@link Optional#empty()} if unavailable
     * or if the proposed repair fails validation.
     */
    Optional<RepairPlan> proposeRepair(RepairContext context);
}
