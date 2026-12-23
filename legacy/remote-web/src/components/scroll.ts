/** Page scroll per history path: a new screen starts at the top, "Back" returns where it was. */
export interface ScrollPage {
  path(): string;
  top(): number;
  /** Largest reachable offset right now. */
  limit(): number;
  scrollTo(top: number): void;
  nextFrame(task: () => void): void;
}
const RESTORE_FRAMES = 60;

export function createScrollMemory(page: ScrollPage) {
  const positions = new Map<string, number>();
  let shown = page.path();
  let turn = 0;
  function restore(target: number) {
    const mine = ++turn;
    let frames = 0;
    const attempt = () => {
      if (mine !== turn) return;
      // Content may still be rendering; wait until the page is tall enough.
      if (page.limit() >= target || ++frames >= RESTORE_FRAMES) page.scrollTo(target);
      else page.nextFrame(attempt);
    };
    page.nextFrame(attempt);
  }
  return {
    /** Before a forward navigation changes the path. */
    leave() { positions.set(shown, page.top()); },
    /** After a forward navigation: remember where we are and start at the top. */
    arrive() { shown = page.path(); positions.delete(shown); restore(0); },
    /** On popstate: the path is already the new one, the page still shows the old one. */
    popped() {
      const next = page.path();
      if (next === shown) return; // A bottom sheet entry: the screen did not change.
      positions.set(shown, page.top());
      shown = next;
      restore(positions.get(next) ?? 0);
    },
  };
}
