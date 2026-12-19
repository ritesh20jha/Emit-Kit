import type { Hono } from "hono";
import { respond } from "./validate.js";

export function registerRoutes(app: Hono): void {
  app.on("POST", "/pets", (c) => respond(c, "createPet"));
  app.on("GET", "/shapes", (c) => respond(c, "listShapes"));
  app.on("GET", "/kittens", (c) => respond(c, "getKitten"));
  app.on("GET", "/owners", (c) => respond(c, "getOwner"));
}
