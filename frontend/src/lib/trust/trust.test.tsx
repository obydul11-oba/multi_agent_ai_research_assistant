import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { ClaimTypeBadge } from "./claims";
import { ExternalLink, safeHost } from "./ExternalLink";
import { locate, SafeMarkdown } from "./SafeMarkdown";

describe("SafeMarkdown", () => {
  it("never loads images and names them instead", () => {
    const { container } = render(<SafeMarkdown text={"See ![a chart](https://evil.example/x.png) here"} />);
    expect(container.querySelector("img")).toBeNull();
    expect(screen.getByText(/\[image not loaded: a chart\]/)).toBeInTheDocument();
  });

  it("renders raw HTML as text, not markup", () => {
    const { container } = render(<SafeMarkdown text={"<script>alert(1)</script><b onclick=x>hi</b>"} />);
    expect(container.querySelector("script, b[onclick]")).toBeNull();
    expect(container.textContent).toContain("<script>alert(1)</script>");
  });

  it("shows the domain of every link and drops script links", () => {
    const { container } = render(<SafeMarkdown text={"[paper](https://doi.org/10.1/x) and [bad](javascript:alert(1))"} />);
    const links = container.querySelectorAll("a");
    expect(links).toHaveLength(1);
    expect(links[0]).toHaveAttribute("rel", expect.stringContaining("noopener"));
    expect(links[0].textContent).toContain("(doi.org)");
  });
});

describe("ExternalLink", () => {
  it("accepts http(s) only", () => {
    expect(safeHost("https://a.org/x")).toBe("a.org");
    expect(safeHost("javascript:alert(1)")).toBeNull();
    expect(safeHost("data:text/html,x")).toBeNull();
    render(<ExternalLink href="ftp://x.org">file</ExternalLink>);
    expect(screen.queryByRole("link")).toBeNull();
  });
});

describe("locate", () => {
  it("finds a quote across line breaks and case", () => {
    expect(locate("The yield rose\nby 12 percent in 2020.", "yield rose by 12")).toEqual(
      ["The ", "yield rose\nby 12", " percent in 2020."]);
    expect(locate("abc", "zzz")).toBeNull();
  });
});

describe("ClaimTypeBadge", () => {
  it("states the type in words, not colour alone", () => {
    render(<ClaimTypeBadge type="UNVERIFIED" />);
    expect(screen.getByText("Unverified")).toBeInTheDocument();
  });
});
