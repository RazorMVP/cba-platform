# API fixtures for the visual-regression tests

`e2e/visual/mock-api.ts` answers every GET the production build makes to the backend and
card-service from a file here, matched by path. The query string is ignored. The build calls
same-origin paths (`environment.prod.ts`: `apiBaseUrl` `/api/v1`, `cardServiceUrl` `/card-svc`):

| Request path | Fixture |
|------|---------|
| `/api/v1/<rest>` (backend) | `backend/api/v1/<rest>.json` |
| `/card-svc/<rest>` (card-service) | `card/<rest>.json` |

Example: `GET /api/v1/dashboard/analytics/loans?x=1` →
`backend/api/v1/dashboard/analytics/loans.json`; `GET /card-svc/card-api/v1/cards` →
`card/card-api/v1/cards.json`.

## Bodies

Each file is the exact HTTP response body.

- Backend: the envelope `{ "data": …, "meta": {}, "errors": [] }`. Calls through
  `ApiService.getPage` expect `data` to be a Spring page
  (`{ content, totalElements, totalPages, size, number, … }`); calls through `ApiService.get`
  expect the bare object or array.
- card-service: `{ "data": … }` (its `ApiResponse.ok` leaves out null `meta`/`errors`).

One path serves every caller, so a file must suit all of them. `backend/api/v1/customers.json`
feeds the customers list, the dashboard KYC queue and its count; `backend/api/v1/charges.json`
feeds the charges screen and the loan "add charge" picker.

## Data

Fictional Nigerian bank demo: mostly NGN, some USD/GBP, 10-digit account numbers, `example.com`
addresses, fake `+234 000 …` phone numbers, masked card numbers only (`panPrefix` + `panSuffix`).
Ids are fixed UUIDs; dates sit around the tests' frozen clock, **2026-12-15T09:00:00+01:00**.

Detail routes with fixtures:

- `/operations/customers/c1000000-0000-4000-8000-000000000001` (Adaeze Okonkwo, ACTIVE) —
  customer + `clients/<id>/images` (`hasImage: false`).
- `/operations/loans/d1000000-0000-4000-8000-000000000002` (LN-000102, IN_ARREARS) — loan +
  `repayment-schedule` (loaded on open for a loan in arrears; three instalments overdue).
- `/operations/accounts/a1000000-0000-4000-8000-0000000000f1` (0123456790, a running NGN term deposit of Adaeze
  Okonkwo: 5,000,000 at 12 % from 2026-06-15 to 2027-06-15, paid to 0123456781 at maturity) — account with its
  `term` + `term/preclosure-quote` (183 days held, penal rate 10 %).
- `/products/deposit-products/f2000000-0000-4000-8000-0000000000f1` (Nubeero Fixed 12: term 3–24 months, from
  100,000 NGN, early-closure reduction 2 points).

## Adding fixtures

Add a fixture when a visual test needs data. Unmocked calls (and every non-GET) get a 404, the
same "API unreachable" path the screens already degrade through.
