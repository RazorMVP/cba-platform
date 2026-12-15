import { ComboOption, filterOptions, optionText } from './combo-option';

const GL: ComboOption[] = [
  { value: 'a', code: '1000', label: 'Cash at Teller' },
  { value: 'b', code: '1100', label: 'Loan Portfolio' },
  { value: 'c', code: '1105', label: 'Loan Loss Allowance' },
  { value: 'd', code: '4001', label: 'Interest Income on Loans' },
];

describe('combo options', () => {
  it('shows code — label, or the label alone', () => {
    expect(optionText(GL[1])).toBe('1100 — Loan Portfolio');
    expect(optionText({ value: 'x', label: 'Head Office' })).toBe('Head Office');
  });

  it('finds by code or by name, any case', () => {
    expect(filterOptions(GL, '1100').map(o => o.value)).toEqual(['b']);
    expect(filterOptions(GL, 'TELLER').map(o => o.value)).toEqual(['a']);
    expect(filterOptions(GL, 'loan').map(o => o.value)).toEqual(['b', 'c', 'd']);
  });

  it('every word must match, in any order', () => {
    expect(filterOptions(GL, 'loan 11').map(o => o.value)).toEqual(['b', 'c']);
    expect(filterOptions(GL, 'allowance loan').map(o => o.value)).toEqual(['c']);
    expect(filterOptions(GL, 'loan cash')).toEqual([]);
  });

  it('empty text or punctuation alone lists everything (a chosen option\'s "—" hides nothing)', () => {
    expect(filterOptions(GL, '')).toHaveLength(4);
    expect(filterOptions(GL, '   —  ')).toHaveLength(4);
    expect(filterOptions(GL, '1100 — Loan Portfolio').map(o => o.value)).toEqual(['b']);
  });

  it('returns a new array, never the caller\'s', () => {
    expect(filterOptions(GL, '')).not.toBe(GL);
  });
});
