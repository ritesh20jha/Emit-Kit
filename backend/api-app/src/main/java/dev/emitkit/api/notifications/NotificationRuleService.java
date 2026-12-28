package dev.emitkit.api.notifications;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.NotificationChannel;
import dev.emitkit.domain.NotificationChannelRepository;
import dev.emitkit.domain.NotificationEvent;
import dev.emitkit.domain.NotificationRule;
import dev.emitkit.domain.NotificationRuleRepository;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The event-to-channel rules of an org. A replace takes the org row lock first, so concurrent
 * replaces run one at a time, and a channel delete takes the same lock: a channel named by a rule
 * cannot disappear between the check and the insert.
 *
 * <p>The controller checks {@code MEMBER_ROLE_EDIT} before any method here runs.
 */
@Service
public class NotificationRuleService {

  /** The most rules one replace may hold. */
  static final int MAX_RULES = 500;

  /** Rules are answered in id order, so a client sees the same order on every read. */
  private static final Comparator<NotificationRule> BY_ID =
      Comparator.comparing(NotificationRule::getId);

  private final NotificationRuleRepository rules;
  private final NotificationChannelRepository channels;
  private final ProjectRepository projects;
  private final OrganizationRepository organizations;
  private final Validator validator;

  public NotificationRuleService(
      NotificationRuleRepository rules,
      NotificationChannelRepository channels,
      ProjectRepository projects,
      OrganizationRepository organizations,
      Validator validator) {
    this.rules = rules;
    this.channels = channels;
    this.projects = projects;
    this.organizations = organizations;
    this.validator = validator;
  }

  /**
   * The org's rules. A rule of a soft-deleted project is left out, so a client that sends back the
   * list it read is not refused for a project it cannot see.
   */
  public List<RuleDto> list(String orgId) {
    Set<String> live = liveProjectIds(orgId);
    return rules.findByOrgId(orgId).stream()
        .filter(rule -> rule.getProjectId() == null || live.contains(rule.getProjectId()))
        .sorted(BY_ID)
        .map(NotificationRuleService::toDto)
        .toList();
  }

  /**
   * Replaces every rule of the org with {@code requested}. Nothing is saved unless every rule is
   * valid.
   *
   * @throws AppException VALIDATION_FAILED for a null or incomplete element, more than 500 rules, a
   *     channel or project outside the org, a soft-deleted project, or a duplicate rule
   */
  @Transactional
  public List<RuleDto> replaceAll(String orgId, List<RuleDto> requested) {
    organizations
        .findByIdForUpdate(orgId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "organization not found"));
    if (requested.size() > MAX_RULES) {
      throw new AppException(
          ErrorCode.VALIDATION_FAILED, "at most " + MAX_RULES + " rules are allowed");
    }
    for (RuleDto rule : requested) {
      if (rule == null || !validator.validate(rule).isEmpty()) {
        throw new AppException(
            ErrorCode.VALIDATION_FAILED, "each rule needs an event and a channelId");
      }
    }
    Set<String> channelIds = new HashSet<>();
    for (NotificationChannel channel : channels.findByOrgIdOrderByCreatedAtAsc(orgId)) {
      channelIds.add(channel.getId());
    }
    Set<String> projectIds = liveProjectIds(orgId);
    Set<Key> seen = new HashSet<>();
    List<NotificationRule> fresh = new ArrayList<>();
    for (RuleDto rule : requested) {
      if (!channelIds.contains(rule.channelId())) {
        throw new AppException(
            ErrorCode.VALIDATION_FAILED, "a rule's channel is not a channel of this organization");
      }
      if (rule.projectId() != null && !projectIds.contains(rule.projectId())) {
        throw new AppException(
            ErrorCode.VALIDATION_FAILED, "a rule's project is not a project of this organization");
      }
      if (!seen.add(new Key(rule.event(), rule.channelId(), rule.projectId()))) {
        throw new AppException(ErrorCode.VALIDATION_FAILED, "a rule is listed more than once");
      }
      fresh.add(
          new NotificationRule(null, orgId, rule.projectId(), rule.event(), rule.channelId()));
    }
    rules.deleteByOrgId(orgId);
    // The deletes must reach the database before the inserts: Hibernate would otherwise insert
    // first, and a re-saved rule would hit the unique index.
    rules.flush();
    return rules.saveAll(fresh).stream().sorted(BY_ID).map(NotificationRuleService::toDto).toList();
  }

  /** The ids of the org's projects that are not soft-deleted. */
  private Set<String> liveProjectIds(String orgId) {
    Set<String> ids = new HashSet<>();
    for (Project project : projects.findByOrgId(orgId)) {
      ids.add(project.getId());
    }
    return ids;
  }

  private static RuleDto toDto(NotificationRule rule) {
    return new RuleDto(rule.getEvent(), rule.getProjectId(), rule.getChannelId());
  }

  /** The identity of a rule: the same tuple may appear only once in a replace. */
  private record Key(NotificationEvent event, String channelId, String projectId) {}
}
