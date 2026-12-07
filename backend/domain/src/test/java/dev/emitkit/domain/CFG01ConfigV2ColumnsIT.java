package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Schema and mapping tests for the V20 config v2 columns (CFG-01). */
class CFG01ConfigV2ColumnsIT extends PostgresIT {

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ProjectRepository projects;
  @Autowired private ProjectConfigRepository configs;

  @PersistenceContext private EntityManager em;

  private User user;
  private Project project;

  @BeforeEach
  void seed() {
    user = users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    Organization org =
        orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
    project =
        projects.saveAndFlush(
            new Project(
                null,
                org.getId(),
                "acme/api",
                "openapi.yaml",
                "main",
                OutputMode.APPEND,
                user.getId()));
  }

  @Test
  void newColumns_defaultWhenUnset() {
    ProjectConfig saved = saveConfig(c -> {});
    ProjectConfig reloaded = reload(saved.getId());

    assertThat(reloaded.isGenerateTests()).isTrue();
    assertThat(reloaded.getGoModulePath()).isNull();
    assertThat(reloaded.getDocsSiteBasePath()).isNull();
  }

  @Test
  void goAndKotlinFields_roundTrip() {
    ProjectConfig saved =
        saveConfig(
            c -> {
              c.setGoModulePath("github.com/acme/pets-sdk");
              c.setKotlinGroupId("com.acme");
              c.setKotlinArtifactId("pets-kt");
            });

    ProjectConfig reloaded = reload(saved.getId());
    assertThat(reloaded.getGoModulePath()).isEqualTo("github.com/acme/pets-sdk");
    assertThat(reloaded.getKotlinGroupId()).isEqualTo("com.acme");
    assertThat(reloaded.getKotlinArtifactId()).isEqualTo("pets-kt");
  }

  @Test
  void nugetDocsAndTestFlags_roundTrip() {
    ProjectConfig saved =
        saveConfig(
            c -> {
              c.setNugetPackageId("Acme.Pets");
              c.setDocsSiteBasePath("/docs/");
              c.setGenerateTests(false);
            });

    ProjectConfig reloaded = reload(saved.getId());
    assertThat(reloaded.getNugetPackageId()).isEqualTo("Acme.Pets");
    assertThat(reloaded.getDocsSiteBasePath()).isEqualTo("/docs/");
    assertThat(reloaded.isGenerateTests()).isFalse();
  }

  @Test
  void outputKind_hasV2Values() {
    assertThat(OutputKind.values())
        .containsExactly(
            OutputKind.SDK,
            OutputKind.CLI,
            OutputKind.MCP,
            OutputKind.DOCS,
            OutputKind.POSTMAN,
            OutputKind.MOCK,
            OutputKind.REACT_QUERY,
            OutputKind.DOCS_SITE);
  }

  private ProjectConfig saveConfig(Consumer<ProjectConfig> customize) {
    int version = configs.nextVersion(project.getId());
    ProjectConfig config =
        new ProjectConfig(
            null, project.getId(), version, VersionStrategy.EMITKIT_MANAGED, user.getId());
    customize.accept(config);
    return configs.saveAndFlush(config);
  }

  private ProjectConfig reload(String id) {
    em.flush();
    em.clear();
    return configs.findById(id).orElseThrow();
  }
}
