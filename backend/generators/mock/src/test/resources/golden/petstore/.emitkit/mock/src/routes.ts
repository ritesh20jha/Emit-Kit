import type { Hono } from "hono";
import { respond } from "./validate.js";

export function registerRoutes(app: Hono): void {
  app.on("GET", "/pets", (c) => respond(c, "listPets"));
  app.on("POST", "/pets", (c) => respond(c, "createPet"));
  app.on("GET", "/pets/:petId", (c) => respond(c, "getPetById"));
}
