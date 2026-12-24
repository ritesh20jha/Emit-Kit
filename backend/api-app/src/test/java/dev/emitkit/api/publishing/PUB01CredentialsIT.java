package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static dev.emitkit.domain.Role.ADMIN;
import static dev.emitkit.domain.Role.EDITOR;
import static dev.emitkit.domain.Role.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.FlagTestSupport;
import dev.emitkit.api.flags.FlagTestSupport.FlagSwitch;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PUB-01 task 3: the publish credential endpoints. Write-only and encrypted: the secret never
 * leaves the service, is stored only as ciphertext bound to its row, and is never logged or
 * audited. Behind {@code DIRECT_PUBLISH} and {@code PUBLISH_MANAGE} (ADMIN only). Audit rows cannot
 * be deleted, so every test works on a fresh organization and selects rows by their ids.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@AutoConfigureMockMvc
@Import({
  RedisTestConfig.class,
  PostgresTestConfig.class,
  RabbitTestConfig.class,
  FlagTestSupport.class
})
class PUB01CredentialsIT {

  /** Boot 4 does not wire Spring Security's MockMvc support, so the security chain needs this. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SecurityMockMvcSupport {
    @Bean
    MockMvcBuilderCustomizer securityMockMvc() {
      return builder -> builder.apply(springSecurity());
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CREDENTIALS = "/api/v1/orgs/{orgId}/publish-credentials";
  private static final String CREDENTIAL = "/api/v1/orgs/{orgId}/publish-credentials/{cid}";
  private static final String TOKEN = "npm_s3cr3tTokenValue7f3a9c";
  private static final String ROTATED_TOKEN = "npm_r0tatedTokenValue5b2e1d";
  private static final String GPG_KEY = "-----BEGIN PGP PRIVATE KEY BLOCK-----pgpKeyMaterial9d8c";
  private static final String PASSPHRASE = "passphrase-4e6f";
  private static final String NPM_BODY =
      "{\"registry\":\"NPM\",\"name\":\"ci\",\"metadata\":{},"
          + "\"secret\":{\"token\":\""
          + TOKEN
          + "\"}}";
  private static final String MAVEN_BODY =
      "{\"registry\":\"MAVEN_CENTRAL\",\"name\":\"maven\","
          + "\"metadata\":{\"namespace\":\"dev.emitkit\",\"gpgKeyId\":\"ABCD1234\"},"
          + "\"secret\":{\"token\":\""
          + TOKEN
          + "\",\"gpgPrivateKey\":\""
          + GPG_KEY
          + "\","
          + "\"gpgPassphrase\":\""
          + PASSPHRASE
          + "\"}}";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private FlagSwitch flags;
  @Autowired private SecretCipher cipher;
  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository organizations;
  @Autowired private OrgMemberRepository orgMembers;
  @Autowired private ProjectRepository projects;
  @Autowired private SpecSourceRepository sources;
  @Autowired private ProjectPublishTargetRepository targets;

  @BeforeEach
  void setUp() {
    flags.resetAll();
    flags.set(DIRECT_PUBLISH, true);
  }

  /** A fresh organization with one admin, one editor and one viewer. */
  private record Fixture(Organization org, User admin, User editor, User viewer) {}

  private Fixture newOrg() {
    String slug = "pub01" + lower(Ids.newUlid());
    Organization org =
        organizations.save(new Organization(null, null, slug, slug, slug, false, null));
    User admin = user();
    User editor = user();
    User viewer = user();
    orgMembers.save(new OrgMember(org.getId(), admin.getId(), ADMIN, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), editor.getId(), EDITOR, RoleSource.SYNC));
    orgMembers.save(new OrgMember(org.getId(), viewer.getId(), VIEWER, RoleSource.SYNC));
    return new Fixture(org, admin, editor, viewer);
  }

  private User user() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "u" + lower(Ids.newUlid());
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/" + login));
  }

  // ---- create ------------------------------------------------------------------------------

  @Test
  void createCredential_201_storesCiphertextBoundToRow() throws Exception {
    Fixture f = newOrg();

    MvcResult result =
        create(f.org(), f.admin(), NPM_BODY).andExpect(status().isCreated()).andReturn();

    String id = JSON.readTree(result.getResponse().getContentAsString()).get("id").asText();
    String stored = secretEnc(id);
    String plaintext =
        cipher.decrypt(stored, new SecretContext("publish_credentials", "secret_enc", id));
    assertThat(JSON.readTree(plaintext).get("token").asText()).isEqualTo(TOKEN);
    assertThatThrownBy(() ->
            cipher.decrypt(
                stored,
                new SecretContext("publish_credentials", "secret_enc", "01OTHERCREDENTIAL0000000")))
        .isInstanceOf(AppException.class);
  }

  @Test
  void plaintextSecretNeverPersisted() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), MAVEN_BODY);

    assertThat(secretEnc(id)).doesNotContain(TOKEN).doesNotContain(GPG_KEY);
    assertThat(secretEnc(id)).doesNotContain(PASSPHRASE);
    String row =
        jdbc.queryForObject(
            "select row_to_json(pc)::text from publish_credentials pc where id = ?",
            String.class,
            id);
    assertThat(row).doesNotContain(TOKEN).doesNotContain(GPG_KEY).doesNotContain(PASSPHRASE);
  }

  @Test
  void mavenBundleMissingGpgKey_400() throws Exception {
    Fixture f = newOrg();
    String body =
        "{\"registry\":\"MAVEN_CENTRAL\",\"name\":\"maven\","
            + "\"metadata\":{\"namespace\":\"dev.emitkit\",\"gpgKeyId\":\"ABCD1234\"},"
            + "\"secret\":{\"token\":\""
            + TOKEN
            + "\",\"gpgPassphrase\":\""
            + PASSPHRASE
            + "\"}}";

    create(f.org(), f.admin(), body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("secret.gpgPrivateKey is required"));
    assertThat(credentialsIn(f.org())).isZero();
  }

  @Test
  void npmBundleWithoutToken_400() throws Exception {
    Fixture f = newOrg();

    create(f.org(), f.admin(), "{\"registry\":\"NPM\",\"name\":\"ci\",\"secret\":{}}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("secret.token is required"));
    create(
            f.org(),
            f.admin(),
            "{\"registry\":\"NPM\",\"name\":\"ci\",\"secret\":{\"token\":\""
                + TOKEN
                + "\",\"gpgPrivateKey\":\""
                + GPG_KEY
                + "\"}}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("secret.gpgPrivateKey is not allowed for NPM"));
    assertThat(credentialsIn(f.org())).isZero();
  }

  @Test
  void duplicateName_409() throws Exception {
    Fixture f = newOrg();
    createId(f.org(), f.admin(), NPM_BODY);

    create(f.org(), f.admin(), NPM_BODY)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"));
    String otherId = createId(f.org(), f.admin(), MAVEN_BODY.replace("\"maven\"", "\"other\""));
    putCredential(f.org(), f.admin(), otherId, "{\"name\":\"ci\"}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"));
    assertThat(credentialsIn(f.org())).isEqualTo(2);
  }

  // ---- read --------------------------------------------------------------------------------

  @Test
  void listCredentials_neverReturnsSecret() throws Exception {
    Fixture f = newOrg();
    createId(f.org(), f.admin(), NPM_BODY);

    MvcResult result =
        mvc.perform(get(CREDENTIALS, f.org().getId()).with(signedInAs(f.admin())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.credentials[0].secretSet").value(true))
            .andExpect(jsonPath("$.credentials[0].secret").doesNotExist())
            .andExpect(jsonPath("$.credentials[0].secretEnc").doesNotExist())
            .andReturn();
    assertThat(result.getResponse().getContentAsString()).doesNotContain(TOKEN);
  }

  // ---- rotate and delete -------------------------------------------------------------------

  @Test
  void rotate_setsRotatedAt_andReencrypts() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);
    String before = secretEnc(id);
    assertThat(rotatedAt(id)).isNull();

    MvcResult result =
        putCredential(f.org(), f.admin(), id, "{\"secret\":{\"token\":\"" + ROTATED_TOKEN + "\"}}")
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.rotatedAt").isNotEmpty())
            .andReturn();

    assertThat(rotatedAt(id)).isNotNull();
    assertThat(secretEnc(id)).isNotEqualTo(before);
    String plaintext =
        cipher.decrypt(secretEnc(id), new SecretContext("publish_credentials", "secret_enc", id));
    assertThat(JSON.readTree(plaintext).get("token").asText()).isEqualTo(ROTATED_TOKEN);
    assertThat(result.getResponse().getContentAsString()).doesNotContain(ROTATED_TOKEN);
  }

  @Test
  void deleteUsedCredential_409() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);
    Project project = newProject(f);
    String sourceId = sources.findDefault(project.getId()).orElseThrow().getId();
    targets.save(
        new ProjectPublishTarget(
            null, project.getId(), sourceId, PublishGenerator.TYPESCRIPT, id, PublishMode.MANUAL));

    deleteCredential(f.org(), f.admin(), id)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CONFLICT"));
    assertThat(credentialsIn(f.org())).isEqualTo(1);
  }

  // ---- authorization, flag and isolation ---------------------------------------------------

  @Test
  void nonAdmin_403() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);

    for (User user : List.of(f.editor(), f.viewer())) {
      mvc.perform(get(CREDENTIALS, f.org().getId()).with(signedInAs(user)))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value("FORBIDDEN"));
      create(f.org(), user, NPM_BODY).andExpect(status().isForbidden());
      putCredential(f.org(), user, id, "{\"name\":\"renamed\"}").andExpect(status().isForbidden());
      deleteCredential(f.org(), user, id).andExpect(status().isForbidden());
    }
    assertThat(credentialsIn(f.org())).isEqualTo(1);
    assertThat(nameOf(id)).isEqualTo("ci");
  }

  @Test
  void flagOff_404() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);
    flags.set(DIRECT_PUBLISH, false);

    // Both an admin and a non-admin see 404: the flag gate runs before the permission check.
    for (User user : List.of(f.admin(), f.editor())) {
      mvc.perform(get(CREDENTIALS, f.org().getId()).with(signedInAs(user)))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.code").value("NOT_FOUND"));
      create(f.org(), user, NPM_BODY).andExpect(status().isNotFound());
      putCredential(f.org(), user, id, "{\"name\":\"renamed\"}").andExpect(status().isNotFound());
      deleteCredential(f.org(), user, id).andExpect(status().isNotFound());
    }
    assertThat(credentialsIn(f.org())).isEqualTo(1);
  }

  @Test
  void credentialOfAnotherOrg_404_onPutAndDelete() throws Exception {
    Fixture mine = newOrg();
    Fixture other = newOrg();
    String foreignId = createId(other.org(), other.admin(), NPM_BODY);

    putCredential(mine.org(), mine.admin(), foreignId, "{\"name\":\"stolen\"}")
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value("publish credential not found"));
    deleteCredential(mine.org(), mine.admin(), foreignId)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.detail").value("publish credential not found"));
    assertThat(nameOf(foreignId)).isEqualTo("ci");
    assertThat(credentialsIn(other.org())).isEqualTo(1);
  }

  @Test
  void putWithRegistryField_400() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);

    putCredential(f.org(), f.admin(), id, "{\"registry\":\"PYPI\",\"name\":\"renamed\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    putCredential(f.org(), f.admin(), id, "{\"registry\":null}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(registryOf(id)).isEqualTo("NPM");
    assertThat(nameOf(id)).isEqualTo("ci");
  }

  @Test
  void putMetadataWithoutMavenKeys_400_rowUnchanged() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), MAVEN_BODY);
    String metadataBefore = metadataOf(id);
    String secretBefore = secretEnc(id);

    // A PUT metadata replaces the whole object, so each key must come back with it.
    putCredential(f.org(), f.admin(), id, "{\"metadata\":{\"namespace\":\"dev.emitkit\"}}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("metadata.gpgKeyId is required"));
    putCredential(f.org(), f.admin(), id, "{\"metadata\":{\"gpgKeyId\":\"ABCD1234\"}}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value("metadata.namespace is required"));
    // The rejected request also carried a name, which must not be applied.
    putCredential(
            f.org(),
            f.admin(),
            id,
            "{\"name\":\"renamed\",\"metadata\":{\"namespace\":\"dev.emitkit\"}}")
        .andExpect(status().isBadRequest());

    assertThat(metadataOf(id)).isEqualTo(metadataBefore);
    assertThat(secretEnc(id)).isEqualTo(secretBefore);
    assertThat(nameOf(id)).isEqualTo("maven");
    assertThat(rotatedAt(id)).isNull();
    assertThat(auditRows(id)).hasSize(1);
  }

  @Test
  void putWithNoRecognisedField_400_changesNothing() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);
    String secretBefore = secretEnc(id);

    // A misspelt field is ignored by the JSON binder, so the request has nothing to change.
    MvcResult typo =
        putCredential(f.org(), f.admin(), id, "{\"secrett\":{\"token\":\"" + ROTATED_TOKEN + "\"}}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
            .andExpect(jsonPath("$.detail").value("request must change name, metadata or secret"))
            .andReturn();
    putCredential(f.org(), f.admin(), id, "{}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

    assertThat(typo.getResponse().getContentAsString()).doesNotContain(ROTATED_TOKEN);
    assertThat(secretEnc(id)).isEqualTo(secretBefore);
    assertThat(rotatedAt(id)).isNull();
    assertThat(auditRows(id)).hasSize(1);
  }

  // ---- secrets never leave through a response, an error or a log ----------------------------

  @Test
  void secretNeverInResponsesOrErrors() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);
    List<MvcResult> failures =
        List.of(
            create(
                    f.org(),
                    f.admin(),
                    "{\"registry\":\"NPM\",\"name\":\"ci2\",\"secret\":{\"token\":\""
                        + TOKEN
                        + "\",\"gpgPassphrase\":\""
                        + PASSPHRASE
                        + "\"}}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(
                    jsonPath("$.detail").value("secret.gpgPassphrase is not allowed for NPM"))
                .andReturn(),
            create(
                    f.org(),
                    f.admin(),
                    "{\"registry\":\"MAVEN_CENTRAL\",\"name\":\"m2\","
                        + "\"metadata\":{\"namespace\":\"dev.emitkit\",\"gpgKeyId\":\"ABCD1234\"},"
                        + "\"secret\":{\"token\":\""
                        + TOKEN
                        + "\",\"gpgPrivateKey\":\""
                        + GPG_KEY
                        + "\"}}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.detail").value("secret.gpgPassphrase is required"))
                .andReturn(),
            putCredential(
                    f.org(),
                    f.admin(),
                    id,
                    "{\"secret\":{\"token\":\"\",\"gpgPrivateKey\":\"" + GPG_KEY + "\"}}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(
                    jsonPath("$.detail").value("secret.gpgPrivateKey is not allowed for NPM"))
                .andReturn(),
            create(f.org(), f.admin(), NPM_BODY)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andReturn());
    for (MvcResult failure : failures) {
      String body = failure.getResponse().getContentAsString();
      assertThat(body).doesNotContain(TOKEN).doesNotContain(GPG_KEY).doesNotContain(PASSPHRASE);
    }
    assertThat(secretEnc(id)).doesNotContain(TOKEN);
  }

  @Test
  void secretNeverLogged() throws Exception {
    Fixture f = newOrg();
    // TRACE makes Spring MVC log every request body in full (LogFormatUtils.traceDebug), so a
    // toString() that echoes a secret shows up here. The previous level is restored in finally.
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    Level previous = root.getLevel();
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    root.setLevel(Level.TRACE);
    root.addAppender(appender);
    try {
      String id = createId(f.org(), f.admin(), NPM_BODY);
      putCredential(f.org(), f.admin(), id, "{\"secret\":{\"token\":\"" + ROTATED_TOKEN + "\"}}")
          .andExpect(status().isOk());
      create(f.org(), f.admin(), NPM_BODY).andExpect(status().isConflict());
      create(f.org(), f.admin(), MAVEN_BODY.replace("\"maven\"", "\"maven2\""))
          .andExpect(status().isCreated());
      create(
              f.org(),
              f.admin(),
              "{\"registry\":\"NPM\",\"name\":\"bad\",\"secret\":{\"token\":\""
                  + TOKEN
                  + "\",\"gpgPrivateKey\":\""
                  + GPG_KEY
                  + "\"}}")
          .andExpect(status().isBadRequest());
    } finally {
      root.detachAppender(appender);
      appender.stop();
      root.setLevel(previous);
    }
    assertThat(appender.list).isNotEmpty();
    for (ILoggingEvent event : appender.list) {
      String text =
          event.getFormattedMessage()
              + (event.getThrowableProxy() == null
                  ? ""
                  : ThrowableProxyUtil.asString(event.getThrowableProxy()));
      assertThat(text)
          .as("event from %s", event.getLoggerName())
          .doesNotContain(TOKEN)
          .doesNotContain(ROTATED_TOKEN)
          .doesNotContain(GPG_KEY)
          .doesNotContain(PASSPHRASE);
    }
  }

  @Test
  void audit_recordsActionAndFieldNames_notValues() throws Exception {
    Fixture f = newOrg();
    String id = createId(f.org(), f.admin(), NPM_BODY);
    putCredential(f.org(), f.admin(), id, "{\"secret\":{\"token\":\"" + ROTATED_TOKEN + "\"}}")
        .andExpect(status().isOk());
    deleteCredential(f.org(), f.admin(), id).andExpect(status().isNoContent());

    List<Map<String, Object>> rows = auditRows(id);
    assertThat(rows).hasSize(3);
    assertThat(rows.get(0))
        .containsEntry("org_id", f.org().getId())
        .containsEntry("actor_type", "USER")
        .containsEntry("actor_id", f.admin().getId())
        .containsEntry("action", "publish.credentials_update")
        .containsEntry("target_type", "publish_credential")
        .containsEntry("target_id", id);
    assertThat(JSON.readTree((String) rows.get(0).get("metadata")).get("operation").asText())
        .isEqualTo("create");
    assertThat(changedFields(rows.get(1))).containsExactly("secret");
    assertThat(JSON.readTree((String) rows.get(1).get("metadata")).get("registry").asText())
        .isEqualTo("NPM");
    // A delete leaves the after-map empty, so every key present before counts as changed.
    assertThat(changedFields(rows.get(2)))
        .containsExactly("metadata", "name", "registry", "secret");
    assertThat(JSON.readTree((String) rows.get(2).get("metadata")).get("operation").asText())
        .isEqualTo("delete");
    for (Map<String, Object> row : rows) {
      assertThat((String) row.get("metadata")).doesNotContain(TOKEN).doesNotContain(ROTATED_TOKEN);
    }
  }

  // ---- helpers -----------------------------------------------------------------------------

  private ResultActions create(Organization org, User user, String body) throws Exception {
    return mvc.perform(
        post(CREDENTIALS, org.getId())
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private String createId(Organization org, User user, String body) throws Exception {
    MvcResult result = create(org, user, body).andExpect(status().isCreated()).andReturn();
    return JSON.readTree(result.getResponse().getContentAsString()).get("id").asText();
  }

  private ResultActions putCredential(Organization org, User user, String id, String body)
      throws Exception {
    return mvc.perform(
        put(CREDENTIAL, org.getId(), id)
            .with(csrf())
            .with(signedInAs(user))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private ResultActions deleteCredential(Organization org, User user, String id) throws Exception {
    return mvc.perform(delete(CREDENTIAL, org.getId(), id).with(csrf()).with(signedInAs(user)));
  }

  private Project newProject(Fixture f) {
    return projects.save(
        new Project(
            null,
            f.org().getId(),
            "acme/" + lower(Ids.newUlid()),
            "openapi.yaml",
            "main",
            OutputMode.APPEND,
            f.admin().getId()));
  }

  private String secretEnc(String id) {
    return jdbc.queryForObject(
        "select secret_enc from publish_credentials where id = ?", String.class, id);
  }

  private Object rotatedAt(String id) {
    return jdbc.queryForObject(
        "select rotated_at from publish_credentials where id = ?", Object.class, id);
  }

  private String metadataOf(String id) {
    return jdbc.queryForObject(
        "select metadata::text from publish_credentials where id = ?", String.class, id);
  }

  private String nameOf(String id) {
    return jdbc.queryForObject(
        "select name from publish_credentials where id = ?", String.class, id);
  }

  private String registryOf(String id) {
    return jdbc.queryForObject(
        "select registry from publish_credentials where id = ?", String.class, id);
  }

  private int credentialsIn(Organization org) {
    return jdbc.queryForObject(
        "select count(*) from publish_credentials where org_id = ?", Integer.class, org.getId());
  }

  private List<Map<String, Object>> auditRows(String targetId) {
    return jdbc.queryForList(
        "select org_id, actor_type, actor_id, action, target_type, target_id,"
            + " metadata::text as metadata from audit_events where target_id = ?"
            + " and action = 'publish.credentials_update' order by created_at, id",
        targetId);
  }

  private static List<String> changedFields(Map<String, Object> row) {
    List<String> names = new java.util.ArrayList<>();
    JsonNode changed = readMetadata(row).get("changedFields");
    changed.forEach(name -> names.add(name.asText()));
    return names;
  }

  private static JsonNode readMetadata(Map<String, Object> row) {
    return JSON.readTree((String) row.get("metadata"));
  }

  private static RequestPostProcessor signedInAs(User user) {
    return authentication(
        new OAuth2AuthenticationToken(
            new EmitKitUser(user.getId(), user.getLogin()), List.of(), "github"));
  }

  private static String lower(String ulid) {
    return ulid.toLowerCase(Locale.ROOT);
  }
}
