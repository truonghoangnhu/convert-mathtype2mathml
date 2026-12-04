# DSMT4 migration delivery — 2026-12-03

Release tag: `dsmt4-migration-2026.12.03`. It goes with the [2026-12-01 acceptance snapshot](acceptance/dsmt4-2026-12-01/README.md): 255 of 265 occurrences accepted. The [2026-11-24 guide](dsmt4_delivery_guide.md) stays as the record of the earlier release (238 of 265).

The delivery ZIP contains a runnable JAR, the sidecar/preparation scripts, sample fixtures, all repository documentation including the three acceptance snapshots, `BUILD_INFO.json` and `SHA256SUMS`. `BUILD_INFO.json` names the version, the source commit, the JAR hash, the acceptance snapshot (`docs/acceptance/dsmt4-2026-12-01/`) and this guide. The external transpect decoder and the original exam documents are not included.

## Requirements

- Java 17 or newer to run the JAR; Maven 3.9+ only when building from source.
- Python 3.9+ and Bash for the shipped scripts. The sidecar and MathML preparation scripts use the Python standard library; the repository's optional question-bank dependencies are not required for this route.
- Word for the Word output route; LibreOffice Math/Writer for the separate MathML/ODT route. Application acceptance is scoped to the recorded occurrences and application versions, not every installed application version.

## Verify and try the archive

Verify the downloaded assets first. With the ZIP, the JAR and `dsmt4-migration-2026.12.03-SHA256SUMS` in one folder:

```bash
shasum -a 256 -c dsmt4-migration-2026.12.03-SHA256SUMS
```

Extract the ZIP, open Terminal in its top-level folder, then run:

```bash
shasum -a 256 -c SHA256SUMS
mkdir -p output
java -jar lib/docx-html-math.jar \
  --patch-docx samples/sample-omml.docx output/native-omml.docx
python3 scripts/transpect/prepare_libreoffice_mathml.py \
  fixtures/dsmt4/chemistry-arrows/arrow-1.mathml \
  output/arrow-libreoffice.mathml > output/arrow-libreoffice.report.json
```

What the two examples show:

- The native-OMML example shows that the packaged JAR runs and passes a DOCX whose equations are already OMML through unchanged. It does not exercise binary MathType decoding, and it is not an acceptance check.
- The preparation example shows that the Writer adapter runs on a shipped sidecar fixture. A prepared MathML candidate remains `needs_review` until its content, editing and placement are checked in the target application.

Choose a new output path when running preparation again; the command never overwrites a file.

## Install the external decoder at the recorded revision

Binary MathType (OLE/MTEF) is decoded by the external transpect runtime, not by the packaged JAR. The JAR places the decoded MathML into the DOCX as OMML. The runtime is not bundled; install it from the extracted delivery folder:

```bash
git clone https://github.com/transpect/calabash-frontend.git tools/calabash
git -C tools/calabash checkout a4cf3ae17cf117100447744e285b92fce9e3699d
git -C tools/calabash submodule update --init --recursive
```

The complete recorded dependency graph and the two JAR SHA-256 values are in `docs/acceptance/dsmt4-2026-12-01/provenance.json` under `historical_from_parent.external_runtime`. Compare the checkout, the submodules and the two JAR hashes with that record before using a replacement runtime. The sidecars behind the snapshot were produced by this runtime; it was not run again for the 2026-12-01 snapshot. Maven's Saxon 12.9 belongs to the converter; the separate transpect runtime uses its recorded Saxon-HE 10.8 JAR.

## Convert a MathType DOCX for Word

With the runtime under `tools/calabash`, the one-argument wrapper does both steps on a private copy of the input:

```bash
bash scripts/transpect/convert_docx_to_omml.sh "/absolute/path/input.docx"
```

It writes `input-omml.docx` beside the source (or `input-omml-2.docx` and so on), keeps the source unchanged, and stores the sidecars and `conversion.log` in a separate `input-omml-work-…` directory. Read that log for retained OLE and skip reasons. `DOCX_MATH_JAR`, `MT_DIR`, `XMLCALABASH_JAR` and `SAXON_HE_JAR` override the default locations.

The same route as two explicit steps, with a fresh sidecar directory:

```bash
export MT_DIR="$PWD/tools/calabash/extensions/transpect/mathtype-extension"
export XMLCALABASH_JAR="$PWD/tools/calabash/distro/xmlcalabash-1.4.1-100.jar"
export SAXON_HE_JAR="$PWD/tools/calabash/distro/lib/Saxon-HE-10.8.jar"
bash scripts/transpect/generate_sidecars.sh \
  /absolute/path/input.docx "$PWD/output/sidecars" \
  "$MT_DIR" "$XMLCALABASH_JAR" "$SAXON_HE_JAR"
java -jar lib/docx-html-math.jar \
  --patch-docx /absolute/path/input.docx output/word-omml.docx \
  --mathml-manifest output/sidecars/manifest.tsv --patch-log-level summary
```

Read the patch summary and skip breakdown. Missing/unusable sidecars and unsafe placements keep the original OLE; counts are not semantic acceptance. Open the result in Word and compare it with the source.

The DOCX package can still contain the original MathType OLE data and preview images
after the converter replaces the corresponding objects in the document body with OMML.
The retained OLE count covers objects that the document body still references.

## Use the separate Writer route

Writer is served by a second route: prepared MathML imported as a LibreOffice Math object embedded in a Writer document (ODT). For a chosen sidecar under `output/sidecars/mathml/`, run `prepare_libreoffice_mathml.py` as above, import the prepared file into LibreOffice Math, and verify edit/save/reopen and placement when embedding it in Writer.

The adapter exists only for Writer's MathML import. Keep the original normalized sidecars for Word: a prepared file must not replace an entry of Word's sidecar manifest. A successful ODT check does not establish Writer DOCX import/export parity. This archive does not automatically rebuild whole Writer exam documents.

## Acceptance and limitations

[The 2026-12-01 snapshot](acceptance/dsmt4-2026-12-01/README.md) records, for the 265 MathType occurrences in the five original exams: **255 accepted, 10 `needs_review`, 0 failed, 0 unsupported**.

- **Output counts are not acceptance counts.** The outputs hold 260 native OMML conversions and 5 retained OLE objects. Five of the 260 OMML conversions are still `needs_review`.
- **The 10 exceptions** are listed in [exceptions.csv](acceptance/dsmt4-2026-12-01/exceptions.csv): 5 retained OLE objects (`li002`, `li003`, `li010`, `li011`, `li012`) and 5 presentation limitations (`hoa037`, `hoa042`, `hoa066`, `hoa067`, `hoa086`). Keeping an object is preservation, not editable conversion acceptance.
- **`hoa066` and `hoa067`** keep the source arrow `→` (U+2192) and remain `needs_review`: the arrow is shorter than in the MathType preview. The [QA follow-up of 2026-12-03](dsmt4_migration_acceptance.md#qa-follow-up-for-empty-label-arrows-2026-12-03) records why a longer arrow character was not adopted.
- **Scope.** 255 of 265 is not full DSMT4 support and not acceptance of the 32-exam corpus. Outside the five-exam subset, converted equations remain `needs_review`; `FULL_END_ONLY` remains unsupported. The rules are in [the support policy](support_scope_policy.md).
- **Writer.** The Writer evidence is for ODT documents with embedded LibreOffice Math. It says nothing about Writer opening or saving the Word DOCX, which has recorded limitations, or about a standalone LibreOffice Math session, which was not run for the latest promotions. Formula shapes outside the adapter's bounded rules are not covered.
- Pagination/font differences allowed by the support policy, B10 row-spacing changes and height phantoms are not additional work for this release.

Since the 2026.11.24 release, 17 occurrences moved from `needs_review` to `accepted`: 12 on 2026-11-30 and 5 on 2026-12-01. The [acceptance document](dsmt4_migration_acceptance.md) records the code changes and the evidence behind each step. The 2026-11-30 and 2026-11-24 snapshots are shipped unchanged as history.

## Rebuild the delivery ZIP from source

From a clean checkout of the release tag:

```bash
mvn -q clean package
python3 -m unittest discover -s tests
python3 -m unittest discover -s scripts/workflow -p 'test_*.py'
python3 scripts/workflow/run_modern_docx_omml_generated_output_gate.py
python3 scripts/workflow/run_modern_docx_omml_smoke.py
python3 scripts/release/build_dsmt4_bundle.py \
  --version 2026.12.03 \
  --snapshot docs/acceptance/dsmt4-2026-12-01/ \
  --guide docs/dsmt4_delivery_guide_2026-12-03.md \
  --out-dir out/releases/dsmt4-migration-2026.12.03
```

The builder records version `2026.12.03` with exactly this snapshot and guide and refuses another pair for it; `--snapshot` and `--guide` may be left out, and are spelled out here so the command shows what the bundle names. Without `--version` it still builds the 2026.11.24 profile with the 2026-11-24 snapshot and guide. A version it does not know needs both options.

The builder writes the Git revision, snapshot and guide into `BUILD_INFO.json`, rejects tracked working-tree edits and existing output files, and writes the ZIP, standalone JAR and external checksum file into the output directory. Rebuilt JAR hashes can differ because Maven archives include build metadata; use the published checksums to verify downloaded release assets.
