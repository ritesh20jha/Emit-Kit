package dev.emitkit.vcs;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Operations on repositories of one version-control provider, acting as one identity. */
public interface VcsClient {

  /** Organizations the identity belongs to. */
  List<VcsOrg> listOrgs();

  /** Repositories visible to the identity. */
  List<VcsRepo> listRepos();

  /** Creates a repository in {@code org}. */
  VcsRepo createRepo(String org, String name, boolean isPrivate);

  /** Reads a file at {@code ref} (branch, tag or commit sha). Its sha is the git blob sha. */
  FileContent getFile(String repo, String path, String ref);

  /**
   * Writes a file on {@code branch}, which is required and must exist. {@code expectedSha} is the
   * blob sha of the file on that branch that the write replaces; it must match or the write fails
   * with a conflict. A missing branch or file fails with not-found.
   */
  CommitRef putFile(
      String repo, String path, String content, String expectedSha, String message, String branch);

  /**
   * Creates {@code name} pointing at the commit {@code fromSha}. If the branch already points there
   * this is a no-op; if it points elsewhere the call fails with a conflict.
   */
  void createBranch(String repo, String name, String fromSha);

  /**
   * The commit sha at the head of {@code branch}. Fails with not-found if repo or branch is
   * missing.
   */
  String branchHead(String repo, String branch);

  /** Deletes a branch. Deleting a branch that does not exist is a no-op. */
  void deleteBranch(String repo, String name);

  /**
   * Maps each path under {@code pathPrefix} at {@code ref} to its git blob sha, in one tree call.
   */
  Map<String, String> listBlobShas(String repo, String ref, String pathPrefix);

  /** Commits {@code files} on top of {@code branch} in one commit and moves the branch to it. */
  CommitRef commitTree(String repo, String branch, List<CommitFile> files, String message);

  /**
   * Opens a pull request from {@code head} into {@code base}. If an open pull request for the same
   * head and base already exists, that pull request is returned and none is created.
   */
  PullRequest openPr(String repo, String head, String base, String title, String body);

  /** Adds a comment to a pull request. */
  void comment(String repo, int prNumber, String body);

  /** Comments on the pull request, oldest first. */
  List<IssueComment> listComments(String repo, int prNumber);

  /**
   * Replaces the body of comment {@code commentId} on pull request {@code prNumber}. Fails with
   * not-found if the PR has no such comment.
   */
  void updateComment(String repo, int prNumber, long commentId, String body);

  /**
   * Sets the commit status {@code context} on {@code sha}. {@code targetUrl} may be null. GitHub
   * rejects an unknown sha or a description longer than 140 characters (422, mapped to {@link
   * dev.emitkit.vcs.error.VcsConflictException}).
   */
  void setCommitStatus(
      String repo,
      String sha,
      String context,
      CommitState state,
      String description,
      @Nullable String targetUrl);

  /** Files changed by the pull request, across all pages. */
  List<PullRequestFile> listPullRequestFiles(String repo, int prNumber);

  /** Creates {@code tag} at {@code sha}. Returns false if the tag already existed. */
  boolean createTag(String repo, String tag, String sha);

  /**
   * Names of the tags in {@code repo} that start with {@code prefix}, such as {@code sdk/v},
   * without the {@code refs/tags/} part. Empty when the repo has none.
   */
  List<String> listTags(String repo, String prefix);

  /** Registers a webhook for the given events. */
  Webhook registerWebhook(String repo, String url, String secret, Set<String> events);

  /** Removes a webhook. */
  void deleteWebhook(String repo, long id);

  /** The identity's current API quota. */
  RateLimit rateLimit();
}
