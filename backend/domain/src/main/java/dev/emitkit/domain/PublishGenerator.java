package dev.emitkit.domain;

/** A generated SDK language that can be published. Stored by name in {@code generator}. */
public enum PublishGenerator {
  TYPESCRIPT(PublishRegistry.NPM),
  PYTHON(PublishRegistry.PYPI),
  JAVA(PublishRegistry.MAVEN_CENTRAL),
  KOTLIN(PublishRegistry.MAVEN_CENTRAL);

  private final PublishRegistry registry;

  PublishGenerator(PublishRegistry registry) {
    this.registry = registry;
  }

  /** The registry this language's packages are published to. */
  public PublishRegistry registry() {
    return registry;
  }
}
