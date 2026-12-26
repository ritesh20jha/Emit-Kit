import type { ZodType } from "zod";
import { describe, expect, test } from "vitest";
import { defaultSource, urlSource } from "@/test/msw/handlers/spec-sources";
import {
  createSourceSchema,
  EMPTY_SOURCE_VALUES,
  editSourceSchema,
  type SourceFormValues,
  sourceToValues,
  toCreateRequest,
  toUpdateRequest,
} from "./sources-schemas";

const repoValues: SourceFormValues = {
  ...EMPTY_SOURCE_VALUES,
  name: "Billing",
  slug: "billing",
  kind: "REPO_FILE",
  specPath: "openapi/billing.yaml",
};

const urlValues: SourceFormValues = {
  ...EMPTY_SOURCE_VALUES,
  name: "Billing API",
  slug: "billing-api",
  kind: "URL",
  url: "https://api.example.test/openapi.yaml",
};

/** The problems a schema finds, as "field: message" pairs. An empty list means the values pass. */
function problems(schema: ZodType, values: unknown): string[] {
  const result = schema.safeParse(values);
  return result.success ? [] : result.error.issues.map((issue) => `${issue.path.join(".")}: ${issue.message}`);
}

describe("create rules", () => {
  test("a repository file and a URL source both pass", () => {
    expect(problems(createSourceSchema, repoValues)).toEqual([]);
    expect(problems(createSourceSchema, urlValues)).toEqual([]);
  });

  test("the slug takes lowercase letters, digits and hyphens, up to 40 characters", () => {
    expect(problems(createSourceSchema, { ...repoValues, slug: "a".repeat(40) })).toEqual([]);
    expect(problems(createSourceSchema, { ...repoValues, slug: "Upper_Case" })).toEqual([
      expect.stringMatching(/^slug: /),
    ]);
    expect(problems(createSourceSchema, { ...repoValues, slug: "a".repeat(41) })).toEqual([
      expect.stringMatching(/^slug: /),
    ]);
    expect(problems(createSourceSchema, { ...repoValues, slug: "-billing" })).toEqual([
      expect.stringMatching(/^slug: /),
    ]);
  });

  test("the slug default is reserved", () => {
    expect(problems(createSourceSchema, { ...repoValues, slug: "default" })).toEqual([
      "slug: default is reserved for the default source.",
    ]);
  });

  test("the path, URL, slug and suffix are trimmed, and the header is kept as typed", () => {
    const repo = createSourceSchema.parse({ ...repoValues, slug: " billing ", specPath: " openapi/x.yaml ", packageSuffix: " billing " });
    expect(repo).toMatchObject({ slug: "billing", specPath: "openapi/x.yaml", packageSuffix: "billing" });
    const url = createSourceSchema.parse({ ...urlValues, url: " https://api.example.test/openapi.yaml ", urlAuthHeader: "X-Api-Key: k " });
    expect(url).toMatchObject({ url: "https://api.example.test/openapi.yaml", urlAuthHeader: "X-Api-Key: k " });
  });

  test("the name is trimmed and must be 1 to 100 characters", () => {
    const parsed = createSourceSchema.parse({ ...repoValues, name: "  Billing  " });
    expect(parsed.name).toBe("Billing");
    expect(problems(createSourceSchema, { ...repoValues, name: "   " })).toEqual([
      "name: Enter a name.",
    ]);
    expect(problems(createSourceSchema, { ...repoValues, name: "n".repeat(101) })).toEqual([
      "name: Use at most 100 characters.",
    ]);
  });

  test("the package suffix is empty or lowercase letters, digits and hyphens, up to 30", () => {
    expect(problems(createSourceSchema, { ...repoValues, packageSuffix: "" })).toEqual([]);
    expect(problems(createSourceSchema, { ...repoValues, packageSuffix: "billing-v2" })).toEqual([]);
    expect(problems(createSourceSchema, { ...repoValues, packageSuffix: "billing team" })).toEqual([
      expect.stringMatching(/^packageSuffix: /),
    ]);
    expect(problems(createSourceSchema, { ...repoValues, packageSuffix: "Billing" })).toEqual([
      expect.stringMatching(/^packageSuffix: /),
    ]);
    expect(problems(createSourceSchema, { ...repoValues, packageSuffix: "a".repeat(31) })).toEqual([
      expect.stringMatching(/^packageSuffix: /),
    ]);
  });

  test("the spec path needs a .yaml, .yml or .json extension in any case, with no empty, '.' or '..' part", () => {
    expect(problems(createSourceSchema, { ...repoValues, specPath: "openapi/Billing.YAML" })).toEqual([]);
    expect(problems(createSourceSchema, { ...repoValues, specPath: "openapi/billing.json" })).toEqual([]);
    expect(problems(createSourceSchema, { ...repoValues, specPath: "openapi/billing.txt" })).toEqual([
      "specPath: Use a .yaml, .yml or .json file.",
    ]);
    expect(problems(createSourceSchema, { ...repoValues, specPath: "" })).toEqual([
      "specPath: Enter the path to the spec file.",
    ]);
    expect(problems(createSourceSchema, { ...repoValues, specPath: "/openapi/billing.yaml" })).toEqual([
      "specPath: Use a relative path with no empty, '.' or '..' parts.",
    ]);
    expect(problems(createSourceSchema, { ...repoValues, specPath: "openapi/../billing.yaml" })).toEqual([
      "specPath: Use a relative path with no empty, '.' or '..' parts.",
    ]);
    expect(problems(createSourceSchema, { ...repoValues, specPath: `${"a".repeat(252)}.yaml` })).toEqual([
      "specPath: Use at most 255 characters.",
    ]);
  });

  test("the URL starts with https://, has a host and no user info, and is at most 2048 characters", () => {
    expect(problems(createSourceSchema, { ...urlValues, url: "http://api.example.test/a.yaml" })).toEqual([
      "url: Start the URL with https://.",
    ]);
    expect(problems(createSourceSchema, { ...urlValues, url: "" })).toEqual(["url: Enter the spec URL."]);
    expect(problems(createSourceSchema, { ...urlValues, url: "https://" })).toEqual(["url: Enter a valid URL."]);
    expect(problems(createSourceSchema, { ...urlValues, url: "https://user:secret@api.example.test/a.yaml" })).toEqual([
      "url: Remove the user name and password from the URL.",
    ]);
    expect(problems(createSourceSchema, { ...urlValues, url: "https://api.example.test/a b.yaml" })).toEqual([
      "url: The URL must not contain spaces.",
    ]);
    const long = `https://api.example.test/${"a".repeat(2049)}`;
    expect(problems(createSourceSchema, { ...urlValues, url: long })).toEqual(["url: Use at most 2048 characters."]);
  });

  test("the auth header is one 'Name: value' line of at most 1024 characters", () => {
    const header = (urlAuthHeader: string) => problems(createSourceSchema, { ...urlValues, urlAuthHeader });
    expect(header("Authorization: Bearer abc.def")).toEqual([]);
    expect(header("X-Api-Key:abc")).toEqual([]);
    expect(header("Authorization Bearer abc")).toEqual([expect.stringMatching(/^urlAuthHeader: /)]);
    expect(header("Authorization:")).toEqual([expect.stringMatching(/^urlAuthHeader: /)]);
    expect(header("Bad Name: value")).toEqual([expect.stringMatching(/^urlAuthHeader: /)]);
    expect(header("Authorization: Bearer abc\nX-Extra: 1")).toEqual([expect.stringMatching(/^urlAuthHeader: /)]);
    expect(header(`X-Long: ${"a".repeat(1100)}`)).toEqual(["urlAuthHeader: Use at most 1024 characters."]);
  });

  test("the message for a bad header never repeats the value", () => {
    const [message] = problems(createSourceSchema, { ...urlValues, urlAuthHeader: "s3cret-token" });
    expect(message).not.toContain("s3cret-token");
  });

  test("a header the server refuses to send is rejected, whatever its case, and the message never repeats the value", () => {
    const refused = ["Host: evil.test", "content-length: 5", "TRANSFER-ENCODING: chunked", "Connection: close", "cookie: a=s3cret-token", "Proxy-Authorization: Basic s3cret-token"];
    for (const line of refused) {
      const [message] = problems(createSourceSchema, { ...urlValues, urlAuthHeader: line });
      expect(message, line).toMatch(/^urlAuthHeader: That header cannot be set/);
      expect(message, line).not.toContain("s3cret-token");
    }
    expect(problems(createSourceSchema, { ...urlValues, urlAuthHeader: "X-Host-Hint: a" })).toEqual([]);
  });

  test("the fields of the other kind are neither validated nor needed", () => {
    expect(problems(createSourceSchema, { ...repoValues, url: "http://not-checked", urlAuthHeader: "bad" })).toEqual([]);
    expect(problems(createSourceSchema, { ...urlValues, specPath: "not-checked.txt" })).toEqual([]);
    expect(problems(createSourceSchema, { ...urlValues, urlAuthHeader: null })).toEqual([]);
  });
});

describe("edit rules", () => {
  test("the slug is not checked, so the default source's own slug passes", () => {
    expect(problems(editSourceSchema(defaultSource), { ...repoValues, slug: "default" })).toEqual([]);
    expect(problems(editSourceSchema(defaultSource), { ...repoValues, slug: "Upper_Case" })).toEqual([]);
  });

  test("the other rules still apply", () => {
    expect(problems(editSourceSchema(defaultSource), { ...repoValues, name: "" })).toEqual(["name: Enter a name."]);
    expect(problems(editSourceSchema(urlSource), { ...urlValues, url: "http://api.example.test/a.yaml" })).toEqual([
      "url: Start the URL with https://.",
    ]);
  });

  test("a path or URL that is unchanged is not checked, so a stored value the rules refuse still saves", () => {
    const legacy = { ...defaultSource, specPath: "api/openapi" };
    expect(problems(editSourceSchema(legacy), sourceToValues(legacy))).toEqual([]);
    const devUrl = { ...urlSource, url: "http://dev.example.test/openapi.yaml" };
    expect(problems(editSourceSchema(devUrl), sourceToValues(devUrl))).toEqual([]);
  });

  test("a changed path or URL is checked again", () => {
    expect(problems(editSourceSchema(defaultSource), { ...repoValues, specPath: "openapi/billing.txt" })).toEqual([
      "specPath: Use a .yaml, .yml or .json file.",
    ]);
    expect(problems(editSourceSchema(urlSource), { ...urlValues, url: "http://api.example.test/a.yaml" })).toEqual([
      "url: Start the URL with https://.",
    ]);
  });
});

describe("request builders", () => {
  test("a create request for a repository file has no URL fields and no empty suffix", () => {
    expect(toCreateRequest(repoValues)).toStrictEqual({
      name: "Billing",
      slug: "billing",
      kind: "REPO_FILE",
      specPath: "openapi/billing.yaml",
    });
  });

  test("a create request for a repository file keeps a typed suffix and drops a hidden URL", () => {
    const body = toCreateRequest({ ...repoValues, packageSuffix: "billing", url: "https://hidden.example.test/x.yaml" });
    expect(body).toStrictEqual({
      name: "Billing",
      slug: "billing",
      kind: "REPO_FILE",
      specPath: "openapi/billing.yaml",
      packageSuffix: "billing",
    });
  });

  test("a create request for a URL sends the header only when one was typed", () => {
    expect(toCreateRequest(urlValues)).toStrictEqual({
      name: "Billing API",
      slug: "billing-api",
      kind: "URL",
      url: "https://api.example.test/openapi.yaml",
    });
    expect(toCreateRequest({ ...urlValues, urlAuthHeader: "Authorization: Bearer abc" })).toStrictEqual({
      name: "Billing API",
      slug: "billing-api",
      kind: "URL",
      url: "https://api.example.test/openapi.yaml",
      urlAuthHeader: "Authorization: Bearer abc",
    });
  });

  test("a create request for a URL drops a hidden spec path", () => {
    expect(toCreateRequest({ ...urlValues, specPath: "hidden.yaml" })).not.toHaveProperty("specPath");
  });

  test("an edit of a repository file sends name and suffix, and the path only when it changed", () => {
    const source = { ...defaultSource };
    const values = { ...sourceToValues(source), name: "Main", packageSuffix: "" };
    expect(toUpdateRequest(values, source)).toStrictEqual({ name: "Main", packageSuffix: "" });
    expect(toUpdateRequest({ ...values, specPath: "openapi/next.yaml" }, source)).toStrictEqual({
      name: "Main",
      packageSuffix: "",
      specPath: "openapi/next.yaml",
    });
  });

  test("an edit of a URL source sends a null header when none was typed, meaning keep", () => {
    const values = sourceToValues(urlSource);
    expect(toUpdateRequest(values, urlSource)).toStrictEqual({
      name: "Billing",
      packageSuffix: "billing",
      urlAuthHeader: null,
    });
  });

  test("an edit of a URL source sends the typed header line", () => {
    const values = { ...sourceToValues(urlSource), urlAuthHeader: "X-Api-Key: k1" };
    expect(toUpdateRequest(values, urlSource)).toStrictEqual({
      name: "Billing",
      packageSuffix: "billing",
      urlAuthHeader: "X-Api-Key: k1",
    });
  });

  test("an edit of a URL source sends the URL only when it changed", () => {
    const values = { ...sourceToValues(urlSource), url: "https://api.example.test/other.yaml" };
    expect(toUpdateRequest(values, urlSource)).toStrictEqual({
      name: "Billing",
      packageSuffix: "billing",
      url: "https://api.example.test/other.yaml",
      urlAuthHeader: null,
    });
  });

  test("an edit of a repository file drops hidden URL values", () => {
    const values = { ...sourceToValues(defaultSource), url: "https://hidden.example.test/x.yaml", urlAuthHeader: "A: b" };
    expect(toUpdateRequest(values, defaultSource)).not.toHaveProperty("url");
    expect(toUpdateRequest(values, defaultSource)).not.toHaveProperty("urlAuthHeader");
  });
});
