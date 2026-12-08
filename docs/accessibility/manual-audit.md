# Manual accessibility audit (NFR-12: WCAG 2.2 AA for core flows)

Automated checks (axe, WCAG 2.0/2.1/2.2 A and AA, failing on serious and critical) run on every screen of the
Playwright journeys (A86). Automated tools find a minority of problems; this checklist is the manual half. Run it
before each release on the core flows, with a keyboard only, a screen reader (NVDA + Firefox or VoiceOver + Safari)
and 200 % / 400 % zoom. Record the result, date and tester at the end.

## Core flows

1. Register, confirm the email, sign in, reset a password.
2. Create a project; upload PDFs; follow processing to READY.
3. Ask for recommendations; start an agent from a card; answer a question while it waits; follow the live run.
4. Open a result; review findings (approve, reject, revise; bulk approve); export Markdown.
5. Knowledge Hub: search, open a passage on its page, sources, notes.
6. Writing and review results: citation keys, `[needs source]` marks, issue list, citation table.

## Checks per flow

| WCAG 2.2 | Check | How |
|---|---|---|
| 2.1.1, 2.1.2 | Everything works with the keyboard; no keyboard trap (dialogs, menus, the source picker, the chart table) | Tab / Shift+Tab / Enter / Space / Escape only |
| 2.4.3, 2.4.7, 2.4.11 | Focus order follows the reading order; the focus ring is visible and not hidden by sticky headers | Tab through each screen at 100 % and 200 % zoom |
| 2.4.1 | "Skip to content" reaches `#main` | First Tab on every page |
| 1.3.1, 4.1.2 | Form fields have labels; errors are tied to fields (`aria-invalid`, described by the message); groups have legends | Screen reader forms mode |
| 3.3.1, 3.3.3 | Errors say what is wrong and how to fix it (password rules, expired link, rate limit with retry time) | Submit empty and invalid forms |
| 4.1.3 | Status messages are announced without moving focus: run progress, "Copied", upload progress, "link sent" | Screen reader while a run streams |
| 1.4.3, 1.4.11 | Text contrast 4.5:1, UI components and focus 3:1, including badges (Major/Minor, match bands) and `[needs source]` marks | Contrast checker on each badge colour |
| 1.4.1 | Colour is never the only signal (severity, statuses, chart series have text or pattern) | Greyscale view |
| 1.4.10, 1.4.4 | Reflow at 320 CSS px and 400 % zoom without horizontal scrolling, except the evidence matrix and data tables | Browser zoom |
| 1.4.12 | Text spacing override does not clip text | Text-spacing bookmarklet |
| 2.5.8 | Targets at least 24 × 24 CSS px (icon buttons, checkboxes in the source picker) | Inspect |
| 2.2.1 | Session timeout: the sign-in page explains a session that ended; nothing is lost silently | Let a session expire |
| 3.3.7, 3.3.8 | Redundant entry and accessible authentication: no re-typing within a flow; password managers and paste work | Password manager on sign-in and reset |
| 1.1.1 | Charts have a data table; icons that carry meaning have text | Screen reader on the statistics result |
| 3.1.1 | Page language set (`lang="en"`) | Inspect |

## Record

| Date | Release | Tester | Assistive technology | Issues found (link) | Result |
|---|---|---|---|---|---|
| | | | | | |
