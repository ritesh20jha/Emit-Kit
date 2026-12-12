package dev.emitkit.api.notifications;

import static dev.emitkit.domain.NotificationChannelKind.DISCORD;
import static dev.emitkit.domain.NotificationChannelKind.EMAIL;
import static dev.emitkit.domain.NotificationChannelKind.SLACK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RabbitTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelKind;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * NTF-03 task 1: notification channel storage and target validation. Targets are validated and
 * normalised before they are stored; the stored form is encrypted against its row, and the response
 * form shows only the host of a webhook.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class, RabbitTestConfig.class})
class NTF03ChannelsIT {

  private static final String SLACK_URL = "https://hooks.slack.com/services/T000/B000/xxxx";
  private static final String TARGET_ENC = "target_enc";

  @Autowired private SecretCipher cipher;
  @Autowired private OrganizationRepository organizations;
  @Autowired private UserRepository users;
  @Autowired private NotificationChannelRepository channels;
  @Autowired private JdbcClient jdbc;

  private String orgId;

  /** Channels reference the organization and the user, so they are removed first. */
  @AfterEach
  void tearDown() {
    if (orgId == null) {
      return;
    }
    jdbc.sql("delete from notification_rules where org_id = :org").param("org", orgId).update();
    jdbc.sql("delete from notification_channels where org_id = :org").param("org", orgId).update();
    jdbc.sql("delete from organizations where id = :org").param("org", orgId).update();
  }

  @Test
  void slackTarget_httpScheme_400() {
    assertInvalid(SLACK, "http://hooks.slack.com/services/T000/B000/xxxx");
  }

  @Test
  void slackTarget_wrongHost_400() {
    assertInvalid(SLACK, "https://evil.example.com/services/T000/B000/xxxx");
  }

  @Test
  void discordTarget_wrongPath_400() {
    assertInvalid(DISCORD, "https://discord.com/api/other/123/abc");
  }

  @Test
  void emailTarget_elevenAddresses_400() {
    String eleven =
        IntStream.rangeClosed(1, 11)
            .mapToObj(i -> "a" + i + "@x.com")
            .collect(Collectors.joining(","));

    assertInvalid(EMAIL, eleven);
  }

  @Test
  void emailTarget_normalisedAndFullyShown() {
    String stored = NotificationTargets.normalise(EMAIL, " a@x.com , b@y.org ");

    assertThat(stored).isEqualTo("a@x.com,b@y.org");
    assertThat(NotificationTargets.mask(EMAIL, stored)).isEqualTo("a@x.com,b@y.org");
  }

  @Test
  void webhookTarget_storedEncrypted_responseMaskedToHost() {
    Organization org = newOrg();
    User user = newUser();
    String plaintext = NotificationTargets.normalise(SLACK, " " + SLACK_URL + " ");
    String id = Ids.newUlid();
    String targetEnc =
        cipher.encrypt(plaintext, new SecretContext("notification_channels", TARGET_ENC, id));
    channels.save(
        new NotificationChannel(
            id, org.getId(), SLACK, "Release room", targetEnc, true, user.getId()));

    NotificationChannel stored = channels.findById(id).orElseThrow();

    assertThat(stored.getTargetEnc()).isNotEqualTo(plaintext);
    assertThat(
            cipher.decrypt(
                stored.getTargetEnc(), new SecretContext("notification_channels", TARGET_ENC, id)))
        .isEqualTo(plaintext);
    assertThat(NotificationTargets.mask(SLACK, plaintext)).isEqualTo("hooks.slack.com/…");
  }

  private static void assertInvalid(NotificationChannelKind kind, String raw) {
    assertThatThrownBy(() -> NotificationTargets.normalise(kind, raw))
        .isInstanceOfSatisfying(
            AppException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
  }

  private Organization newOrg() {
    orgId = Ids.newUlid();
    return organizations.save(
        new Organization(
            orgId, null, "vcs-" + orgId, "ntf03-" + orgId, "Channels IT", false, null));
  }

  private User newUser() {
    long githubId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
    String login = "ntf03" + Ids.newUlid().toLowerCase();
    return users.save(
        new User(null, githubId, login, null, null, "https://avatars.example.com/" + login));
  }
}
