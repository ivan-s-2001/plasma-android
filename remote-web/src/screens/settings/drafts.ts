/** Typed but unsaved input. Memory only: it outlives a lost link and a restarted TV, which empty the
 * controller cache, and goes with the profile or the pairing. Never written to any storage. */
import type { Draft } from './fields';

export interface Drafts { values: Map<string, Draft>; secrets: Map<string, string> }
let owner: string | null = null;
const sections = new Map<string, Drafts>();

export function draftsFor(profile: string, section: string): Drafts {
  if (owner !== profile) { forgetDrafts(); owner = profile; }
  let drafts = sections.get(section);
  if (!drafts) sections.set(section, drafts = { values: new Map(), secrets: new Map() });
  return drafts;
}
export function forgetDrafts() {
  for (const drafts of sections.values()) { drafts.values.clear(); drafts.secrets.clear(); }
  sections.clear();
  owner = null;
}
/** The shell calls this on every state change. */
export function keepDraftsFor(profile: string | undefined | null) { if (owner !== null && profile !== undefined && owner !== (profile ?? '')) forgetDrafts(); }
