import { formatDmy, fromIsoDate, parseDmy, toIsoDate } from './dmy-date';

describe('DD/MM/YYYY dates', () => {
  const ymd = (d: Date | null) => (d ? [d.getFullYear(), d.getMonth() + 1, d.getDate()] : null);

  it('reads day first, month second', () => {
    expect(ymd(parseDmy('03/04/2026'))).toEqual([2026, 4, 3]);
    expect(ymd(parseDmy('15/12/2026'))).toEqual([2026, 12, 15]);
    expect(ymd(parseDmy('3/4/2026'))).toEqual([2026, 4, 3]);
    expect(ymd(parseDmy(' 15/12/2026 '))).toEqual([2026, 12, 15]);
  });

  it('refuses month-first and other formats instead of guessing', () => {
    expect(parseDmy('12/15/2026')).toBeNull(); // US order: there is no month 15
    expect(parseDmy('2026-12-15')).toBeNull();
    expect(parseDmy('15-12-2026')).toBeNull();
    expect(parseDmy('15.12.2026')).toBeNull();
    expect(parseDmy('15/12/26')).toBeNull(); // two-digit year
    expect(parseDmy('15/12/2026 10:00')).toBeNull();
    expect(parseDmy('Dec 15 2026')).toBeNull();
    expect(parseDmy('')).toBeNull();
  });

  it('refuses days that do not exist; leap days only in leap years', () => {
    expect(parseDmy('31/02/2026')).toBeNull();
    expect(parseDmy('31/04/2026')).toBeNull();
    expect(parseDmy('00/01/2026')).toBeNull();
    expect(parseDmy('01/13/2026')).toBeNull();
    expect(parseDmy('29/02/2027')).toBeNull();
    expect(ymd(parseDmy('29/02/2028'))).toEqual([2028, 2, 29]);
    expect(parseDmy('29/02/2100')).toBeNull(); // not a leap year (divisible by 100)
    expect(ymd(parseDmy('29/02/2000'))).toEqual([2000, 2, 29]);
  });

  it('is a local calendar day: yyyy-MM-dd out is the day typed, in any time zone', () => {
    const d = parseDmy('15/12/2026')!;
    expect(d.getHours()).toBe(0);
    expect(toIsoDate(d)).toBe('2026-12-15'); // toISOString() would say 2026-12-14 in Lagos
    expect(toIsoDate(parseDmy('01/01/2027')!)).toBe('2027-01-01');
  });

  it('round-trips yyyy-MM-dd and DD/MM/YYYY', () => {
    expect(formatDmy(fromIsoDate('2026-04-03')!)).toBe('03/04/2026');
    expect(toIsoDate(fromIsoDate('2028-02-29')!)).toBe('2028-02-29');
    expect(fromIsoDate('2026-02-30')).toBeNull();
    expect(fromIsoDate('')).toBeNull();
    expect(fromIsoDate(null)).toBeNull();
    expect(fromIsoDate('15/12/2026')).toBeNull();
  });
});
