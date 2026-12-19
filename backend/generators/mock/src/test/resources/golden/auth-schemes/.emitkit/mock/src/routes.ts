import type { Hono } from "hono";
import { respond } from "./validate.js";

export function registerRoutes(app: Hono): void {
  app.on("GET", "/header-key", (c) => respond(c, "getWithHeaderKey"));
  app.on("GET", "/query-key", (c) => respond(c, "getWithQueryKey"));
  app.on("GET", "/basic", (c) => respond(c, "getWithBasic"));
  app.on("GET", "/oauth", (c) => respond(c, "getWithOAuth"));
  app.on("GET", "/public", (c) => respond(c, "getPublic"));
  app.on("GET", "/inherited", (c) => respond(c, "getInherited"));
}
