import type { Hono } from "hono";
import { respond } from "./validate.js";

export function registerRoutes(app: Hono): void {
  app.on("GET", "/class", (c) => respond(c, "class"));
  app.on("POST", "/delete", (c) => respond(c, "delete"));
  app.on("GET", "/import", (c) => respond(c, "import"));
  app.on("GET", "/default", (c) => respond(c, "default"));
  app.on("GET", "/items/:in", (c) => respond(c, "getItemIn"));
}
