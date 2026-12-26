import { z } from "zod";
import type { SpecSource } from "./api";
import type { CreateSpecSourceRequest, UpdateSpecSourceRequest } from "./sources-api";

/** The kind's name, as the dialog and the list show it. */
export const KIND_LABEL: Record<SpecSource["kind"], string> = { REPO_FILE: "Repository file", URL: "URL" };

/** The slug rule the server applies (SpecSourceService). */
const SLUG = /^[a-z0-9][a-z0-9-]{0,39}$/;
const PACKAGE_SUFFIX = /^[a-z0-9-]{1,30}$/;
const SPEC_FILE = /\.(yaml|yml|json)$/i;
/** One `Name: value` line, the server's rule (SpecSourceService). */
const HEADER_LINE = /^[!#$%&'*+.^_`|~0-9A-Za-z-]+:[ \t]*[\x21-\x7e][\x20-\x7e\t]*$/;
const SPEC_PATH_MAX = 255;
const URL_MAX = 2048;
const HEADER_MAX = 1024;
/** Header names the server refuses to send, in lower case. */
const REFUSED_HEADERS = new Set(["host", "content-length", "transfer-encoding", "connection", "cookie", "proxy-authorization"]);

/** Text the user types around, which is trimmed. The header is not: its spaces are part of the line. */
const fields = z.object({
  name: z.string().trim().min(1, "Enter a name.").max(100, "Use at most 100 characters."),
  slug: z.string().trim(),
  kind: z.enum(["REPO_FILE", "URL"]),
  specPath: z.string().trim(),
  url: z.string().trim(),
  packageSuffix: z.string().trim(),
  /** null means keep the stored header on edit, and no header on create. */
  urlAuthHeader: z.string().nullable(),
});

export type SourceFormValues = z.infer<typeof fields>;

/** Every field the form has, so a server field error can be matched to one. */
export const SOURCE_FIELDS = Object.keys(fields.shape) as (keyof SourceFormValues)[];

/** The first problem with a repository path, or null. The rules the server applies to specPath. */
function specPathProblem(path: string): string | null {
  if (path.trim() === "") return "Enter the path to the spec file.";
  if (path.length > SPEC_PATH_MAX) return `Use at most ${SPEC_PATH_MAX} characters.`;
  if (!SPEC_FILE.test(path)) return "Use a .yaml, .yml or .json file.";
  const bad = path.split("/").some((part) => part === "" || part === "." || part === "..");
  return bad ? "Use a relative path with no empty, '.' or '..' parts." : null;
}

/** The first problem with a spec URL, or null. The server also decides on http:// in dev. */
function urlProblem(url: string): string | null {
  if (url === "") return "Enter the spec URL.";
  if (url.length > URL_MAX) return `Use at most ${URL_MAX} characters.`;
  if (!url.startsWith("https://")) return "Start the URL with https://.";
  if (/\s/.test(url)) return "The URL must not contain spaces.";
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    return "Enter a valid URL.";
  }
  if (parsed.hostname === "") return "The URL needs a host.";
  if (parsed.username !== "" || parsed.password !== "") return "Remove the user name and password from the URL.";
  return null;
}

/**
 * The form's rules. On create every value is checked. On edit the slug is not checked, because it cannot change, and a
 * path or URL equal to the stored one is not checked either: the server accepts older values that the rules refuse.
 */
function sourceRules(stored?: SpecSource) {
  return fields.superRefine((value, ctx) => {
    const issue = (path: string, message: string) => ctx.addIssue({ code: "custom", path: [path], message });
    const keepsPath = stored !== undefined && value.specPath === (stored.specPath ?? "");
    const keepsUrl = stored !== undefined && value.url === (stored.url ?? "");
    if (stored === undefined) {
      if (value.slug === "default") issue("slug", "default is reserved for the default source.");
      else if (!SLUG.test(value.slug)) {
        issue("slug", "Use up to 40 lowercase letters, digits or hyphens, starting with a letter or digit.");
      }
    }
    if (value.packageSuffix !== "" && !PACKAGE_SUFFIX.test(value.packageSuffix)) {
      issue("packageSuffix", "Use 1 to 30 lowercase letters, digits or hyphens, or leave it empty.");
    }
    // Only the chosen kind's fields are checked. The other kind's values stay in the form, unchecked and unsent.
    if (value.kind === "REPO_FILE") {
      const problem = keepsPath ? null : specPathProblem(value.specPath);
      if (problem) issue("specPath", problem);
      return;
    }
    const problem = keepsUrl ? null : urlProblem(value.url);
    if (problem) issue("url", problem);
    if (value.urlAuthHeader !== null) {
      if (value.urlAuthHeader.length > HEADER_MAX) issue("urlAuthHeader", `Use at most ${HEADER_MAX} characters.`);
      else if (!HEADER_LINE.test(value.urlAuthHeader)) {
        issue("urlAuthHeader", "Use the form Name: value on one line, such as Authorization: Bearer <token>.");
      } else if (REFUSED_HEADERS.has(value.urlAuthHeader.slice(0, value.urlAuthHeader.indexOf(":")).toLowerCase())) {
        issue("urlAuthHeader", "That header cannot be set. Use another header name.");
      }
    }
  });
}

export const createSourceSchema = sourceRules();

/** The rules for editing one stored source. */
export function editSourceSchema(source: SpecSource) {
  return sourceRules(source);
}

export const EMPTY_SOURCE_VALUES: SourceFormValues = {
  name: "",
  slug: "",
  kind: "REPO_FILE",
  specPath: "",
  url: "",
  packageSuffix: "",
  urlAuthHeader: null,
};

/** The form's starting values for an existing source. The stored header is never filled in. */
export function sourceToValues(source: SpecSource): SourceFormValues {
  return {
    name: source.name,
    slug: source.slug,
    kind: source.kind,
    specPath: source.specPath ?? "",
    url: source.url ?? "",
    packageSuffix: source.packageSuffix ?? "",
    urlAuthHeader: null,
  };
}

/** The POST body. Only the chosen kind's fields are sent, and an empty suffix or header is left out. */
export function toCreateRequest(values: SourceFormValues): CreateSpecSourceRequest {
  const common = {
    name: values.name,
    slug: values.slug,
    ...(values.packageSuffix === "" ? {} : { packageSuffix: values.packageSuffix }),
  };
  if (values.kind === "URL") {
    return {
      ...common,
      kind: "URL",
      url: values.url,
      ...(values.urlAuthHeader ? { urlAuthHeader: values.urlAuthHeader } : {}),
    };
  }
  return { ...common, kind: "REPO_FILE", specPath: values.specPath };
}

/**
 * The PATCH body. Slug and kind are never sent. The suffix is always sent, so "" clears it. The path or URL is sent
 * only when it changed. The header is null when it was not replaced, which keeps the stored one.
 */
export function toUpdateRequest(values: SourceFormValues, source: SpecSource): UpdateSpecSourceRequest {
  const common = { name: values.name, packageSuffix: values.packageSuffix };
  if (source.kind === "URL") {
    const url = values.url === (source.url ?? "") ? {} : { url: values.url };
    return { ...common, ...url, urlAuthHeader: values.urlAuthHeader };
  }
  const specPath = values.specPath === (source.specPath ?? "") ? {} : { specPath: values.specPath };
  return { ...common, ...specPath };
}
