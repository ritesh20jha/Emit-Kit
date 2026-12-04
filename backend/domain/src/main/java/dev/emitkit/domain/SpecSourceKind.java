package dev.emitkit.domain;

/**
 * Where a spec source's OpenAPI document comes from. Stored by name in {@code spec_sources.kind}.
 */
public enum SpecSourceKind {
  /** A file in the project's repository, at {@code spec_path}. */
  REPO_FILE,
  /** A document fetched from {@code url}. */
  URL
}
