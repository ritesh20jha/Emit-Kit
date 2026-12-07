package dev.emitkit.gen.core;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Package coordinates for the generated SDKs. Ecosystem-specific fields are {@code null} when that
 * ecosystem is not requested.
 */
public record PackageNames(
    @Nullable String npmScope,
    String npmName,
    @Nullable String pypiName,
    @Nullable String mavenGroupId,
    @Nullable String mavenArtifactId,
    @Nullable String goModulePath,
    @Nullable String nugetPackageId,
    @Nullable String kotlinGroupId,
    @Nullable String kotlinArtifactId) {

  public PackageNames {
    Objects.requireNonNull(npmName, "npmName");
  }

  /** Coordinates for the ecosystems that predate the v2 fields; the v2 fields stay {@code null}. */
  public PackageNames(
      @Nullable String npmScope,
      String npmName,
      @Nullable String pypiName,
      @Nullable String mavenGroupId,
      @Nullable String mavenArtifactId) {
    this(npmScope, npmName, pypiName, mavenGroupId, mavenArtifactId, null, null, null, null);
  }
}
