package dev.emitkit.vcs;

/**
 * A comment on a pull request. {@code author} is the login of the author, and is null when GitHub
 * has no user for the comment (a deleted account). {@code body} may be null.
 */
public record IssueComment(long id, String body, String author) {}
