import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { DatasetsView, StatisticsView } from "./DataViews";
import { exportMarkdown } from "./exportMarkdown";
import { readPayload } from "./payload";

const DATASETS = {
  summary: "s", claims: [], limitations: [], comparison: "Prefer the open one.",
  datasets: [
    { name: "Rice leaves", repository: "zenodo", identifier: "10.5281/zenodo.1", url: "https://zenodo.org/records/1",
      size: "2 GB", modality: "image", licence: "cc-by-4.0", access_conditions: "open", suitability: "Field photos.",
      unknown_fields: [], constraint_notes: [] },
    { name: "Survey", repository: "datacite", identifier: "10.1234/x", size: "UNKNOWN", modality: "tabular",
      licence: "UNKNOWN", access_conditions: "UNKNOWN", suitability: "Plot data.",
      unknown_fields: ["licence", "size", "access_conditions"],
      constraint_notes: ["Licence unknown: cannot confirm it is among the requested licences (cc-by-4.0)."] },
  ],
};

const STATS = {
  summary: "s", claims: [], limitations: [], interpretation: "B yields more than A in this data.",
  test_recommendation: { test: "Welch's t-test", rationale: "Two groups, unequal variances.", alternatives: ["Mann-Whitney U"],
                         assumptions: [{ assumption: "Normality", status: "MET", evidence: "c2" },
                                       { assumption: "Independence", status: "UNCHECKED", evidence: null }] },
  computed_results: [
    { function: "welch_t_test", tool_call_id: "c1", parameters: {}, warnings: ["at least one group has fewer than 30 values"],
      result: { statistic: -7.12407, p_value: 1.9e-6, groups: [{ group: "A", n: 8, mean: 4.25 }, { group: "B", n: 8, mean: 5.1625 }] } },
  ],
  multiple_comparisons_note: "2 hypothesis tests were run without a correction.",
  chart_spec: { $schema: "https://vega.github.io/schema/vega-lite/v6.json", title: "Mean yield by variety", mark: "bar",
                encoding: { x: { field: "variety", type: "nominal" }, y: { field: "mean_yield", type: "quantitative", title: "mean of yield" } },
                data: { values: [{ variety: "A", mean_yield: 4.25 }, { variety: "B", mean_yield: 5.1625 }] } },
};

describe("DatasetsView", () => {
  it("shows copied record fields, marks unknowns and the constraint notes", () => {
    render(<DatasetsView raw={DATASETS} />);
    expect(screen.getByRole("link", { name: "Rice leaves" })).toHaveAttribute("href", "https://zenodo.org/records/1");
    const items = within(screen.getByRole("region", { name: "Datasets" })).getAllByRole("listitem");
    expect(items[0]).toHaveTextContent("cc-by-4.0");
    expect(within(items[1]).getAllByText("Unknown")).toHaveLength(3);
    expect(items[1]).toHaveTextContent("Licence unknown");
    expect(screen.getByText(/not legal advice/)).toBeInTheDocument();
  });
});

describe("StatisticsView", () => {
  it("shows the test, assumption statuses, warnings, the note and a chart with a table", async () => {
    render(<StatisticsView raw={STATS} />);
    expect(screen.getByText("Welch's t-test", { selector: "p" })).toBeInTheDocument();
    expect(screen.getByText("Not checked")).toBeInTheDocument();
    expect(screen.getByText(/fewer than 30 values/)).toBeInTheDocument();
    expect(screen.getByText(/without a correction/)).toBeInTheDocument();
    const chart = screen.getByRole("img", { name: /mean of yield by variety/ });
    expect(chart.querySelectorAll("path")).toHaveLength(2);
    expect(chart.querySelector("path title")?.textContent).toBe("variety: A, mean of yield: 4.25");
    await userEvent.click(screen.getByText("Show the values as a table"));
    expect(screen.getAllByRole("cell", { name: "5.1625" }).length).toBeGreaterThan(0);
    await userEvent.click(screen.getByText("Welch's t-test", { selector: "span" }));
    expect(screen.getByRole("cell", { name: "-7.12407" })).toBeInTheDocument();
    expect(screen.getAllByRole("cell", { name: "5.1625" })).toHaveLength(2);   // chart table and group means
  });

  it("draws nothing for a chart outside the subset", () => {
    render(<StatisticsView raw={{ ...STATS, chart_spec: { mark: "arc", encoding: {}, data: { url: "https://x" } } }} />);
    expect(screen.queryByRole("img")).not.toBeInTheDocument();
  });
});

describe("export", () => {
  it("includes the datasets table and the computed results", () => {
    const md = exportMarkdown("T", readPayload(DATASETS), new Map(), false, "dataset-discovery/1");
    expect(md).toContain("| [Rice leaves](https://zenodo.org/records/1) | zenodo: 10.5281/zenodo.1 | cc-by-4.0 | open | 2 GB | image |");
    expect(md).toContain("- Licence unknown");
    const stats = exportMarkdown("T", readPayload(STATS), new Map(), false, "statistical-analysis/1");
    expect(stats).toContain("| Normality | MET | c2 |");
    expect(stats).toContain("- **welch_t_test** (c1): `{\"statistic\":-7.12407");
    expect(stats).toContain("## Interpretation\n\nB yields more than A in this data.");
  });
});
