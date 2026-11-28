# RetailShopVoiceCompanion — consolidated audit progress

Baseline: uploaded `RetailShopVoiceCompanion-main.zip` (GitHub archive commit `22f727cdf060149ddbe9ac32255643edfa1f1aef`).

## Applied in this working copy (checkpoint 4.8.3.2)
- Corrected DW041 Action Bitters Glass Medium to 40cl and 12 per carton.
- Corrected DW048 Loaded Bitters PET 20cl to 48 per carton.
- Corrected DW056 Long Jack Bitters PET 20cl to 24 per carton.
- Corrected DW072 Halogen Bitters PET 10cl to 50 per carton.
- Preserved DW060 Ballamour Bitters PET at 15cl.
- Changed multi-line comma splitting so commas inside numeric amounts (for example, 20,000) are not treated as product separators.
- Updated Android version metadata to versionName 4.8.3.2 / versionCode 2.

## Deliberately not changed yet
- DW043 Makossa Gin PET 50cl is retained. The separately confirmed 75cl PET product needs its own new SKU; no permanent SKU was assigned in this pass.
- The new Ballamour Bitters PET 20cl (32/carton) needs a permanent SKU and its own price/cost values before insertion into the priced catalogue. Existing DW060 is retained unchanged at 15cl.
- Existing transaction records are not migrated or rewritten. The current app still uses `voice_queue.csv`; a database migration must be designed and tested before replacing that storage.
- No new service/accounting modules have been represented as implemented.

## Build verification
- Not yet verified: this environment has Java but no installed Gradle executable or Android SDK configured.
- GitHub Actions remains the authoritative build route. Run the existing workflow on this branch/copy before treating this checkpoint as build-approved.

## Remaining high-priority work
1. Add safe persistent database storage and import/migration from the existing CSV queue.
2. Add automated tests for parser, amounts, product-family/size hard filters, packaging conversion and migration.
3. Implement Pending/Approved/Declined/Refunded workflow with audit history and duplicate-submission protection.
4. Implement bookkeeping modules in the agreed sequence: stock, purchases/suppliers, expenses, payment reconciliation, services, refunds, customers/credit, closing and reports.
5. Complete catalogue additions only after assigning unique SKUs and confirming prices/costs.
6. Remove or explain the accidentally nested project copy under `.github/workflows/app/` after verifying no workflow references it.
