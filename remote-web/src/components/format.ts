import type { EpisodeRef, WatchProgress } from '../protocol/v1';
import type { Language } from '../i18n';

const locale = (language: Language) => language === 'ru' ? 'ru-RU' : 'en-GB';

export function duration(ms: number, language: Language): string {
  const minutes = Math.max(0, Math.floor(ms / 60_000));
  const [h, min] = language === 'ru' ? ['ч', 'мин'] : ['h', 'min'];
  const hours = Math.floor(minutes / 60);
  if (!hours) return `${minutes} ${min}`;
  return minutes % 60 ? `${hours} ${h} ${minutes % 60} ${min}` : `${hours} ${h}`;
}
export function size(bytes: number, language: Language, digits = 2): string {
  const gigabytes = bytes / 1024 ** 3;
  const [value, unit] = gigabytes >= 1
    ? [gigabytes, language === 'ru' ? 'ГБ' : 'GB']
    : [bytes / 1024 ** 2, language === 'ru' ? 'МБ' : 'MB'];
  return `${new Intl.NumberFormat(locale(language), { maximumFractionDigits: gigabytes >= 1 ? digits : 0 }).format(value)} ${unit}`;
}
/** "TMDB 8.0": design system 4 fixes the dot. */
export const rating = (value: number) => value.toFixed(1);
export function releaseCount(count: number, language: Language): string {
  const forms: Record<string, string> = language === 'ru'
    ? { one: 'раздача', few: 'раздачи', many: 'раздач', other: 'раздачи' }
    : { one: 'release', other: 'releases' };
  return `${count} ${forms[new Intl.PluralRules(locale(language)).select(count)] ?? forms.other}`;
}
export function dayMonth(epochMs: number, language: Language): string {
  return new Intl.DateTimeFormat(locale(language), { day: 'numeric', month: 'long' }).format(epochMs);
}
export const fill = (template: string, values: Record<string, string | number>) =>
  template.replace(/\{(\w+)\}/g, (whole, key: string) => key in values ? String(values[key]) : whole);

export type Watch =
  | { state: 'none' }
  | { state: 'progress'; fraction: number; remainingMs: number | null }
  | { state: 'watched'; at: number | null };
/** The TV decides what counts as watched (7.3a); the phone only presents it. */
export function watchOf(progress: WatchProgress | null | undefined): Watch {
  if (!progress) return { state: 'none' };
  if (progress.watched) return { state: 'watched', at: progress.updatedAtMs ?? null };
  if (progress.positionMs <= 0) return { state: 'none' };
  const left = progress.durationMs - progress.positionMs;
  return { state: 'progress', fraction: progress.durationMs > 0 ? Math.min(1, progress.positionMs / progress.durationMs) : 0, remainingMs: left >= 60_000 ? left : null };
}
const vowel = /[аеёиоуыэюя]/i;
const sign = /[ъьй]/i;
/** Soft hyphens at syllable borders of long Russian words. Not every browser has a Russian
 * hyphenation dictionary, and a title must never be cut inside a word without a hyphen (DS 4).
 */
export function hyphenate(text: string): string {
  return text.replace(/[а-яё]{8,}/gi, word => {
    const consonant = (i: number) => !vowel.test(word[i]) && !sign.test(word[i]);
    let result = '', from = 0;
    for (let i = 2; i <= word.length - 2; i++) {
      if (sign.test(word[i]) || word[i].toLowerCase() === 'ы') continue;
      // At least two letters and a vowel stay on each side.
      if (!vowel.test(word.slice(from, i)) || !vowel.test(word.slice(i)) || i - from < 2) continue;
      const open = vowel.test(word[i - 1]) && consonant(i) && vowel.test(word[i + 1]);
      const split = consonant(i - 1) && consonant(i) && vowel.test(word[i - 2]);
      if (open || split || sign.test(word[i - 1])) { result += `${word.slice(from, i)}­`; from = i; }
    }
    return result + word.slice(from);
  });
}
/** Lets dotted and underscored release or file names wrap at their separators. */
export const breakable = (name: string) => name.replace(/([._/\\])(?=[^\s._/\\])/g, '$1​');

/** Player time: 29:04, 1:05:09. */
export function clock(ms: number): string {
  const total = Math.max(0, Math.floor(ms / 1000));
  const two = (value: number) => String(value).padStart(2, '0');
  const hours = Math.floor(total / 3600), minutes = Math.floor(total / 60) % 60;
  return hours ? `${hours}:${two(minutes)}:${two(total % 60)}` : `${minutes}:${two(total % 60)}`;
}
export function speed(bytesPerSecond: number, language: Language): string {
  const [megabytes, kilobytes] = language === 'ru' ? ['МБ/с', 'КБ/с'] : ['MB/s', 'KB/s'];
  const big = bytesPerSecond >= 1024 ** 2;
  return `${new Intl.NumberFormat(locale(language), { maximumFractionDigits: big ? 1 : 0 }).format(bytesPerSecond / 1024 ** (big ? 2 : 1))} ${big ? megabytes : kilobytes}`;
}
export function seedCount(count: number, language: Language): string {
  const forms: Record<string, string> = language === 'ru'
    ? { one: 'сид', few: 'сида', many: 'сидов', other: 'сида' }
    : { one: 'seeder', other: 'seeders' };
  return `${count} ${forms[new Intl.PluralRules(locale(language)).select(count)] ?? forms.other}`;
}
/** "С2 Э1" / "S2 E1". */
export const episodeShort = (ref: EpisodeRef, language: Language) =>
  language === 'ru' ? `С${ref.season} Э${ref.episode}` : `S${ref.season} E${ref.episode}`;
/** "3 дня назад" for a calendar date (YYYY-MM-DD) of the past; null for today's future or garbage. */
export function daysAgo(date: string, language: Language, now = Date.now()): string | null {
  const day = Date.parse(`${date}T00:00:00`);
  if (Number.isNaN(day)) return null;
  const days = Math.floor((new Date(now).setHours(0, 0, 0, 0) - day) / 86_400_000 + 0.5);
  return days < 0 ? null : new Intl.RelativeTimeFormat(locale(language), { numeric: 'auto' }).format(-days, 'day');
}
