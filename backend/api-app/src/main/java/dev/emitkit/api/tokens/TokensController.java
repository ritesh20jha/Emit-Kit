package dev.emitkit.api.tokens;

import dev.emitkit.api.access.Membership;
import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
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

/** API token admin endpoints. Every route needs MEMBER_ROLE_EDIT, and the API_TOKENS flag. */
@RestController
@RequiresFlag(FeatureFlag.API_TOKENS)
@Tag(name = "API tokens", description = "Org-scoped API tokens, shown in plaintext once.")
public class TokensController {

  private final TokenService tokens;
  private final OrgAccessService orgAccess;

  public TokensController(TokenService tokens, OrgAccessService orgAccess) {
    this.tokens = tokens;
    this.orgAccess = orgAccess;
  }

  @GetMapping("/api/v1/orgs/{orgId}/tokens")
  @Operation(summary = "List the active API tokens of an organization")
  public List<TokenResponse> listTokens(@PathVariable("orgId") String orgId) {
    orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    return tokens.list(orgId);
  }

  @PostMapping("/api/v1/orgs/{orgId}/tokens")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Create an API token; the plaintext is returned only in this response")
  public CreateTokenResponse createToken(
      @PathVariable("orgId") String orgId, @Valid @RequestBody CreateTokenRequest request) {
    Membership admin = orgAccess.require(orgId, Permission.MEMBER_ROLE_EDIT);
    return tokens.create(orgId, admin.userId(), request);
  }

  @DeleteMapping("/api/v1/tokens/{tid}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Revoke an API token")
  public void revokeToken(@PathVariable("tid") String tid) {
    Membership admin = tokens.requireAdminOf(tid);
    tokens.revoke(admin.orgId(), tid);
  }
}
