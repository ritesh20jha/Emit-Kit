package dev.emitkit.worker.publish;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Binds {@code emitkit.publish.registries.*}: the registry endpoints the publishers use. Each
 * default host must also be in the publish egress allowlist, which {@code
 * deploy/sandbox/publish-egress/render-allowlist.sh} renders.
 */
@ConfigurationProperties("emitkit.publish.registries")
public record PublishRegistryProperties(
    @DefaultValue Npm npm, @DefaultValue Pypi pypi, @DefaultValue MavenCentral mavenCentral) {

  /** The npm registry that receives {@code npm publish}. */
  public record Npm(@DefaultValue("https://registry.npmjs.org") String url) {}

  /** The PyPI upload endpoint and the prefix of its project pages. */
  public record Pypi(
      @DefaultValue("https://upload.pypi.org/legacy/") String url,
      @DefaultValue("https://pypi.org/project/") String projectUrl) {}

  /** The Maven Central publisher API and the repository that serves the artifacts. */
  public record MavenCentral(
      @DefaultValue("https://central.sonatype.com") String url,
      @DefaultValue("https://repo1.maven.org/maven2") String repoUrl) {}
}
