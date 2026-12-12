package dev.emitkit.api.publishing;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.auth.CurrentUser;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Registry credentials of an organization. Write-only: a response says whether a secret is set,
 * never what it is. Behind {@code DIRECT_PUBLISH}, and {@code PUBLISH_MANAGE} (ADMIN only).
 */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}/publish-credentials")
@RequiresFlag(FeatureFlag.DIRECT_PUBLISH)
@Tag(name = "Publishing", description = "Registry credentials used to publish generated SDKs.")
public class PublishCredentialController {

  private final OrgAccessService orgAccess;
  private final PublishCredentialService credentials;

  public PublishCredentialController(
      OrgAccessService orgAccess, PublishCredentialService credentials) {
    this.orgAccess = orgAccess;
    this.credentials = credentials;
  }

  @GetMapping
  @Operation(summary = "List the registry credentials of an organization")
  public PublishCredentialList listPublishCredentials(@PathVariable("orgId") String orgId) {
    orgAccess.require(orgId, Permission.PUBLISH_MANAGE);
    return credentials.list(orgId);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Create a registry credential; its secret is stored encrypted")
  public PublishCredentialResponse createPublishCredential(
      @PathVariable("orgId") String orgId,
      @RequestBody CreatePublishCredentialRequest request,
      @CurrentUser EmitKitUser user) {
    orgAccess.require(orgId, Permission.PUBLISH_MANAGE);
    return credentials.create(orgId, request, user.userId()).credential();
  }

  @PutMapping("/{cid}")
  @Operation(summary = "Update a registry credential; a secret in the body rotates it")
  public PublishCredentialResponse updatePublishCredential(
      @PathVariable("orgId") String orgId,
      @PathVariable("cid") String cid,
      @RequestBody UpdatePublishCredentialRequest request) {
    orgAccess.require(orgId, Permission.PUBLISH_MANAGE);
    return credentials.update(orgId, cid, request).credential();
  }

  @DeleteMapping("/{cid}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Delete a registry credential that no publish target uses")
  public void deletePublishCredential(
      @PathVariable("orgId") String orgId, @PathVariable("cid") String cid) {
    orgAccess.require(orgId, Permission.PUBLISH_MANAGE);
    credentials.delete(orgId, cid);
  }
}
