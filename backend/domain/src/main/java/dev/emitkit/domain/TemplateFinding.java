package dev.emitkit.domain;

import org.springframework.lang.Nullable;

/**
 * A finding about a template override, saved on the run as a lint result.
 *
 * @param line the 1-based line in the override file, or null when the finding has none
 */
public record TemplateFinding(
    String ruleId, String severity, String path, @Nullable Integer line, String message) {}
