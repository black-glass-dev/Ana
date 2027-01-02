# Blood programming language — research & applicability to Unanamorphic

_Research date: 2026-12-30 → 2027-01-02 sources. Language version at research time: v0.0.19–v0.0.28 (first public release 22 Dec 2026)._

## What Blood is (verified facts)

- **Blood** is a general-purpose systems programming language from **Anomaly**
  (Kit Langton, the company behind the OpenCode coding agent).
  - Announced 7 Nov 2026; open-sourced **22 Dec 2026** (v0.0.19); rapid
    releases since (v0.0.28 by 2 Jan 2027). MIT licensed.
  - Repo: https://github.com/anomalyco/blood · Site: https://blood-lang.org/
- Compiles to **native code** (LLVM backend; needs Clang 16+) and
  **WebAssembly**. Compiler is self-hosted (written in Blood).
- Headline features:
  - **Memory safety via compile-time ownership** — no GC, no lifetime
    annotations (Rust-style lifetimes are absent; the checker infers borrows).
    ⚠ Upstream security policy admits the ownership checker "still accepts
    some unsafe programs".
  - **Typed effects**: functions declare `needs { std.sys.Fs }` (services used)
    and `fails { IoError }` (errors raised); callers `provide` implementations —
    compile-time dependency injection, tests can substitute fake disks/clocks.
  - **Verification built-in**: refinement types (`type Percent = u64 where
    self <= 100`), property-based tests with shrinking, deterministic task
    scheduling, model checking (`verify` library).
  - **Linear types** (files/tasks must be consumed exactly once), integer
    overflow traps in release, incremental checks (`blood check` reuses
    results), no-semicolon syntax, dots for paths, `let` is mutable.
- Speed claims & third-party re-runs (Dec 2026):
  - bgrep (Blood) vs ripgrep: 1.2–3.4× faster depending on test/version;
    partly from multithreading ripgrep doesn't do.
  - JSON filtering: ~13–15× faster than jq (confirmed by two reviewers).
  - vs Rust build times: **slower** for dev/release builds; check-after-edit
    much faster. "Faster than Rust" is NOT established by independent reruns.
  - Stable sort 3M numbers: 6.3× SLOWER than Rust in one reviewer's table.
- Platform support (from README/tutorial, v0.0.25):
  - macOS 15+ (Apple Silicon), Linux x86-64/arm64 (glibc 2.27+, Clang 16+),
    Windows **experimental**.
  - **No Android/NDK target documented. No iOS target documented.**
- Project maturity flags (upstream's own words): **early pre-alpha**, will
  change a lot, **no backward compatibility before 1.0**, cryptography/TLS
  unaudited ("do not use in production"), **outside pull requests are not
  accepted**, no public roadmap.
- Other references used: broikos.gr hands-on (v0.0.28),
  developersdigest.tech benchmark rerun (v0.0.21), jamesm.blog timeline,
  hol.org tutorial (v0.0.25, syntax source for our experiment).

## Applicability to the Unanamorphic Android app — decision

| Area | Verdict | Why |
| --- | --- | --- |
| App UI/playback (Kotlin) | **Not possible today** | Android app code must be Kotlin/Java; Blood has no Android runtime/interop |
| NDK maths core (C++17) | **Not possible today** | No Android/bionic target documented; stdlib requires glibc 2.27+ desktop; no FFI story to JNI yet; pre-alpha stability |
| Export pipeline (MediaCodec) | Not possible | Same as above; also needs platform APIs Blood can't reach on Android |
| **CI-side maths verification** | **Adopted (experimental, non-blocking)** | Linux x86-64 CI runners ARE supported → we ported the anamorphic aspect/output-size maths to Blood with property-style tests; runs as a separate `continue-on-error` job so the main build is never at risk |
| v2 tooling (future) | Candidate | CLI tools around the app (crash-report analyzer, test-signal generator) could be written in Blood once it reaches beta/1.0; WASM output could power a browser demo of the lens maths |
| Revisit trigger | — | Blood 1.0 / Android or NDK target / stable FFI / outside PRs accepted |

## What we shipped from this research

- `blood-experiment/unanamorphic.blood` — a faithful Blood port of the core
  geometry maths (`display_aspect`, `compute_output_size`, even-dimension
  rule) with tests for the documented cases (16:9×1.33→2554×1080,
  target 2.39 on 1080h→2581×1080, cap down-scaling). Pure functions: no
  services, no failures — exactly the subset where a pre-alpha language is safe.
- `.github/workflows/blood-research.yml` — installs upstream Blood from
  GitHub, creates a throwaway project, swaps in our source, runs
  `blood check` / `blood test` / `blood run`, and writes a step summary.
  The job is `continue-on-error`: results are reported but can never break
  the main APK build.

## Honest bottom line

Blood is real, unusually well-tooled for its age, and promising for
CLI/systems tooling — but in late Dec 2026 / early Jan 2027 it **cannot be
used inside this Android app**: no Android target, pre-alpha with no
compatibility promise, self-admitted safety gaps. We use it where it IS safe
(CI-side maths verification experiment), track it, and will adopt it for
companion tooling the moment a stable version supports what we need.
