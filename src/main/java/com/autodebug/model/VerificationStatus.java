package com.autodebug.model;

/**
 * Outcome of verifying an individual repair (or un-repaired issue).
 *
 * <ul>
 *   <li>{@link #VERIFIED} — repair was applied, compiled with zero newly introduced errors,
 *       and passed supporting targeted or full test evidence.</li>
 *   <li>{@link #FAILED} — repair failed to apply, failed compilation, introduced a new
 *       compilation error, or failed supporting tests/introduced a regression.</li>
 *   <li>{@link #UNVERIFIABLE} — repair was skipped/unsupported, or applied without
 *       sufficient test evidence (no tests executed, missing Surefire reports, Maven unavailable,
 *       or blocked solely by unrelated pre-existing failures without targeted coverage).</li>
 * </ul>
 */
public enum VerificationStatus {
    VERIFIED,
    FAILED,
    UNVERIFIABLE
}
