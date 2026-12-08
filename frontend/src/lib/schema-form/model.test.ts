import { readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { buildInput, documentIds, fieldsOf, initialValues, mainField, valuesFromInput, type JsonSchema } from "./model";

/** The real input schemas the agents publish (contracts/agents/<id>/1/input.schema.json). */
const schema = (agent: string): JsonSchema =>
  JSON.parse(readFileSync(join(__dirname, "../../../../contracts/agents", agent, "1/input.schema.json"), "utf8"));

describe("schema form model", () => {
  it("describes the literature review form: question first, a document picker, defaults kept", () => {
    const fields = fieldsOf(schema("literature-review"));
    const byName = Object.fromEntries(fields.map((f) => [f.name, f]));
    expect(mainField(fields)?.name).toBe("question");
    expect(byName.question).toMatchObject({ kind: "text", required: true, minLength: 10, multiline: true });
    expect(byName.document_ids).toMatchObject({ kind: "documents", required: true, minItems: 1, maxItems: 30 });
    expect(byName.dimensions).toMatchObject({ kind: "list", required: false });
    expect(initialValues(fields).dimensions).toBe("methodology\ndataset\nresults\nlimitations");
  });

  it("reports what is missing and builds the input the agent accepts", () => {
    const fields = fieldsOf(schema("literature-review"));
    const empty = buildInput(fields, initialValues(fields));
    expect(empty.errors).toEqual({ question: "Required.", document_ids: "Choose at least 1 document." });
    const values = { ...initialValues(fields), question: "  How do the methods compare?  ", document_ids: ["d1", "d2"],
                     dimensions: "methods\n\n results " };
    const built = buildInput(fields, values);
    expect(built.errors).toEqual({});
    expect(built.input).toEqual({ question: "How do the methods compare?", document_ids: ["d1", "d2"],
                                  dimensions: ["methods", "results"] });
    expect(documentIds(fields, values)).toEqual(["d1", "d2"]);
  });

  it("handles optional numbers and booleans of the discovery form, with their ranges", () => {
    const fields = fieldsOf(schema("research-discovery"));
    const byName = Object.fromEntries(fields.map((f) => [f.name, f]));
    expect(byName.from_year).toMatchObject({ kind: "number", integer: true, minimum: 1900, maximum: 2100 });
    expect(byName.open_access_only).toMatchObject({ kind: "boolean" });
    expect(byName.query).toMatchObject({ kind: "text", multiline: false, maxLength: 500 });
    const v = initialValues(fields);
    expect(v.max_results).toBe("25");
    const bad = buildInput(fields, { ...v, from_year: "1850", max_results: "2.5", query: "ok" });
    expect(bad.errors).toEqual({ from_year: "Enter 1900 or more.", max_results: "Enter a whole number.",
                                 query: "Write at least 3 characters." });
    const good = buildInput(fields, { ...v, topic: "Rice blast", from_year: "2020" });
    expect(good.input).toEqual({ topic: "Rice blast", from_year: 2020, max_results: 25, open_access_only: false });
  });

  it("follows $ref to enums, nested objects and lists of objects", () => {
    const writing = Object.fromEntries(fieldsOf(schema("academic-writing")).map((f) => [f.name, f]));
    expect(writing.section_type).toMatchObject({ kind: "enum", required: true });
    expect(writing.section_type.options).toContain("LITERATURE_REVIEW");

    const hypothesis = fieldsOf(schema("question-hypothesis"));
    const constraints = hypothesis.find((f) => f.name === "constraints")!;
    expect(constraints.kind).toBe("object");
    expect(constraints.fields?.map((f) => f.name)).toEqual(["data", "resources", "time"]);
    const built = buildInput(hypothesis, { ...initialValues(hypothesis), topic: "Blast", constraints: { time: "6 months" } });
    expect(built.input).toEqual({ topic: "Blast", constraints: { time: "6 months" } });

    const stats = fieldsOf(schema("statistical-analysis"));
    const variables = stats.find((f) => f.name === "variables")!;
    expect(variables.kind).toBe("objectList");
    const v = initialValues(stats);
    expect(v.variables).toHaveLength(1);
    const errors = buildInput(stats, { ...v, question: "Does treatment matter?", design: "RCT" }).errors;
    expect(errors["variables.0.name"]).toBe("Required.");
    expect(errors["variables.0.role"]).toBe("Required.");
  });

  it("parses free-form JSON and explains bad JSON", () => {
    const stats = fieldsOf(schema("statistical-analysis"));
    expect(stats.find((f) => f.name === "summary_statistics")?.kind).toBe("json");
    const base = { ...initialValues(stats), question: "Does treatment matter?", design: "RCT",
                   variables: [{ name: "yield", type: "CONTINUOUS", role: "OUTCOME" }] };
    expect(buildInput(stats, { ...base, summary_statistics: "{bad" }).errors.summary_statistics)
      .toBe("This is not valid JSON.");
    expect(buildInput(stats, { ...base, summary_statistics: '{"n": 40}' }).input.summary_statistics).toEqual({ n: 40 });
  });
});

describe("values from an existing input", () => {
  it("loads a proposed input into the form and builds the same input back", () => {
    const fields = fieldsOf(schema("research-discovery"));
    const proposed = { query: "rice blast field images", from_year: 2020, open_access_only: true,
                       include_criteria: ["field trials", "deep learning"] };
    const values = valuesFromInput(fields, proposed);
    expect(values.query).toBe("rice blast field images");
    expect(values.from_year).toBe("2020");
    expect(values.include_criteria).toBe("field trials\ndeep learning");
    expect(buildInput(fields, values).input).toEqual({ ...proposed, max_results: 25 });
  });

  it("offers a data file picker for data_file_id", () => {
    const fields = fieldsOf({ type: "object", required: ["question"], properties: {
      question: { type: "string" }, data_file_id: { anyOf: [{ type: "string" }, { type: "null" }], default: null } } });
    const f = fields.find((x) => x.name === "data_file_id");
    expect(f).toMatchObject({ kind: "dataFile", required: false });
    expect(buildInput(fields, { ...initialValues(fields), question: "q", data_file_id: "f1" }).input)
      .toEqual({ question: "q", data_file_id: "f1" });
    expect(buildInput(fields, { ...initialValues(fields), question: "q" }).input).toEqual({ question: "q" });
  });

  it("offers a source picker for allowed_source_ids and leaves it out when nothing is chosen", () => {
    const fields = fieldsOf({ type: "object", required: ["section_type"], properties: {
      section_type: { type: "string", enum: ["ABSTRACT"] },
      allowed_source_ids: { type: "array", items: { type: "string" }, maxItems: 200 } } });
    const f = fields.find((x) => x.name === "allowed_source_ids");
    expect(f).toMatchObject({ kind: "sources", required: false });
    expect(buildInput(fields, { ...initialValues(fields), section_type: "ABSTRACT" }).input).toEqual({ section_type: "ABSTRACT" });
    expect(buildInput(fields, { ...initialValues(fields), section_type: "ABSTRACT", allowed_source_ids: ["s1"] }).input)
      .toEqual({ section_type: "ABSTRACT", allowed_source_ids: ["s1"] });
    expect(valuesFromInput(fields, { allowed_source_ids: ["s2"] }).allowed_source_ids).toEqual(["s2"]);
  });

  it("labels a field by its name, not by the title of the type it refers to", () => {
    const fields = fieldsOf({ type: "object", required: ["section_type"], properties: {
      section_type: { $ref: "#/$defs/SectionType" } },
      $defs: { SectionType: { title: "SectionType", type: "string", enum: ["ABSTRACT", "RESULTS"] } } });
    expect(fields[0]).toMatchObject({ label: "Section type", kind: "enum", options: ["ABSTRACT", "RESULTS"] });
  });
});
