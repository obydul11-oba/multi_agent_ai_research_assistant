"use client";

import * as Menu from "@radix-ui/react-dropdown-menu";
import Link from "next/link";
import { useParams, useRouter } from "next/navigation";
import { useLogout } from "@/features/auth/api";
import { useProjects } from "@/features/projects/api";
import type { Me } from "@/lib/api-client/types";

const ITEM = `block cursor-pointer rounded px-3 py-2 text-sm text-slate-800 outline-none data-[highlighted]:bg-indigo-50
  data-[highlighted]:text-indigo-900`;
const CONTENT = "z-50 min-w-56 rounded-md border border-slate-200 bg-white p-1 shadow-lg";
const TRIGGER = `rounded-md border border-slate-300 bg-white px-3 py-1.5 text-sm text-slate-800 hover:bg-slate-50
  focus-visible:outline-2 focus-visible:outline-indigo-600`;

/** Ch.21.4 TopBar: project switcher and user menu. */
export function TopBar({ me }: { me: Me }) {
  return (
    <header className="border-b border-slate-200 bg-white">
      <div className="flex items-center gap-4 px-4 py-2.5">
        <Link href="/dashboard" className="font-semibold text-indigo-800">Research Workspace</Link>
        <ProjectSwitcher />
        <nav aria-label="Main" className="ml-auto flex items-center gap-1">
          <Link href="/dashboard" className="rounded px-2 py-1 text-sm text-slate-700 hover:bg-slate-100">Dashboard</Link>
          <Link href="/projects" className="rounded px-2 py-1 text-sm text-slate-700 hover:bg-slate-100">Projects</Link>
          <UserMenu me={me} />
        </nav>
      </div>
    </header>
  );
}

function ProjectSwitcher() {
  const params = useParams<{ id?: string }>();
  const router = useRouter();
  const projects = useProjects("ACTIVE");
  const items = projects.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  const current = items.find((p) => p.id === params.id);
  return (
    <Menu.Root>
      <Menu.Trigger className={TRIGGER}>
        <span className="sr-only">Project: </span>{current?.name ?? "Select a project"} <span aria-hidden>▾</span>
      </Menu.Trigger>
      <Menu.Portal>
        <Menu.Content className={CONTENT} align="start" sideOffset={4}>
          {items.length === 0 && <p className="px-3 py-2 text-sm text-slate-600">No active projects</p>}
          {items.slice(0, 20).map((p) => (
            <Menu.Item key={p.id} className={ITEM} onSelect={() => router.push(`/projects/${p.id}`)}>
              {p.name}
            </Menu.Item>
          ))}
          <Menu.Separator className="my-1 h-px bg-slate-200" />
          <Menu.Item className={ITEM} onSelect={() => router.push("/projects")}>All projects</Menu.Item>
        </Menu.Content>
      </Menu.Portal>
    </Menu.Root>
  );
}

function UserMenu({ me }: { me: Me }) {
  const router = useRouter();
  const logout = useLogout();
  return (
    <Menu.Root>
      <Menu.Trigger className={TRIGGER}>
        <span className="sr-only">Account: </span>{me.displayName} <span aria-hidden>▾</span>
      </Menu.Trigger>
      <Menu.Portal>
        <Menu.Content className={CONTENT} align="end" sideOffset={4}>
          <p className="truncate px-3 py-2 text-xs text-slate-600">{me.email}</p>
          <Menu.Item className={ITEM} onSelect={() => router.push("/settings")}>Settings</Menu.Item>
          <Menu.Item className={ITEM}
                     onSelect={() => logout.mutate(undefined, { onSettled: () => router.replace("/login") })}>
            Sign out
          </Menu.Item>
        </Menu.Content>
      </Menu.Portal>
    </Menu.Root>
  );
}
