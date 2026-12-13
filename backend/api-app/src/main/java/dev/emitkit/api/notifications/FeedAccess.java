package dev.emitkit.api.notifications;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.OrgMember;
import dev.emitkit.domain.OrgMemberRepository;
import org.springframework.stereotype.Component;

/**
 * The flag gate for the feed endpoints. The feed is open to a caller when {@code IN_APP_FEED} is on
 * globally or for at least one organization the caller belongs to. Otherwise the endpoints answer
 * NOT_FOUND, the same as a route that does not exist.
 *
 * <p>{@code @RequiresFlag} is not used: the feed route has no organization in its path.
 */
@Component
public class FeedAccess {

  private final FeatureFlags flags;
  private final OrgMemberRepository members;

  FeedAccess(FeatureFlags flags, OrgMemberRepository members) {
    this.flags = flags;
    this.members = members;
  }

  /** Returns normally when the feed is on for the user, and throws NOT_FOUND otherwise. */
  public void require(String userId) {
    if (flags.isEnabled(FeatureFlag.IN_APP_FEED, null)) {
      return;
    }
    for (OrgMember member : members.findByUserId(userId)) {
      if (flags.isEnabled(FeatureFlag.IN_APP_FEED, member.getOrgId())) {
        return;
      }
    }
    throw new AppException(ErrorCode.NOT_FOUND, "notifications not found");
  }
}
