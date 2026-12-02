# DSMT4 acceptance snapshot — 2026-12-01

This snapshot covers the same **265 MathType occurrences in the five original exams** as the [2026-11-30 snapshot](../dsmt4-2026-11-30/README.md) (250/265) and the [2026-11-24 snapshot](../dsmt4-2026-11-24/README.md) (238/265). Both stay unchanged. Five occurrences move from `needs_review` to `accepted`; the other 260 decisions are carried forward. It does not expand decoder support or certify the 32-exam corpus.

| Outcome | 2026-11-24 | 2026-11-30 | 2026-12-01 |
|---|---:|---:|---:|
| Accepted | 238 | 250 | **255** |
| Needs review: source OLE retained | 18 | 6 | 5 |
| Needs review: presentation limitation | 9 | 9 | 5 |
| Failed / unsupported in this subset | 0 / 0 | 0 / 0 | 0 / 0 |
| Total | 265 | 265 | 265 |

| Exam | Occurrences | Accepted | Needs review |
|---|---:|---:|---:|
| Li_Nghe_An_L5 | 18 | 13 | 5 |
| TN-THPT-2026 | 32 | 32 | 0 |
| Toan_TQB_HN_Lx | 115 | 115 | 0 |
| Hoa_Ha_Noi_L1 | 100 | 95 | 5 |
| Thi_Thu_TN_CN | 0 | 0 | 0 |

The outputs now hold 260 native OMML conversions and 5 retained OLE objects. The 18 equations that were already OMML in the source exams are not part of the 265.

## The five promoted occurrences

All five were fixed by the code merged in [PR #16](https://github.com/truonghoangnhu/convert-mathtype2mathml/pull/16).

| ID | Source position | What changed with PR #16 | Word (DOCX/OMML) | Writer (ODT with embedded LibreOffice Math) |
|---|---|---|---|---|
| `li001` | Li_Nghe_An_L5, paragraph 28, `rId8` | Retained OLE became OMML: the thin space is the base of the raised `o` | UI cycle `0` → `5`, passed (2026-11-30) | UI cycle `"0"` → `"5"`, passed |
| `li009` | Li_Nghe_An_L5, paragraph 78, `rId28` | Writer draws the bevelled `1/V` slanted | UI cycle `1` → `2`, then `2` → `3` after reopening, passed (2026-12-02) | UI cycle `"1"` → `"2"`, passed |
| `toan022` | Toan_TQB_HN_Lx, paragraph 16, `rId50` | Word draws `S.ABCD` without a gap after the period | UI cycle `S.ABCD` → `S.ABCE`, passed | UI cycle `D` → `E` in `Object22`, passed |
| `toan027` | Toan_TQB_HN_Lx, paragraph 16, `rId60` | Word draws `S.ABC` without a gap after the period | UI cycle `S.ABC` → `T.ABC`, passed | UI cycle `S` → `T` in `Object27`, passed |
| `toan090` | Toan_TQB_HN_Lx, paragraph 74, `rId187` | Word draws `S.ABCD` without a gap after the period | UI cycle `S.ABCD` → `S.ABCE`, passed | UI cycle `D` → `E` in `Object90`, passed |

A UI cycle is: the display compared with the source, one token edited inside the formula on a QA copy, the copy saved, closed and reopened through the application UI, the change still there, the formula still editable, and a package check that only that formula changed. Ten cycles are new for this decision (five on Word, five on Writer). The Word cycle of `li009` was added on 2026-12-02, after the snapshot was first recorded; it changes no count and no decision. The per-step results are in [ui-acceptance.csv](ui-acceptance.csv).

How the UI was driven: an agent operated the real Word and Writer windows through macOS (key presses, menu actions, a mouse double-click into the LibreOffice Math editor, a reviewed screenshot at every stage). It was not a human hand and not a headless run.

Who decided: the agent that the owner tasked with checking the evidence and recording this snapshot if all five passed. It is the same agent that wrote PR #16 and drove the UI cycles, so the check is not an independent second review. The owner confirms or rejects the decision by reviewing the pull request that adds this snapshot.

### li001: display tolerance

Content and structure equal the source on both routes: `0` stands alone, the raised Latin `o` sits on a space, then `C` and `?`. Two visible differences remain in Word and were judged **within tolerance**:

- The gap between `0` and `o` is narrower: 1.86 pt of white between the glyphs against 3.24 pt in the source preview. The `o` is still a separate raised glyph between `0` and `C` and the formula reads "0 degrees C" as in the source. Writer draws 3.48 pt.
- The thin space before `?` is dropped, as every space below 0.12em is (the accepted `li004`–`li007` lose the same space before their closing period). The gap is 1.14 pt against 2.22 pt; the question mark is clear and ends the paragraph. Writer draws 2.46 pt.

The formula stays on the same line of the same paragraph, nothing overlaps and nothing reaches the margin. The policy sets no point threshold for spacing inside a formula and none is introduced. The conclusion was reached by the agent from renders and measurements, under the criteria the owner gave for this check; the owner had not looked at the images when it was recorded.

### Notes that go with the decision

- The ledger keeps the formula of the **unedited** Word output. The edited tokens exist only in the QA copies.
- `li009` on Word has its own cycle, run on 2026-12-02 (Word 16.115.2) on a QA copy used for this occurrence only, copied from the unedited output. The numerator was changed `1` → `2`, the copy saved, closed and reopened: `2/V` was still there, still a skewed fraction in the same place. In the reopened document the numerator was changed again, `2` → `3`, which is the proof that the formula is still editable. That second edit was undone and the document closed without saving, so the saved QA copy stays `2/V`; it is not a second save and reopen. The package check compares the QA copy with the unedited output and with a copy of the same output that Word saved without an edit: the only content difference is the numerator of `li009`; `li004` and `li008` are not edited. This replaces the 2026-11-23 sample cycle as evidence: that cycle used a copy shared with the `li004` and `li008` samples and did not try a second edit after reopening.
- `word_resave_xml` is `pass` for the five: Word saved the unedited outputs through its scripting dictionary on 2026-11-30 and all five equations kept their markup. That is a zero-edit save, not a UI step, and is separate from the edit cycles.
- When Word saves, it writes the hair space of `li001` without `xml:space="preserve"`. The character is not XML white space and is kept.
- In Writer the three solid names are drawn with LibreOffice Math's letter spacing (`S . A B C D`), as they were in the 2026-11-24 document check. That check already passed them; this snapshot adds the edit cycle.
- `writer_docx` and `lo_math_ui_isolated` are not changed: no Writer round trip of the DOCX and no standalone LibreOffice Math UI session were run for these five.

## The 260 carried decisions

Their results and evidence are those of the 2026-11-30 snapshot; no UI was run again for them. They are carried forward because the Word outputs of the five exams, produced by a JAR built from the merge commit of PR #16, differ from the 2026-11-30 outputs only in `word/document.xml`, in paragraph 28 of Li_Nghe_An_L5 and paragraphs 16 and 74 of Toan_TQB_HN_Lx. In those paragraphs only the equations of `li001`, `toan022`, `toan027` and `toan090` differ; the 17 other ledger rows there are identical in markup. The other three exams are identical in every ZIP part. On the Writer route the prepared MathML of every other occurrence is unchanged.

Ten further solid-name equations changed in the same way in other mathematics exams of the 32-exam corpus. They are outside these 265 and are not counted.

## The 10 remaining exceptions

- Source OLE retained (5): `li002`, `li003`, `li010`, `li011`, `li012`.
- Presentation limitation (5): `hoa037`, `hoa042`, `hoa066`, `hoa067`, `hoa086`.

Keeping an object is preservation, not editable conversion acceptance.

## Files

- [ledger.csv](ledger.csv): 265 rows, same columns and order as the earlier ledgers; only the five promoted rows differ from 2026-11-30.
- [ledger-summary.json](ledger-summary.json): counts computed from this ledger, with the changes against 2026-11-30, 2026-11-24 and 2026-11-05 listed separately.
- [exceptions.csv](exceptions.csv): the 10 `needs_review` occurrences with the reasons recorded on 2026-11-24.
- [ui-acceptance.csv](ui-acceptance.csv): the five promoted occurrences, before/after state, formula structure, every UI step on both routes, and whether each route's evidence is new or carried.
- [provenance.json](provenance.json): parent snapshots, code revision, output JAR, source and Word-output hashes, UI evidence hashes, the `li001` tolerance record and what was not run.
- [SHA256SUMS](SHA256SUMS): checksums for this snapshot.

`ui-acceptance.csv` has the columns of the 2026-11-30 file, with the dates in four column names moved forward, plus four columns: `word_evidence`, `word_evidence_date`, `writer_evidence` and `writer_evidence_date`.

Acceptance rules are in [the acceptance document](../../dsmt4_migration_acceptance.md).

The original exams, converted documents, QA copies, screenshots and journals remain local artifacts; this repository does not redistribute them. Their hashes in `provenance.json` and `ui-acceptance.csv` identify the exact files. The 2026-11-24 release (its archive, JAR and tag) is not changed by this snapshot.

Verify this snapshot on macOS or Linux:

```bash
cd docs/acceptance/dsmt4-2026-12-01
shasum -a 256 -c SHA256SUMS
```
