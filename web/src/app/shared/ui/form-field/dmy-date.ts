/**
 * Dates typed and shown as DD/MM/YYYY, sent to the API as yyyy-MM-dd (decision D2a).
 *
 * One strict format: 03/04/2026 is always 3 April. A value date read the other way round is a
 * posting error that passes every other check, so anything that isn't DD/MM/YYYY (2026-04-03,
 * 3-4-2026, 03/04/26) is refused, not guessed.
 *
 * Dates are local calendar days (midnight, the browser's zone). Never `toISOString()` one: in
 * Lagos (UTC+1) local midnight on 15 Dec is 14 Dec 23:00 UTC — a day early.
 */

const DMY = /^(\d{1,2})\/(\d{1,2})\/(\d{4})$/;
const ISO = /^(\d{4})-(\d{2})-(\d{2})$/;

/** The local date for year/month(1–12)/day, or null if that day doesn't exist (31/02, 29/02/2027). */
function calendarDate(year: number, month: number, day: number): Date | null {
  if (month < 1 || month > 12 || day < 1 || year < 1000) return null;
  const date = new Date(year, month - 1, day);
  // new Date(1900+, …) rolls over (31 Feb → 3 Mar); a rolled date wasn't a real day.
  if (date.getFullYear() !== year || date.getMonth() !== month - 1 || date.getDate() !== day) return null;
  return date;
}

/** DD/MM/YYYY (one- or two-digit day and month) → local date; null for anything else. */
export function parseDmy(text: string): Date | null {
  const m = DMY.exec(text.trim());
  return m ? calendarDate(Number(m[3]), Number(m[2]), Number(m[1])) : null;
}

/** Local date → DD/MM/YYYY. */
export function formatDmy(date: Date): string {
  return `${pad(date.getDate())}/${pad(date.getMonth() + 1)}/${date.getFullYear()}`;
}

/** Local date → yyyy-MM-dd (what the API and `<input type="date">` use). */
export function toIsoDate(date: Date): string {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

/** yyyy-MM-dd → local date; null for empty or anything else. */
export function fromIsoDate(text: string | null | undefined): Date | null {
  const m = text ? ISO.exec(text) : null;
  return m ? calendarDate(Number(m[1]), Number(m[2]), Number(m[3])) : null;
}

function pad(n: number): string {
  return String(n).padStart(2, '0');
}
