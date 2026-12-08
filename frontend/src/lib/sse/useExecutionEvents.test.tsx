import { QueryClientProvider } from "@tanstack/react-query";
import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { keys, makeQueryClient } from "../query";
import { useExecutionEvents } from "./useExecutionEvents";

class FakeSource {
  listeners: Record<string, ((e: Event) => void)[]> = {};
  onopen: (() => void) | null = null;
  closed = false;
  constructor(readonly url: string) {}
  addEventListener(type: string, fn: (e: Event) => void) {
    (this.listeners[type] ??= []).push(fn);
  }
  emit(type: string, data: unknown) {
    this.listeners[type]?.forEach((fn) => fn(new MessageEvent(type, { data: JSON.stringify(data) })));
  }
  close() {
    this.closed = true;
  }
}

describe("useExecutionEvents", () => {
  it("updates the cached execution, records the stage, and stops at a terminal status", () => {
    const qc = makeQueryClient();
    qc.setQueryData(keys.execution("e1"), { executionId: "e1", status: "QUEUED" });
    const invalidate = vi.spyOn(qc, "invalidateQueries");
    let source: FakeSource | undefined;
    const open = (url: string) => (source = new FakeSource(url)) as unknown as EventSource;
    const { unmount } = renderHook(() => useExecutionEvents("e1", open), {
      wrapper: ({ children }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>,
    });
    expect(source!.url).toBe("/api/v1/executions/e1/events");

    act(() => source!.onopen?.());
    expect(invalidate).toHaveBeenCalledTimes(1);           // resync on (re)connect
    act(() => source!.emit("execution.status", { status: "RUNNING" }));
    expect(qc.getQueryData(keys.execution("e1"))).toMatchObject({ status: "RUNNING" });
    act(() => source!.emit("execution.stage", { name: "retrieving_context" }));
    expect(qc.getQueryData(keys.stage("e1"))).toEqual({ name: "retrieving_context" });
    expect(source!.closed).toBe(false);

    act(() => source!.emit("execution.status", { status: "COMPLETED" }));
    expect(source!.closed).toBe(true);
    expect(invalidate).toHaveBeenCalledTimes(2);           // fetch the full result
    unmount();
  });

  it("opens nothing without an execution id", () => {
    const open = vi.fn();
    const qc = makeQueryClient();
    renderHook(() => useExecutionEvents(undefined, open), {
      wrapper: ({ children }) => <QueryClientProvider client={qc}>{children}</QueryClientProvider>,
    });
    expect(open).not.toHaveBeenCalled();
  });
});
