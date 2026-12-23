// Чтение фикстуры по HTTP из baseUrl (CONTRACT §2): данные и картинки запрашиваются
// в рантайме, не бандлятся. baseUrl приходит из intent-экстры оболочки через
// host-канал (см. bridge.ts).

export interface FixtureItem {
  id: string;
  title: string;
  year: number;
  rating: number;
  overview: string;
  poster: string;
  backdrop: string;
}

export interface FixtureRow {
  id: string;
  title: string;
  items: FixtureItem[];
}

/** Разрешить относительный путь фикстуры против baseUrl (baseUrl оканчивается на '/'). */
export function resolveUrl(baseUrl: string, path: string): string {
  return `${baseUrl}${path}`;
}

export async function loadRows(baseUrl: string): Promise<FixtureRow[]> {
  const res = await fetch(resolveUrl(baseUrl, "data.json"));
  if (!res.ok) {
    throw new Error(`data.json: HTTP ${res.status}`);
  }
  const json = (await res.json()) as { rows: FixtureRow[] };
  return json.rows;
}