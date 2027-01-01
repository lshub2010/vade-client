# Web Kotlin label review (offline, candidate-specific)

Run this **additional** check against the exact Web ZIP being considered. It does
not replace the four-asset manifest, map/notice checks, independent review of
debug artifacts and other content, or runtime testing. It is not connected to
publishing; an exit code of zero is never permission to distribute anything.

Use a trusted, reviewed copy of the checker, its catalog and client_release.py.
Get the full client/Core revisions, target, run and ZIP SHA-256 independently
from the actual candidate build and verify its manifest and gitlink separately.
The checker binds those inputs, not the provenance of the build itself.
For private calibration use target linux and run local; neither substitutes for
a Windows release candidate. Use a private working directory, not a public log.

Supply exactly the hash-pinned KLIBs in web_labels.json and the two original
KAR.XZ downloads for transformed inputs, as separate regular files. Use the
build's verified dependency artifacts, not arbitrary replacements. No network
or extraction is needed. For example, using Bash arrays of private file names:

~~~bash
args=("$ZIP" --client "$CLIENT" --core "$CORE" --target "$TARGET" --run "$RUN"
      --zip-sha256 "$EXPECTED_ZIP_SHA256" --klibs "${KLIBS[@]}" --kars "${KARS[@]}")
python tools/check_web_metadata.py "${args[@]}" > pending.json
~~~

- **3** is pending, not a pass. Save the exact LF bytes. No approved digests
  are bundled. An independent reviewer must inspect the original inputs,
  ZIP and inventory, including each supplier, occurrence count, section,
  staging suffix and virtual FS literal. A new ZIP, identity, build target or
  catalog requires a fresh review. Counts come from the artifact, not a fixed
  threshold. The reviewer supplies the exact reviewed record and its SHA-256
  via an independently trusted channel. Never derive the trusted value from
  the pending record or the artifact under test in a verification job.
- **2** blocks the candidate, including an unknown label, path, unsupported
  packaging/toolchain shape, missing evidence or mismatch. No wildcard
  exception, runtime string replacement or source-map rewrite is supported.
- **0** means only that a **previously reviewed** inventory was reproduced:

~~~bash
python tools/check_web_metadata.py "${args[@]}" --receipt reviewed.json \
  --reviewed-sha256 "$INDEPENDENT_REVIEW_SHA256"
~~~

The initial supplier catalog was derived offline from 17 public KLIBs whose
SHA-256 matched Gradle module metadata plus two transformed KLIBs whose
regular member names and bytes exactly matched the Wasm subtrees of two
metadata-pinned Miuix archives. Revalidate the upstream metadata independently
before trusting or changing any catalog pins. Each vendor key is the digest of
one complete emitted path; scope is the digest of the Kotlin file-symbol
owner. The checker requires a byte match in the pinned supplier and restricts
these labels to section 2 immutable Kotlin external-reference globals. Project
and loader suffixes are separately hashed under a neutral staging root bound
to the first eight hex digits of the candidate. An unrecognized staging path,
including a Windows builder's local path, blocks rather than inheriting the
Linux classification. A different shape needs separate investigation.

The candidate workflow packages the completed production distribution once,
using a seekable ZIP with sorted forward-slash filenames and fixed timestamps:

~~~bash
python tools/pack_web.py composeApp/build/dist/wasmJs/productionExecutable "$NEW_ZIP"
~~~

Use a trusted, clean build directory and a fresh file outside it. The packer
rejects unexpected files (including hidden files) rather than deleting or
omitting them. If Gradle emits `composeResources/`, it must contain exactly
one of two exact directory sets listed in `pack_web.py`: the previously
reviewed seven namespaces, or those seven plus all eight empty namespaces
from Tabler 2.2.1 (base/filled/outline), Backdrop 2.0.2, Shapes 1.2.1 and
Haze 2.1.0 (base/blur/utils). Each of the eight Wasm dependency resource ZIPs
contains only a parent directory and its empty child. These directories
contribute no ZIP entries. Reject partial mixtures, extra directories, links
and any content, including hidden files.
The packer checks structure, exact payload round-trip, maps and required
notices. The fixed headers do not make the compiler output reproducible or
remove absolute paths from the JS/Wasm payload. Review that exact ZIP as above;
never repackage or rewrite it during promotion. The hosted candidate builds the
Web ZIP at the canonical Linux stage; Windows checks its same-attempt producer
digest and exact archive layout before copying the same bytes into the
four-artifact set. That handoff does not approve Kotlin labels or runtime.
Any independently produced Windows Web ZIP still needs its own label review. Run the packer tests with
`python -m unittest discover -s tools/tests -p test_pack_web.py`.

The strict reader verifies the simple classic ZIP layout before decoding any
member. It accepts only the listed asset names, stored or raw-deflate data,
and matching local/central headers without extra fields, comments, gaps or overlaps.
Input
and total output limits are both 32 MiB, with at most 16 MiB per member.
For deflate it checks actual length, CRC, the exact end of the stream and
absence of trailing compressed bytes. The same decoded body feeds the
map/notice rules. The original release manifest's map-only reader also bounds
directory and member reads; it preserves compatibility with regular folder,
comment, local extra-field and data-descriptor ZIPs but is not strict label or
byte-stream verification.

The supplier parsers are for trusted, immutable pins only. They check each
raw download's SHA-256 before parsing it, limit XZ decoder memory and output,
and bound member reads. Do not pass unpinned or third-party catalogs to those
parsers. An independent reviewer authenticates any change to the pins.

The residual scan covers known file symbols and common build roots, not all
encodings, arbitrary strings, secrets, licenses, or Wasm validity. Run the
offline fixtures with:

~~~bash
python -m unittest discover -s tools/tests -p test_web_metadata.py
~~~
