/** A small valid text PDF (Helvetica lines, one page each), as in backend/agent-runtime/tests/pdfgen.py. */
export function buildPdf(pages: string[][], title: string): Buffer {
  const esc = (t: string) => t.replace(/\\/g, "\\\\").replace(/\(/g, "\\(").replace(/\)/g, "\\)");
  const objects: string[] = ["", "", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"];
  const add = (body: string) => objects.push(body);
  const pageIds: number[] = [];
  for (const lines of pages) {
    let y = 760;
    const stream = lines.map((line) => {
      y -= 15;
      return `BT /F1 10 Tf 56 ${y.toFixed(1)} Td (${esc(line)}) Tj ET`;
    }).join("\n");
    const content = add(`<< /Length ${Buffer.byteLength(stream, "latin1")} >>\nstream\n${stream}\nendstream`);
    pageIds.push(add(`<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> `
      + `/Contents ${content} 0 R >>`));
  }
  objects[0] = "<< /Type /Catalog /Pages 2 0 R >>";
  objects[1] = `<< /Type /Pages /Kids [${pageIds.map((p) => `${p} 0 R`).join(" ")}] /Count ${pageIds.length} >>`;
  const info = add(`<< /Title (${esc(title)}) >>`);
  let out = "%PDF-1.7\n";
  const offsets: number[] = [];
  objects.forEach((body, i) => {
    offsets.push(Buffer.byteLength(out, "latin1"));
    out += `${i + 1} 0 obj\n${body}\nendobj\n`;
  });
  const xref = Buffer.byteLength(out, "latin1");
  out += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n`;
  out += offsets.map((o) => `${String(o).padStart(10, "0")} 00000 n \n`).join("");
  out += `trailer\n<< /Size ${objects.length + 1} /Root 1 0 R /Info ${info} 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
  return Buffer.from(out, "latin1");
}

export const PAPER = [
  "Rice blast caused by Magnaporthe oryzae reduces yield in irrigated fields across South Asia.",
  "Field trials in 2021 compared resistant cultivars with a fungicide schedule over two seasons.",
  "A limitation of this study is that the detector was only tested on greenhouse images.",
  "Accuracy reached 91 percent on the held-out greenhouse set and dropped in field images.",
];
