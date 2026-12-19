import type { Context } from "hono";
import type { StatusCode } from "hono/utils/http-status";
import AjvModule from "ajv";
import addFormatsModule from "ajv-formats";
import examples from "./examples.json" with { type: "json" };
import schemas from "./schemas.json" with { type: "json" };

const Ajv = AjvModule.default;
const ajv = new Ajv({ allErrors: true, strict: false, logger: false });
addFormatsModule.default(ajv);

const validators = new Map(
  Object.entries(schemas as unknown as Record<string, { required: boolean; schema: object }>).map(
    ([id, entry]) => [id, { required: entry.required, validate: ajv.compile(entry.schema) }] as const,
  ),
);
const table = examples as unknown as Record<string, { status: number; body: unknown }>;

export async function respond(c: Context, operationId: string): Promise<Response> {
  const check = validators.get(operationId);
  if (check) {
    const text = await c.req.text();
    let body: unknown;
    let parsed = true;
    if (text.length === 0) {
      parsed = !check.required;
    } else {
      try {
        body = JSON.parse(text);
      } catch {
        parsed = false;
      }
    }
    if (!parsed || (text.length > 0 && !check.validate(body))) {
      const errors = (check.validate.errors ?? []).map((e) => ({ path: e.instancePath, message: e.message }));
      const problem = {
        type: "about:blank",
        title: "Bad Request",
        status: 400,
        errors: parsed ? errors : [{ path: "", message: "body is missing or not valid JSON" }],
      };
      return c.body(JSON.stringify(problem), 400, { "Content-Type": "application/problem+json" });
    }
  }
  const example = table[operationId] ?? { status: 200, body: null };
  const status = example.status as StatusCode;
  if (example.body === null || status === 204 || status === 205) {
    return c.body(null, status);
  }
  return c.body(JSON.stringify(example.body), status, { "Content-Type": "application/json" });
}
