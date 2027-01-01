package dev.emitkit.domain;

import java.util.List;

/**
 * What RUN_GENERATORS saves about the template overrides it used: one summary per override and one
 * finding per outdated contract. The API reads it to list the overrides of a run.
 */
public record TemplateOverridesOutput(
    List<TemplateOverrideSummary> overrides, List<TemplateFinding> findings) {}
