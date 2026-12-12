package dev.emitkit.api.orgs;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.audit.Audited;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberId;
import dev.emitkit.domain.OrgMemberRepository;
import dev.emitkit.domain.Organization;
import dev.emitkit.domain.OrganizationRepository;
import dev.emitkit.domain.Role;
import dev.emitkit.domain.RoleSource;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.ratelimit.RateLimitPolicy;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Removes a member from an organization. The two steps are separate public methods so that the
 * controller calls each through the Spring proxy: {@link #willReturnOnSync} runs first with no
 * transaction open (it calls GitHub), then {@link #remove} runs in a transaction and is audited.
 */
@Service
public class MemberRemovalService {

  private static final Logger log = LoggerFactory.getLogger(MemberRemovalService.class);

  private final OrgAccessService orgAccess;
  private final OrgMemberRepository orgMembers;
  private final OrganizationRepository organizations;
  private final VcsProvider vcsProvider;

  public MemberRemovalService(
      OrgAccessService orgAccess,
      OrgMemberRepository orgMembers,
      OrganizationRepository organizations,
      VcsProvider vcsProvider) {
    this.orgAccess = orgAccess;
    this.orgMembers = orgMembers;
    this.organizations = organizations;
    this.vcsProvider = vcsProvider;
  }

  /**
   * Whether the next GitHub sync will restore {@code targetUserId}'s membership. A manual member is
   * never restored, so the answer is false without asking GitHub. A sync member is restored when
   * GitHub still lists the organization for them. If the GitHub lookup fails, the answer is true,
   * because the member may still be on GitHub. Runs without a transaction, so no database
   * connection is held across the network call.
   */
  public boolean willReturnOnSync(String orgId, String targetUserId) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    OrgMember target =
        orgMembers
            .findById(new OrgMemberId(orgId, targetUserId))
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "member not found"));
    if (target.getRoleSource() != RoleSource.SYNC) {
      return false;
    }
    Organization org =
        organizations
            .findById(orgId)
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "organization not found"));
    try {
      return vcsProvider.forProject(targetUserId, RateLimitPolicy.INTERACTIVE).listOrgs().stream()
          .anyMatch(vcsOrg -> Objects.equals(vcsOrg.id(), org.getVcsOrgId()));
    } catch (RuntimeException e) {
      log.warn(
          "GitHub lookup failed while removing a member; assuming sync will restore them."
              + " org={} user={}",
          orgId,
          targetUserId,
          e);
      return true;
    }
  }

  /**
   * Deletes the membership of {@code targetUserId} and returns its role source name. The last admin
   * cannot be removed.
   */
  @Transactional
  @Audited(
      action = "member.remove",
      targetType = "member",
      target = "#targetUserId",
      org = "#orgId",
      metadata = "{'roleSource': #result}")
  public String remove(String orgId, String targetUserId) {
    // Lock the org before authorizing: the requester's row and the admin count are then read
    // under the lock, so a concurrent change cannot leave them stale.
    organizations
        .findByIdForUpdate(orgId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "organization not found"));
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    OrgMember target =
        orgMembers
            .findById(new OrgMemberId(orgId, targetUserId))
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "member not found"));
    if (target.getRole() == Role.ADMIN && orgMembers.countByOrgIdAndRole(orgId, Role.ADMIN) == 1) {
      throw new AppException(
          ErrorCode.VALIDATION_FAILED, "An organization needs at least one admin");
    }
    orgMembers.delete(target);
    return target.getRoleSource().name();
  }
}
