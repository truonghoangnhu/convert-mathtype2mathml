# DSMT4 acceptance snapshot — 2026-11-30

This snapshot covers the same **265 MathType occurrences in the five original exams** as the [2026-11-24 snapshot](../dsmt4-2026-11-24/README.md), which stays unchanged as the record of that release. Twelve occurrences move from `needs_review` to `accepted`; the other 253 decisions are carried forward. It does not expand decoder support or certify the 32-exam corpus.

| Outcome | 2026-11-24 | 2026-11-30 |
|---|---:|---:|
| Accepted | 238 | **250** |
| Needs review: source OLE retained | 18 | 6 |
| Needs review: presentation limitation | 9 | 9 |
| Failed / unsupported in this subset | 0 / 0 | 0 / 0 |
| Total | 265 | 265 |

| Exam | Occurrences | Accepted | Needs review |
|---|---:|---:|---:|
| Li_Nghe_An_L5 | 18 | 11 | 7 |
| TN-THPT-2026 | 32 | 32 | 0 |
| Toan_TQB_HN_Lx | 115 | 112 | 3 |
| Hoa_Ha_Noi_L1 | 100 | 95 | 5 |
| Thi_Thu_TN_CN | 0 | 0 | 0 |

The outputs now hold 259 native OMML conversions and 6 retained OLE objects. The 18 equations that were already OMML in the source exams are not part of the 265.

## The twelve promoted occurrences

`li013`, `li014` (Li_Nghe_An_L5, paragraph 91) and `tn023`–`tn032` (TN-THPT-2026, paragraphs 125 and 128).

They were retained as OLE on 2026-11-24 and became OMML with the code merged in [PR #14](https://github.com/truonghoangnhu/convert-mathtype2mathml/pull/14). The owner accepted them on 2026-11-30 after each one was checked individually on both routes:

- **Word:** the DOCX with the converter's OMML.
- **Writer:** an ODT whose formulas are embedded LibreOffice Math objects built from the MathML sidecar with the current adapter.

On each route and for each occurrence: the display was compared with the source, one token was edited inside the formula on a QA copy, the copy was saved, closed and reopened through the application UI, the change was still there, the formula was still editable, and a package check showed that only that formula had changed. That is 24 cycles, all passed. The per-step results are in [ui-acceptance.csv](ui-acceptance.csv).

How the UI was driven: an agent operated the real application windows through macOS (key presses, menu clicks, a mouse double-click, a reviewed screenshot at every stage). It was not a human hand and not a headless run.

Notes that go with the decision:

- The ledger keeps the formula of the **unedited** Word output. The edited tokens exist only in the QA copies.
- `word_resave_xml` is `not_run` for these twelve. In the 2026-11-24 ledger that column means "Word saved the document without an edit and the equation XML was unchanged". The 2026-11-30 check is a different one (one token edited, everything else verified unchanged) and is recorded in `ui-acceptance.csv` as `word_only_target_changed`.
- `writer_docx` and `lo_math_ui_isolated` are not changed: no Writer round trip of the DOCX and no standalone LibreOffice Math UI session were run for these twelve.
- `tn027` and `tn030` were accepted on the current Writer adapter. Its Commands text is `{ { } ^ 238 _ 94 "Pu" }`: both scripts sit on an empty group in front of Pu. The display equals the source and edit, save and reopen passed. A QA-only prescript variant was tried separately; it is not part of this decision and the adapter is unchanged.

## The 253 carried decisions

Their results and evidence are those of the 2026-11-24 snapshot; no UI was run again for them. They are carried forward because the new Word outputs differ from the 2026-11-24 outputs only in `word/document.xml`, in paragraph 91 of Li_Nghe_An_L5 and paragraphs 125 and 128 of TN-THPT-2026, and the ledger rows in those paragraphs are exactly the twelve promoted ones. The other three exams are identical in every ZIP part.

Three further conversions from the same code change are in another exam (LI-12-So-GD-Bac-Ninh-25-26), outside these 265, and are not counted.

## The 15 remaining exceptions

- Source OLE retained (6): `li001`, `li002`, `li003`, `li010`, `li011`, `li012`.
- Presentation limitation (9): `li009`, `toan022`, `toan027`, `toan090`, `hoa037`, `hoa042`, `hoa066`, `hoa067`, `hoa086`.

Keeping an object is preservation, not editable conversion acceptance.

## Files

- [ledger.csv](ledger.csv): 265 rows, same columns and order as the 2026-11-24 ledger; only the twelve promoted rows differ.
- [ledger-summary.json](ledger-summary.json): counts computed from this ledger, with the twelve changes against 2026-11-24 listed separately from the changes against 2026-11-05.
- [exceptions.csv](exceptions.csv): the 15 `needs_review` occurrences with the reasons recorded on 2026-11-24.
- [ui-acceptance.csv](ui-acceptance.csv): the twelve promoted occurrences, before/after state, formula structure and every UI step on both routes.
- [provenance.json](provenance.json): parent snapshot, code revision, output JAR, source and Word-output hashes, UI evidence hashes and what was not run.
- [SHA256SUMS](SHA256SUMS): checksums for this snapshot.

Acceptance rules and the named presentation limitations are in [the acceptance document](../../dsmt4_migration_acceptance.md).

The original exams, converted documents, QA copies, screenshots and journals remain local artifacts; this repository does not redistribute them. Their hashes in `provenance.json` and `ui-acceptance.csv` identify the exact files. The 2026-11-24 release (its archive, JAR and tag) is not changed by this snapshot.

Verify this snapshot on macOS or Linux:

```bash
cd docs/acceptance/dsmt4-2026-11-30
shasum -a 256 -c SHA256SUMS
```
