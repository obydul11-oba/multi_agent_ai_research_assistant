import { render, screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { MethodologyView, QuestionsAndHypotheses } from "./DesignViews";

const QH = {
  questions: [{ question: "How accurate is detection in the field?", clarity_assessment: "Clear.", scope_assessment: "Narrow.",
                refines_draft: true }],
  objectives: ["Measure accuracy."],
  hypotheses: [
    { statement: "Field accuracy is lower.", independent_variables: ["setting"], dependent_variables: ["accuracy"],
      control_variables: [], direction: "NEGATIVE", null_hypothesis: "No difference.",
      falsification_test: "Refuted if field accuracy is not lower by 5 percent.", flags: [] },
    { statement: "Drones raise accuracy and cut time.", independent_variables: ["method"],
      dependent_variables: ["accuracy", "time"], control_variables: [], direction: "POSITIVE",
      null_hypothesis: "Drones raise accuracy and cut time.", falsification_test: "Try it.",
      flags: ["COMPOUND", "FALSIFICATION_VAGUE"] }],
};

describe("QuestionsAndHypotheses", () => {
  it("labels every hypothesis as a hypothesis and explains the platform's flags", () => {
    render(<QuestionsAndHypotheses raw={QH} />);
    expect(screen.getByText("Refines your draft question.")).toBeInTheDocument();
    const items = within(screen.getByRole("region", { name: "Hypotheses" })).getAllByRole("listitem");
    expect(items[0]).toHaveTextContent("Hypothesis");
    expect(items[0]).not.toHaveTextContent("Platform checks");
    expect(items[1]).toHaveTextContent("May be compound");
    expect(items[1]).toHaveTextContent("names no concrete observation");
    expect(screen.getByText(/never become supported findings/)).toBeInTheDocument();
  });
});

describe("MethodologyView", () => {
  const base = {
    recommended_design: { approach: "QUANTITATIVE", design: "Controlled comparison", rationale: "Measures it." },
    alternatives: [{ approach: "MIXED", design: "Survey with interviews", trade_offs: "Slower, explains causes." }],
    framework: "Diagnostic accuracy", procedure: ["Collect", "Label"], evaluation_strategy: "95% CIs",
    validity_threats: [{ threat: "Label noise", mitigation: "Two labellers" }],
  };

  it("shows the ethics warning first when approval is likely", () => {
    render(<MethodologyView raw={{ ...base, ethics_review_likely: true,
      ethics_notes: ["Platform check: the study appears to involve human participants (interviews)."] }} />);
    expect(screen.getByRole("status")).toHaveTextContent("Ethics approval is likely to be needed");
    expect(screen.getByRole("status")).toHaveTextContent("human participants (interviews)");
    expect(within(screen.getByRole("region", { name: "Alternatives" })).getByText(/Slower, explains causes/)).toBeInTheDocument();
    expect(screen.getByRole("cell", { name: "Label noise" })).toBeInTheDocument();
  });

  it("shows no warning when approval is not likely", () => {
    render(<MethodologyView raw={{ ...base, ethics_review_likely: false, ethics_notes: [] }} />);
    expect(screen.queryByText("Ethics approval is likely to be needed")).toBeNull();
  });
});
