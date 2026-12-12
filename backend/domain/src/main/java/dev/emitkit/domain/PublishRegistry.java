package dev.emitkit.domain;

/** A package registry that publish credentials authenticate against. Stored by name. */
public enum PublishRegistry {
  NPM,
  PYPI,
  MAVEN_CENTRAL
}
