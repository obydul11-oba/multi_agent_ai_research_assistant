import Link from "next/link";

export default function NotFound() {
  return (
    <main id="main" className="mx-auto max-w-lg px-6 py-24 text-center">
      <h1 className="text-2xl font-semibold">Page not found</h1>
      <p className="mt-2 text-slate-600">The page does not exist, or you do not have access to it.</p>
      <Link href="/dashboard" className="mt-6 inline-block font-medium text-indigo-800 underline">Go to the dashboard</Link>
    </main>
  );
}
