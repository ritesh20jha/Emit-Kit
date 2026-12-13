package dev.emitkit.api.invites;

import dev.emitkit.api.auth.CurrentUser;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Invites to an organization. The raw token is never returned and never logged: it travels only in
 * the accept link that INV-02 emails.
 */
@RestController
@Tag(name = "Invites", description = "Invitations to join an organization, sent by email.")
public class InvitesController {

  private final InviteService invites;

  public InvitesController(InviteService invites) {
    this.invites = invites;
  }

  @GetMapping("/api/v1/orgs/{orgId}/invites")
  @RequiresFlag(FeatureFlag.INVITES)
  @Operation(summary = "List the pending invites of an organization")
  public List<InviteResponse> listInvites(@PathVariable("orgId") String orgId) {
    return invites.list(orgId);
  }

  @PostMapping("/api/v1/orgs/{orgId}/invites")
  @RequiresFlag(FeatureFlag.INVITES)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Invite a person to an organization by email")
  public InviteResponse createInvite(
      @PathVariable("orgId") String orgId,
      @Valid @RequestBody CreateInviteRequest request,
      @CurrentUser EmitKitUser user) {
    return invites.create(orgId, user.userId(), request);
  }

  @PostMapping("/api/v1/invites/{iid}/resend")
  @Operation(summary = "Send a pending invite again, renewing it if it has expired")
  public InviteResponse resendInvite(@PathVariable("iid") String iid) {
    return invites.resend(iid);
  }

  @DeleteMapping("/api/v1/invites/{iid}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Cancel a pending invite")
  public void cancelInvite(@PathVariable("iid") String iid) {
    invites.cancel(iid);
  }

  @PostMapping("/api/v1/invites/{token}/accept")
  @Operation(summary = "Accept an invite with the token from its link")
  public AcceptInviteResponse acceptInvite(
      @PathVariable("token") String token, @CurrentUser EmitKitUser user) {
    return invites.accept(token, user.userId());
  }
}
