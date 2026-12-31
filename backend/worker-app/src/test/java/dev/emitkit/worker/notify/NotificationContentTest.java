package dev.emitkit.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.PrOpened;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.events.ReleaseTagged;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class NotificationContentTest {

  private static final String BASE = "https://emitkit.example.com";
  private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");

  @Test
  void runSucceeded_titleBodyAndRunLink() {
    var event = run("SUCCESS", "1.2.0", "run-1");

    var message = NotificationContent.of(event, BASE);

    assertThat(message.title()).isEqualTo("Run succeeded: acme/petstore");
    assertThat(message.body()).isEqualTo("v1.2.0");
    assertThat(message.link()).isEqualTo(BASE + "/runs/run-1");
    assertThat(message.orgId()).isEqualTo("org-1");
    assertThat(message.projectId()).isEqualTo("proj-1");
  }

  @Test
  void runFailed_withoutVersion_bodyIsTrigger() {
    var message = NotificationContent.of(run("FAILED", null, "run-2"), BASE);

    assertThat(message.title()).isEqualTo("Run failed: acme/petstore");
    assertThat(message.body()).isEqualTo("MANUAL");
  }

  @Test
  void runCancelled_neverReachesAChannel_butHasContent() {
    var message = NotificationContent.of(run("CANCELLED", null, "run-3"), BASE);

    assertThat(message.title()).startsWith("Run finished");
    assertThat(message.link()).isEqualTo(BASE + "/runs/run-3");
  }

  @Test
  void approvalRequired_linksToRun() {
    var event = new ApprovalRequested("e", "org-1", NOW, "run-4", "proj-1", "acme/petstore", 2);

    var message = NotificationContent.of(event, BASE);

    assertThat(message.title()).isEqualTo("Approval required: acme/petstore");
    assertThat(message.body()).isEqualTo("2 breaking changes");
    assertThat(message.link()).isEqualTo(BASE + "/runs/run-4");
  }

  @Test
  void pullRequestOpened_linksToPr() {
    var event =
        new PrOpened(
            "e",
            "org-1",
            NOW,
            "run-5",
            "proj-1",
            "acme/petstore",
            7,
            "https://github.example/pr/7");

    var message = NotificationContent.of(event, BASE);

    assertThat(message.title()).isEqualTo("Pull request opened: acme/petstore");
    assertThat(message.body()).isEqualTo("PR #7");
    assertThat(message.link()).isEqualTo("https://github.example/pr/7");
  }

  @Test
  void releaseTagged_linksToVersions() {
    var event = new ReleaseTagged("e", "org-1", NOW, "proj-1", "acme/petstore", "v1.2.0", "sha", 7);

    var message = NotificationContent.of(event, BASE);

    assertThat(message.title()).isEqualTo("Release tagged: acme/petstore");
    assertThat(message.body()).isEqualTo("v1.2.0");
    assertThat(message.link()).isEqualTo(BASE + "/projects/proj-1/versions");
  }

  @Test
  void publishSucceededAndFailed_titlesUseTheRegistry() {
    var ok = NotificationContent.of(publish("SUCCEEDED"), BASE);
    var failed = NotificationContent.of(publish("FAILED"), BASE);

    assertThat(ok.title()).isEqualTo("Publish succeeded: npm");
    assertThat(failed.title()).isEqualTo("Publish failed: npm");
    assertThat(ok.link()).isEqualTo(BASE + "/projects/proj-1/versions");
  }

  @Test
  void testNotification_hasNoLink() {
    var message =
        NotificationContent.of(
            new TestNotification("e", "org-1", NOW, "channel-1", "user-1"), BASE);

    assertThat(message.title()).isEqualTo("Test notification");
    assertThat(message.link()).isNull();
    assertThat(message.projectId()).isNull();
  }

  @Test
  void inviteCreated_hasNoChannelContent_andNoAddressInTheError() {
    var invite =
        new InviteCreated(
            "e", "org-1", NOW, "invite-1", "secret.invitee@example.com", "MEMBER", "user-1", NOW);

    assertThatThrownBy(() -> NotificationContent.of(invite, BASE))
        .isInstanceOf(IllegalArgumentException.class)
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain("secret.invitee"));
  }

  @Test
  void trailingSlashOnBaseUrl_isNotDoubled() {
    var message = NotificationContent.of(run("SUCCESS", null, "run-6"), BASE + "//");

    assertThat(message.link()).isEqualTo(BASE + "/runs/run-6");
  }

  private static RunFinished run(String status, String version, String runId) {
    return new RunFinished(
        "e",
        "org-1",
        NOW,
        runId,
        "proj-1",
        "acme/petstore",
        null,
        status,
        "MANUAL",
        version,
        1500L,
        null);
  }

  private static PublishFinished publish(String status) {
    return new PublishFinished(
        "e", "org-1", NOW, "job-1", "proj-1", "target-1", "npm", status, null, null);
  }
}
