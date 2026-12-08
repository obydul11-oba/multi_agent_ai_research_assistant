import { useId, type InputHTMLAttributes, type Ref, type SelectHTMLAttributes, type TextareaHTMLAttributes } from "react";

const CONTROL = `block w-full rounded-md border bg-white px-3 py-2 text-sm text-slate-900 shadow-sm
  focus:outline-2 focus:outline-offset-1 focus:outline-indigo-600 disabled:bg-slate-100 disabled:text-slate-500`;

interface Common {
  label: string;
  error?: string;
  hint?: string;
}

function Wrapper({ id, label, error, hint, children }: Common & { id: string; children: React.ReactNode }) {
  return (
    <div className="space-y-1">
      <label htmlFor={id} className="block text-sm font-medium text-slate-800">
        {label}
      </label>
      {children}
      {hint && !error && (
        <p id={`${id}-hint`} className="text-xs text-slate-600">
          {hint}
        </p>
      )}
      {error && (
        <p id={`${id}-error`} className="text-xs font-medium text-red-700">
          {error}
        </p>
      )}
    </div>
  );
}

function described(id: string, error?: string, hint?: string) {
  return error ? `${id}-error` : hint ? `${id}-hint` : undefined;
}

export function TextField({ label, error, hint, className = "", ref, ...rest }:
  Common & InputHTMLAttributes<HTMLInputElement> & { ref?: Ref<HTMLInputElement> }) {
  const id = useId();
  return (
    <Wrapper id={id} label={label} error={error} hint={hint}>
      <input
        id={id}
        ref={ref}
        aria-invalid={error ? true : undefined}
        aria-describedby={described(id, error, hint)}
        className={`${CONTROL} ${error ? "border-red-600" : "border-slate-300"} ${className}`}
        {...rest}
      />
    </Wrapper>
  );
}

export function TextArea({ label, error, hint, className = "", ref, ...rest }:
  Common & TextareaHTMLAttributes<HTMLTextAreaElement> & { ref?: Ref<HTMLTextAreaElement> }) {
  const id = useId();
  return (
    <Wrapper id={id} label={label} error={error} hint={hint}>
      <textarea
        id={id}
        ref={ref}
        rows={3}
        aria-invalid={error ? true : undefined}
        aria-describedby={described(id, error, hint)}
        className={`${CONTROL} ${error ? "border-red-600" : "border-slate-300"} ${className}`}
        {...rest}
      />
    </Wrapper>
  );
}

export function SelectField({ label, error, hint, className = "", ref, children, ...rest }:
  Common & SelectHTMLAttributes<HTMLSelectElement> & { ref?: Ref<HTMLSelectElement> }) {
  const id = useId();
  return (
    <Wrapper id={id} label={label} error={error} hint={hint}>
      <select
        id={id}
        ref={ref}
        aria-invalid={error ? true : undefined}
        aria-describedby={described(id, error, hint)}
        className={`${CONTROL} ${error ? "border-red-600" : "border-slate-300"} ${className}`}
        {...rest}
      >
        {children}
      </select>
    </Wrapper>
  );
}
