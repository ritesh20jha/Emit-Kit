package dev.emitkit.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.emitkit.common.events.ApprovalRequested;
import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.events.PrOpened;
import dev.emitkit.common.events.PublishFinished;
import dev.emitkit.common.events.ReleaseTagged;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.events.TestNotification;
import dev.emitkit.common.id.Ids;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRuleRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** The fixed event mapping of v2 section 7, one row per entry in the NTF-04 table. */
class RuleMatcherTest {

  private final RuleMatcher matcher = new RuleMatcher(mock(NotificationRuleRepository.class));

  @ParameterizedTest(name = "{0}")
  @MethodSource("mappingTable")
  void notificationEventFor_followsTheTable(
      String row, DomainEvent event, Optional<NotificationEvent> expected) {
    assertThat(matcher.notificationEventFor(event)).isEqualTo(expected);
  }

  static Stream<Arguments> mappingTable() {
    return Stream.of(
        Arguments.of(
            "RunFinished SUCCESS", run("SUCCESS"), Optional.of(NotificationEvent.RUN_SUCCEEDED)),
        Arguments.of(
            "RunFinished FAILED", run("FAILED"), Optional.of(NotificationEvent.RUN_FAILED)),
        Arguments.of("RunFinished CANCELLED", run("CANCELLED"), Optional.empty()),
        // A status no row names must not match either: the success label is SUCCESS.
        Arguments.of("RunFinished SUCCEEDED (wrong literal)", run("SUCCEEDED"), Optional.empty()),
        Arguments.of(
            "ApprovalRequested",
            new ApprovalRequested(Ids.newUlid(), ORG, now(), "run-1", PROJECT, "acme/petstore", 2),
            Optional.of(NotificationEvent.APPROVAL_REQUIRED)),
        Arguments.of(
            "PrOpened",
            new PrOpened(
                Ids.newUlid(),
                ORG,
                now(),
                "run-1",
                PROJECT,
                "acme/petstore",
                42,
                "https://github.example.com/acme/petstore/pull/42"),
            Optional.of(NotificationEvent.PR_OPENED)),
        Arguments.of(
            "ReleaseTagged",
            new ReleaseTagged(
                Ids.newUlid(), ORG, now(), PROJECT, "acme/petstore", "v1.2.0", "abc123", 42),
            Optional.of(NotificationEvent.RELEASE_TAGGED)),
        Arguments.of(
            "PublishFinished SUCCEEDED",
            publish("SUCCEEDED"),
            Optional.of(NotificationEvent.PUBLISH_SUCCEEDED)),
        Arguments.of(
            "PublishFinished FAILED",
            publish("FAILED"),
            Optional.of(NotificationEvent.PUBLISH_FAILED)),
        // The publish success label is SUCCEEDED, not SUCCESS.
        Arguments.of(
            "PublishFinished SUCCESS (wrong literal)", publish("SUCCESS"), Optional.empty()),
        Arguments.of(
            "InviteCreated",
            new InviteCreated(
                Ids.newUlid(),
                ORG,
                now(),
                "invite-1",
                "invitee@example.com",
                "MEMBER",
                "user-1",
                now().plusSeconds(3600)),
            Optional.empty()),
        Arguments.of(
            "TestNotification",
            new TestNotification(Ids.newUlid(), ORG, now(), "channel-1", "user-1"),
            Optional.empty()));
  }

  @Test
  void notificationEventFor_isAnExhaustiveMappingForEveryPermittedEvent() {
    // Exhaustive by the sealed switch; this test names the seven permitted types so a new
    // permitted type must be added here and to the table above.
    assertThat(DomainEvent.class.getPermittedSubclasses())
        .containsExactlyInAnyOrder(
            RunFinished.class,
            ApprovalRequested.class,
            PrOpened.class,
            ReleaseTagged.class,
            PublishFinished.class,
            InviteCreated.class,
            TestNotification.class);
  }

  private static final String ORG = "org-1";
  private static final String PROJECT = "project-1";

  private static Instant now() {
    return Instant.parse("2026-12-27T10:00:00Z");
  }

  private static RunFinished run(String status) {
    return new RunFinished(
        Ids.newUlid(),
        ORG,
        now(),
        "run-1",
        PROJECT,
        "acme/petstore",
        null,
        status,
        "MANUAL",
        "1.2.0",
        1500L,
        null);
  }

  private static PublishFinished publish(String status) {
    return new PublishFinished(
        Ids.newUlid(), ORG, now(), "publish-1", PROJECT, "target-1", "npm", status, null, null);
  }
}
