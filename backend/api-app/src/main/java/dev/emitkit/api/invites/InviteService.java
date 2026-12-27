package dev.emitkit.api.invites;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.audit.Audited;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.events.InviteCreated;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.id.Ids;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.OrgInvite;
import dev.emitkit.domain.OrgInviteRepository;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberId;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Organization invites: create, list, resend, cancel and accept (INV-01). The routes are behind the
 * INVITES flag. Routes without an {orgId} check the flag here, from the invite's own org.
 */
@Service
public class InviteService {

  /** How long an invite link works after it is created or resent. */
  static final Duration VALIDITY = Duration.ofDays(7);

  /** The one 404 detail for an unknown invite, a flag-off org, and a caller outside the org. */
  static final String INVITE_NOT_FOUND = "invite not found";

  /** The 409 detail when the caller is already a member of the org. */
  private static final String ALREADY_MEMBER = "you are already a member of this organization";

  private final OrgAccessService orgAccess;
  private final FeatureFlags flags;
  private final OrganizationRepository organizations;
  private final OrgInviteRepository invites;
  private final OrgMemberRepository orgMembers;
  private final UserRepository users;
  private final SecretCipher cipher;
  private final DomainEventPublisher events;
  private final Clock clock;
  private final EntityManager entityManager;

  public InviteService(
      OrgAccessService orgAccess,
      FeatureFlags flags,
      OrganizationRepository organizations,
      OrgInviteRepository invites,
      OrgMemberRepository orgMembers,
      UserRepository users,
      SecretCipher cipher,
      DomainEventPublisher events,
      Clock clock,
      EntityManager entityManager) {
    this.orgAccess = orgAccess;
    this.flags = flags;
    this.organizations = organizations;
    this.invites = invites;
    this.orgMembers = orgMembers;
    this.users = users;
    this.cipher = cipher;
    this.events = events;
    this.clock = clock;
    this.entityManager = entityManager;
  }

  /** Pending invites of an org, newest first. */
  @Transactional(readOnly = true)
  public List<InviteResponse> list(String orgId) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    Instant now = clock.instant();
    List<OrgInvite> pending = invites.findByOrgIdAndAcceptedAtIsNullOrderByCreatedAtDesc(orgId);
    Map<String, String> logins = loginsOf(pending.stream().map(OrgInvite::getInvitedBy).toList());
    return pending.stream()
        .map(invite -> InviteResponse.of(invite, logins.get(invite.getInvitedBy()), now))
        .toList();
  }

  /**
   * Invites an email address to the org. An expired pending invite for the same email is replaced;
   * a live one is a conflict. The row and the {@code InviteCreated} event commit together.
   */
  @Transactional
  @Audited(
      action = "member.invite",
      targetType = "invite",
      target = "#result.id",
      org = "#orgId",
      metadata = "{'role': #request.role().name()}")
  public InviteResponse create(String orgId, String invitedByUserId, CreateInviteRequest request) {
    // Lock the org so two creates for one org cannot both pass the duplicate check below.
    organizations
        .findByIdForUpdate(orgId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "organization not found"));
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    Instant now = clock.instant();
    String email = request.email().toLowerCase(Locale.ROOT);

    // Each candidate is re-checked under its own lock, so a resend that renewed it in the meantime
    // is not deleted. A row that vanished or was accepted meanwhile is no longer pending: skip it.
    List<OrgInvite> expired = new ArrayList<>();
    for (OrgInvite candidate : invites.findByOrgIdAndEmailAndAcceptedAtIsNull(orgId, email)) {
      Optional<OrgInvite> locked = lockFresh(candidate.getId());
      if (locked.isEmpty() || locked.get().isAccepted()) {
        continue;
      }
      if (!locked.get().isExpired(now)) {
        throw new AppException(ErrorCode.CONFLICT, "an invite for this email is already pending");
      }
      expired.add(locked.get());
    }
    invites.deleteAll(expired);

    String inviteId = Ids.newUlid();
    String rawToken = InviteToken.generate();
    Instant expiresAt = now.plus(VALIDITY);
    OrgInvite invite =
        new OrgInvite(
            inviteId,
            orgId,
            email,
            request.role(),
            InviteToken.hash(rawToken),
            cipher.encrypt(rawToken, new SecretContext("org_invites", "token_enc", inviteId)),
            invitedByUserId,
            now,
            expiresAt);
    invites.save(invite);
    events.publish(invited(invite, now));
    return InviteResponse.of(invite, loginOf(invitedByUserId), now);
  }

  /**
   * Sends the invite again. A pending invite keeps its link and gets a new event; an expired one
   * also gets a new expiry. An accepted invite is gone.
   */
  @Transactional
  public InviteResponse resend(String inviteId) {
    OrgInvite invite = loadForAdmin(inviteId);
    Instant now = clock.instant();
    if (invite.isAccepted()) {
      throw new AppException(ErrorCode.GONE, "this invite was already accepted");
    }
    if (invite.isExpired(now)) {
      invite.renew(now.plus(VALIDITY));
    }
    events.publish(invited(invite, now));
    return InviteResponse.of(invite, loginOf(invite.getInvitedBy()), now);
  }

  /** Cancels a pending invite by deleting it. An accepted invite cannot be cancelled. */
  @Transactional
  public void cancel(String inviteId) {
    OrgInvite invite = loadForAdmin(inviteId);
    if (invite.isAccepted()) {
      throw new AppException(ErrorCode.CONFLICT, "an accepted invite cannot be cancelled");
    }
    invites.delete(invite);
  }

  /**
   * Accepts an invite for {@code userId}, who becomes a MANUAL member with the invite's role. The
   * caller's email need not match the invite's.
   */
  @Transactional
  public AcceptInviteResponse accept(String rawToken, String userId) {
    OrgInvite invite =
        invites.findByTokenHash(InviteToken.hash(rawToken)).orElseThrow(() -> inviteNotFound());
    if (!flags.isEnabled(FeatureFlag.INVITES, invite.getOrgId())) {
      throw inviteNotFound();
    }
    // Lock first, then read the state: a row deleted since the token lookup is a 404, and the state
    // checks below see whatever the first concurrent accept committed.
    lockFresh(invite.getId()).orElseThrow(() -> inviteNotFound());

    Instant now = clock.instant();
    if (invite.isAccepted()) {
      throw new AppException(ErrorCode.GONE, "this invite was already accepted");
    }
    if (invite.isExpired(now)) {
      throw new AppException(ErrorCode.GONE, "this invite has expired");
    }
    OrgMemberId memberId = new OrgMemberId(invite.getOrgId(), userId);
    if (orgMembers.existsById(memberId)) {
      throw alreadyMember(invite.getOrgId(), null);
    }
    try {
      orgMembers.saveAndFlush(
          new OrgMember(invite.getOrgId(), userId, invite.getRole(), RoleSource.MANUAL));
    } catch (DataIntegrityViolationException e) {
      // A membership inserted after existsById (a concurrent accept or sync) wins the race.
      throw alreadyMember(invite.getOrgId(), e);
    }
    invite.accept(userId, now);
    return new AcceptInviteResponse(invite.getOrgId(), invite.getRole());
  }

  /**
   * The 409 for an accept by a current member. The org id lets the page link to the org it is
   * already in.
   */
  private static AppException alreadyMember(String orgId, Throwable cause) {
    return new AppException(ErrorCode.CONFLICT, ALREADY_MEMBER, Map.of("orgId", orgId), cause);
  }

  /**
   * Loads an invite for an admin action. An unknown invite, a flag-off org and a caller outside the
   * org all give the same 404, and the checks run before the row lock is taken. A member without
   * MEMBER_ROLE_EDIT gets 403. The state is read under the lock, so the caller sees the committed
   * state and a row deleted meanwhile is a 404.
   */
  private OrgInvite loadForAdmin(String inviteId) {
    OrgInvite invite = invites.findById(inviteId).orElseThrow(() -> inviteNotFound());
    if (!flags.isEnabled(FeatureFlag.INVITES, invite.getOrgId())) {
      throw inviteNotFound();
    }
    try {
      orgAccess.require(invite.getOrgId(), Permission.MEMBER_ROLE_EDIT);
    } catch (AppException e) {
      if (e.code() == ErrorCode.NOT_FOUND) {
        throw inviteNotFound();
      }
      throw e;
    }
    return lockFresh(inviteId).orElseThrow(() -> inviteNotFound());
  }

  /**
   * Takes the row lock on an invite and reloads its state under that lock. The lock query alone
   * returns the copy already in the persistence context, which may predate a commit by a concurrent
   * accept, resend, cancel or create, so the refresh is what makes the state fresh. Empty when the
   * row no longer exists.
   */
  private Optional<OrgInvite> lockFresh(String inviteId) {
    Optional<OrgInvite> locked = invites.findByIdForUpdate(inviteId);
    locked.ifPresent(entityManager::refresh);
    return locked;
  }

  private InviteCreated invited(OrgInvite invite, Instant now) {
    return new InviteCreated(
        Ids.newUlid(),
        invite.getOrgId(),
        now,
        invite.getId(),
        invite.getEmail(),
        invite.getRole().name(),
        invite.getInvitedBy(),
        invite.getExpiresAt());
  }

  private static AppException inviteNotFound() {
    return new AppException(ErrorCode.NOT_FOUND, INVITE_NOT_FOUND);
  }

  private String loginOf(String userId) {
    return loginsOf(List.of(userId)).get(userId);
  }

  private Map<String, String> loginsOf(Collection<String> userIds) {
    Map<String, String> logins = new HashMap<>();
    for (User user : users.findAllById(userIds.stream().distinct().toList())) {
      logins.put(user.getId(), user.getLogin());
    }
    return logins;
  }
}
