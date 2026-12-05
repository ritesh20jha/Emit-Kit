package dev.emitkit.vcs;

/** A comment on a pull request, with the login of its author. */
public record IssueComment(long id, String body, String author) {}
