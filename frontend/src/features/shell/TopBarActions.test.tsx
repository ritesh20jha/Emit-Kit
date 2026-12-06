import { screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { defaultMe } from "@/test/msw/handlers/me";
import { renderWithProviders } from "@/test/render";
import { ThemeProvider } from "@/ui";
import { TopBar } from "./TopBar";

describe("TopBar actions slot", () => {
  it("renders the actions slot content before the theme menu", async () => {
    renderWithProviders(
      <ThemeProvider>
        <TopBar user={defaultMe} actions={<button type="button">Bell</button>} />
      </ThemeProvider>,
      { route: "/" },
    );

    const bell = await screen.findByRole("button", { name: "Bell" });
    const slot = document.querySelector<HTMLElement>('[data-slot="top-bar-actions"]');
    expect(slot).toContainElement(bell);
    const themeMenu = screen.getByRole("button", { name: "Theme: System" });
    expect(bell.compareDocumentPosition(themeMenu) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it("renders no slot when actions is undefined", async () => {
    renderWithProviders(
      <ThemeProvider>
        <TopBar user={defaultMe} />
      </ThemeProvider>,
      { route: "/" },
    );

    await screen.findByRole("button", { name: "Theme: System" });
    expect(document.querySelector('[data-slot="top-bar-actions"]')).toBeNull();
  });
});
