package dev.emitkit.domain;

import org.springframework.lang.Nullable;

/**
 * One template override a run used.
 *
 * @param contractVersion the contract version the override declares, or null if it declares none
 */
public record TemplateOverrideSummary(
    String generator,
    String template,
    String path,
    @Nullable Integer contractVersion,
    boolean outdated) {}
