# Architectural decisions

A log of settled design questions — what was decided, what was
considered and rejected, and why — kept separate from `CLAUDE.md` so
that file can stay a current-state reference instead of a running
history. Check here before re-proposing something that looks like an
obvious improvement; it may already have been tried, or deliberately
rejected, for a reason worth reading first.

Format per entry: what was decided, what it was decided against (if
anything), and the one or two sentences of *why* that actually matter
for judging future edge cases. Not a full narrative — see `git log`/
`CLAUDE.md`'s own section for a given mechanism if you need the full
story behind an entry here.

New entries go at the top, though in practice each editing session's
own entries get appended as their own block rather than merged into
strict global date order — check dates within a block, don't assume
the whole file is sorted. `CLAUDE.md`'s historical narration is not
rewritten proactively on its own — only when whatever it describes is
next touched anyway, or on request (its own "Wave 1" through "Wave 7"
section was extracted here on 2026-09-17, see the bottom of this file
— that was the first such pass; any *other* still-narrated aside
elsewhere in `CLAUDE.md`, e.g. inside "Session, the versioned repo, and
playback"/"Conductor"/"Wall", is still untouched and stays that way
until it's next touched for unrelated reasons).

---

**2026-09-30 — the live engine is one sender thread reading `core.events` streams 100 ms ahead; the go-block-per-voice engine is gone.**
`core.engine` replaced `core.async-engine` (~2,400 lines -> ~500): each
top-level voice is a `core.events` stream, and one thread per engine
queues what falls within the lookahead (note-on/off, conductor signals,
voice start/end) and performs each on time. Gains: one timing path
instead of a hold per note per voice, exceptions reported instead of
vanishing inside go-blocks, a negative `:micro` can move a note early,
and the one-note prefetch (with its own staleness checks) is no longer
needed. `schedule-tx!` is decided when the boundary is computed, not
when heard (chosen over re-computing a voice's queued events): a
cutover armed less than a lookahead before a voice's crossing catches
its next one. Found while testing it: computing a boundary event had
applied the cutover, so it landed one note early — the hook now runs
only after the boundary's own event, when the reader reads on. Kept
from the old engine: a container's children are looked up when the
voice enters it, so a cutover reaches material read after the boundary
(the next pass of a loop), not siblings already resolved. Voices no
longer carry atoms (`voice-at` returns a plain map); the old engine's
`:view` atom tests were rewritten to check what is actually played.

**2026-09-29 — `core.events`: a Form's performance as a lazy, time-ordered seq of events, first used for MIDI-file rendering; the live engine keeps its go-block voices for now.**
The model is Tidal/Strudel's "query a pattern for a time span", narrowed
to forward-only: live trees keep a per-voice cursor and draw from an
RNG, wall fns rewrite groups as they play, and `schedule-tx!` switches
material at a boundary, so random-access queries would need every
generator seeded by position — a rewrite for no gain, since a forward
stream already gives early notes, rendering, sleep-free timing tests and
boundary swaps. Built beside the engine, not in place of it, so it could
be checked against `display` and real playback first. Replacing the
voices with one dispatcher that reads ~100ms ahead is the next step, and
has one question to settle: with lookahead, a boundary is *computed*
before it is *heard*, so a `schedule-tx!` placed inside that window
would take effect late. Rejected for now: a separate scheduler process
(OSC to Go, à la Sonic Pi) — the timing problems were structural, not
the JVM's.
Found on the way, and fixed in the engine: after a `:PAR`/`#{}` the
parent voice's clock stayed at the fork's start, so the notes after the
block were released the instant they sounded until the clock caught up
(`[ {[c4 d4] [e4]} g4 a4 ]` played `g4`/`a4` for ~0.1ms). `display` had
reproduced that on purpose; both now continue after the branch that
ends last (`continue-after-fork!`).
`display` became structure only — which voice plays what, as musics
text, no time — and the timed version moved to `display-timed`. Not
rebuilt on `core.events`: kept as its own walk of the timing rules, so a
test comparing the two catches a rule changed in one and not the other;
built on events it would agree with them even when both were wrong.

**2026-09-23 — `musics.lang`'s `run-repl-loop` reads via a real JLine 3 `LineReader` (new `org.jline/jline` dependency) instead of a bare `read-line`, giving up/down-arrow history (persisted to `~/.musics-lang-history` across sessions) and ordinary left/right-arrow line editing.**
Decided against: hand-rolling history/line-editing over raw terminal input, or leaving `read-line` as-is and treating "no history" as an acceptable limitation of a REPL nested inside another REPL.
Why: a bare `read-line` has none of that -- no arrow-key recall, no in-line editing beyond whatever the raw terminal happens to do -- a real, felt gap against `lein repl`'s own prompt (backed by `reply`/JLine already) sitting one level up. JLine's `.system true` terminal attaches to whatever's actually connected, so the same code path serves both `-main`'s standalone process and `repl!`'s nested case -- confirmed safe for the nested case specifically because the OUTER reply/lein-repl loop is simply blocked, not itself reading stdin, for as long as the nested loop runs (the exact reasoning `(mu!)`'s own nested `clojure.main/repl` already relies on). Ctrl-C now clears the line and reprints a fresh prompt (an ordinary shell's own behavior) rather than either doing nothing (bare `read-line` has no Ctrl-C handling of its own to speak of) or exiting; only Ctrl-D/`bye` still exit.
**Root cause confirmed** (follow-up the same day, once the user reproduced the same dumb-terminal fallback in their own REAL terminal, not just this project's agentic sandbox — so it was never a sandbox artifact): `System.console()` returns `nil` under plain `lein run`, in both environments, and JLine's own `TerminalBuilder` treats that as "not a real terminal" regardless of which underlying provider (`ffm`/`jni`/`jna`/`jansi`/`exec`) is forced — every one of the five reports `type: dumb` with no exception at all when tested directly, ruling out any single provider being the culprit. `lein run` spawns the JVM as a genuine child process rather than exec'ing it in place, which is exactly the kind of process-launch wrapping known to break `System.console()`'s own detection even with a real terminal attached upstream. `lein trampoline run -m musics.lang` (execs java directly, replacing the `lein` launcher process rather than spawning a child of it) was confirmed live, in the user's own real terminal, to fix it — `System.console()` non-nil, arrow-key history genuinely working. `print-dumb-terminal-hint!` now tells the composer this directly the moment it's detected, rather than leaving them to wonder why arrow keys print raw escape codes.

**2026-09-23 — `musics.lang`'s prompt drops stack depth (`vocab<depth>` → `vocab>`); `run-repl-loop` moves it into a new `" ok<depth>"` trailer printed after a line actually runs, instead.**
Decided against: keeping depth in the prompt as before, or dropping it from the REPL's own output entirely.
Why: requested directly, splitting one piece of information (the vocabulary you're in, which only changes on `IN:`) from another (how many items are on the stack, which changes on every single line) that had been living in the same prompt string despite changing at completely different rates. `ok<depth>`, computed fresh right after `run-string` returns and printed alongside the plain `ok`/error trailer `run-repl-loop` already prints, keeps the same information available without it churning the prompt itself on every line. `doc/musics-course.txt` (72 occurrences) and `doc/parse.txt` (22) both used the old `vocab<depth>` shape throughout every transcript — mechanically corrected (`scratchpad<N>`/`my-shapes<N>` → `scratchpad>`/`my-shapes>`, a safe substitution since removing a depth number never changes what a transcript actually demonstrates) plus a hand rewrite of `musics-course.txt`'s own section 1 opening, which specifically taught stack-depth awareness by "watching the prompt's own `<depth>` change" — a mechanism this change removes. Neither doc's own transcript convention was changed to show the new `" ok<depth>"` trailer, since both have always used `run-string` directly (bypassing `run-repl-loop`'s own read/print loop entirely) rather than replaying a literal interactive session — that convention predates this change and stayed as it was, now noted explicitly in `musics-course.txt`'s own header so a reader isn't left wondering why the trailer never appears in transcripts.

---

**2026-09-23 — `project.clj` gains `:main musics.lang`, so bare `lein run` (no `-m musics.lang`) launches the musics.lang REPL directly.**
Decided against: also doing the fuller `lein uberjar`/AOT/`:gen-class` work needed for a genuinely standalone `java -jar ...` executable, in the same pass.
Why: bare `lein run` failing at all ("No :main namespace specified") was a real, felt rough edge, and fixing it needs nothing beyond this one key — `lein run`/`lein trampoline run`/`lein repl` all dynamically require and invoke `:main`'s namespace, no `:aot`/`:gen-class` needed for any of those three tasks (only `lein uberjar` would need that, and wasn't asked for in this pass — scoped down deliberately, on request, rather than assumed). Confirmed live that `:repl-options {:init-ns user}` still wins over `:main` for `lein repl` specifically (`lein repl` still starts in `user`, unaffected) — `:main` only changes what a bare `lein run` targets. Real interactive history still needs `lein trampoline run` specifically, same as before this change (see the entry just above) — `:main` fixes *which* task launches the REPL, not *how* that task's own subprocess gets its terminal.

---

**2026-09-19 — `musics.ebnf` moved to a GUIDO-flavored bracket/accidental scheme: Context `{ }` → `^{ }`; Parallel `(par ...)` → bare `{ }` (its own earlier spelling); accidentals GUIDO-only (`#`/`##`/`&`/`&&`/`n`); `times`/`tuplet` removed outright in favor of a note's own `*Ratio` duration suffix (`c4*1/3`); `transpose`/`repeat`/`alternative`/`grace`(+4 synonyms)/`reverse`/`chordmode` revert from Lisp prefix calls back to backslash commands (`\transpose c d ( ... )`, `\repeat volta 2 [ ... ]`).**
Decided against: keeping the Wave 6/7 Clojure-flavored scheme (`(par ...)` Parallel, bare-word Lisp-call commands, Dutch/English/LilyPond accidental letter suffixes) that CLAUDE.md's own "Grammar" section still narrates in detail as current.
Why: not otherwise recorded at the time of this entry (added retroactively, once the gap between this commit and CLAUDE.md's still-unrevised "Grammar"/"Shape of the system" prose was found) — see commit `33d4ec5`'s own message for the full worked rationale (GUIDO's own bracket/accidental conventions, and `*Ratio` closing the times/tuplet gap without a dedicated command). Flagging here mainly so this move has a decisions.md entry to point to at all: CLAUDE.md described the PRE-revert (Lisp-call, `(par ...)`, Dutch/English-accidental) state as current for three days after this commit landed, a real, confirmed staleness gap this entry and the accompanying CLAUDE.md pass (2026-09-22) closed. `!language:`/`accidental-tables` (Dutch/English/nederlands pitch-language switching) is a SEPARATE, still-open staleness gap this pass did not close — CLAUDE.md's "Multi-measure rests, pickups, and pitch languages" section's third bullet still describes a mechanism this same commit's own message says was removed (`Accidental` is GUIDO-only now, no letter-suffix regex survives) — needs its own pass.

**2026-09-22 — musics.ebnf's line comment reverts from `;` (real Clojure's own spelling, introduced by `d0d8b90`'s "radical/Clojure-flavored" migration) back to `%...` (`%(?!\{)[^\n]*`, its own pre-`d0d8b90` spelling) — every real `;`-comment usage under `mus/` migrated to `%` in the same pass; `musics.core/parse` gains a new `:all-ids` key, and musics.lang's own `parse`/`parse-notation`/`s!`/`parse-file` push every id a parse touched (top-level AND nested, structural order) as separate stack items instead of one `{:ids ids}` map — with an isolated bare top-level leaf's own auto-wrap id replaced by the leaf value itself, never surfaced as an id at all.**
Decided against: keeping `;` as line comment (with `%` only for line comments as an ADDITIONAL, second spelling) so nothing already using `;` would need migrating; keeping musics.lang's `parse` family returning one `{:ids ids}` map per call, with `>ids`/`first` as the unpacking idiom.
Why: `;` colliding with musics.lang's own `#: ... ;` span terminator was a real, confirmed, user-facing gotcha (see `doc/parse.txt`'s own section 3, written the same day) — a bare `;`-comment at depth zero inside a `#: ... ;` span silently truncates the span early, since the scanner can't tell "start a comment" from "end the span," both being the same character. Reverting to `%` removes the collision entirely rather than working around it with depth tricks. Keeping `;` as a second, redundant spelling was considered and rejected — this project's own stated position against back-compat shims, and the fact that `%(?!\{)`/`%{ ... %}` already fully cover both comment shapes on their own, meant a second spelling wasn't earning its keep once the collision was the actual reason to move. Migrating `mus/`'s own 13 example files (their only real `;`-comment usage anywhere in the repo -- `data/`/`test/resources/musics/` had none) was a mechanical, fully-reparsed-and-verified pass, not left half-done.

The `parse`/`:all-ids` stack change (musics.lang side) was requested directly, independent of the comment-character question, in the same session: bundling several touched ids into one `{:ids ids}` map made every id but the whole map itself inaccessible without an explicit `>ids`/`first` unpack step, and `:ids` (top-level-only, still `musics.core/parse`'s original key, kept unchanged for every existing caller e.g. the GUI) already hid a Parallel's own named branches from anything reading just `:ids`. `:all-ids` is `musics.core/parse`'s own new, additive key — a depth-first, written-order walk from `:ROOT` collecting every id `changed-ids` (the existing, unordered-set diff) actually touched, so a top-level container's id always precedes its own nested ids (`{ [a: c4] [b: d4] }` → `[:p1 :a :b]`, not just `[:p1]`). `>ids` itself was removed from musics.lang's `parse` vocabulary once it had no remaining producer to unpack. `try-parse`'s own one-line help text was corrected in the same pass (it never returned `{:ids ids}` at all, contrary to what it claimed — see the leaf-substitution note below for why this was caught only by testing live).

The further leaf-substitution refinement (an isolated top-level leaf pushes the LEAF, not its wrapper's id) was also requested directly: a bare `c4`'s auto-wrap (`flat-tree-walker/wrap-bare-leaf`, from the 2026-09-22 `TopElement`-Leaf entry above) is pure plumbing the composer never asked to name or address again -- unlike a real, composer-written `[ ]` Sequence or `{ }` Parallel, which the composer DID choose to make addressable. `wrap-bare-leaf` stamps its own throwaway container `:bare-leaf-wrapper? true` (never set on an ordinary explicit `[ ... ]`, even a one-child one, since that goes through `walk-element`'s own `:Sequence` case, never `wrap-bare-leaf`) — `:all-ids`'s own collection walk substitutes the wrapper's one leaf value in its id's place whenever it sees that flag, so `"c4 d4 e4" parse` leaves three raw leaf maps on the stack, while `"[c4]" parse` (the SAME single note, but deliberately wrapped by the composer) still leaves its own real id, `:s1`.

**2026-09-22 — `TopElement` now includes bare `Leaf` (Note/Chord/Rest/Drum/MultiRest); `flat-tree-walker/walk` auto-wraps a bare top-level Leaf in its own one-child `:SEQ` Sequence rather than walking it directly.**
Decided against: reverting the whole `TopElement` restriction (re-admitting `Instruction`/transient `Command`/`Reference`/`VarRef` too), or carving a dynamic-free-only exception directly out of `Leaf`'s own grammar rule.
Why: only a bare `Leaf` was actually needed — the other three still have their own confirmed-live write-path into `:ROOT` and none of that changed. A note-glued dynamic (`c4\f`) can't be split out of `Note`/`Chord`'s own grammar rule without much deeper surgery (`NoteSuffix*` is part of the rule itself), so the walker auto-wraps any bare top-level Leaf in an ordinary auto-id'd Sequence instead, reusing `:Sequence`'s own push/walk/pop idiom — the wrapper gets its own genuine `:context`, so `apply-note-dynamics!` mutates that, never `:ROOT`. Verified live, not just reasoned: parsed a bare `c4\f`, confirmed `:ROOT`'s own `:volume` stayed at its unmodified default both immediately after and after a second, unrelated bare note, while the returned wrapper id's own `:volume` correctly reflected forte. One real consequence: several bare leaves with no `[ ]` (`c4 d4`) become two separate one-note Sequences, not one — `[ ]` is still required to group leaves together.

**2026-09-17 — `core.repo`'s two-phase staging (`begin-staged-tx!`/`stage!`/`commit-staged!`/`abort-staged!`) was removed; `musics.core/parse` commits immediately, one atomic swap!, instead of staging under a `sid` for a separate `commit!`/`abort!` call to resolve later.**
Decided against: keeping stage/commit/abort as three genuinely separate steps.
Why: the two-phase dance's only real job — several ids from one `(parse ...)` call landing together, atomically — is already covered by a single immediate multi-id `swap!`/`merge` (`commit-many!`), with no separate open/hold/abort lifecycle needed to get it. A rollback was never actually the intended use in practice — a parse that comes out wrong is fixed by re-parsing under the same id, not by aborting a not-yet-visible staged value — so the extra state (`:sid`, `pending`, `abort!`) was pure ceremony around an atomicity guarantee `commit-many!` already provides directly. `musics.core/parse`'s own return shape dropped `:sid`/the staged-vs-committed distinction accordingly.

**2026-09-17 — Each voice carries its own `:view` (a frozen snapshot of the repo, captured once at birth) instead of a per-voice `:tx` number; committing auto-advances the one remaining `play-tx` pointer instead of leaving it wherever it last pointed.**
Decided against: keeping a per-voice `:tx` integer that a voice re-resolved against a versioned store, and requiring an explicit `(play-latest!)` call after every commit to keep new playback current.
Why: once every commit already needs to land immediately and visibly, a voice needs isolation from LATER edits, not a number to re-look-up — capturing the current value once, as a plain immutable map, gives that isolation for free via ordinary Clojure persistent-data-structure semantics, no tx-numbering machinery required. Auto-advancing `play-tx` on every commit closed a real, confirmed-live footgun: forgetting the explicit `(play-latest!)` step after a commit silently left the *next* `play` call performing stale content, with no error — the fix made "committing" and "a fresh voice sees it" the same moment, always, while a voice already mid-performance stays completely unaffected (its own `:view` never moves on its own).

**2026-09-17 — `core.repo` collapsed to a flat `{id -> node} `map with no history dimension at all — `as-of`/`history`/`latest-tx`/`view`/`RepoView`/the `play-tx` pointer itself are all removed, not just superseded.**
Decided against: keeping tx-numbered history reachable (an explicit `tx` argument on every inspection fn, `as-of`/`history` for time-travel) even after `play-tx` itself had become redundant with "whatever's currently committed."
Why: once every commit lands immediately and a voice's own `:view` (not a tx number) is what actually provides isolation from later edits, nothing left in the project ever read a PAST commit again — grepped and confirmed before removing anything, not assumed. Retaining history nothing could reach was pure cost: memory (every past value of every id, forever), and a whole extra optional-trailing-`tx`-argument dimension on roughly a dozen `musics.core`/`input.forth`/`core.wall` functions, all to serve zero real call sites. A caller who wants to keep an old value already can, the same way any Clojure value is ever kept (`(def v0 (sq :id))`) — that's not a capability this removal took away, since `sq`'s own result was already a frozen snapshot before and after. `core.repo/registry` (a thin accessor FUNCTION, not a bare `def` alias) replaced `play-tx` as the one thing a fresh voice's own `:view` snapshots from — a function specifically so it still re-resolves `core.registries/*repo-registry*`'s current dynamic binding at call time rather than freezing onto whatever the root binding was at namespace-load time; confirmed directly that a bare var alias would silently ignore a test's own `binding`, not just reasoned as a risk. One real bug surfaced mid-refactor and was caught before shipping: `core.repo/reset-all!` briefly delegated wholesale to `core.registries/reset-all!` (which also wipes `core.wall`/`core.conductor`/`core.adviser`'s own state), rather than resetting only the repo registry the way it always had — narrowed back once a test (`persist-session-round-trips-a-factory-built-algo-assignment`) failed specifically because a `(repo/reset-all!)` call was silently wiping more than it should have.

---

**2026-09-03 — Filters became one general engine (`gate`) + a registry of named criteria + `configure-preset!` presets; a whole-project survey found five other superficially similar cases and deliberately left all of them as plain functions.**
Decided against: applying the same general-engine-plus-registry refactor project-wide once the pattern was found once (`algo.random`'s own `lo-emph`/`mean-emph`/`hi-emph`, `algo.common.zfilter`'s own `smooth`/`momentum`/`memory`, `rising`/`falling`, `random-walk`/`biased-walk`, `algo.common.trig`'s own `cosr`/`sinr`/`tanr` were all found to have the identical shape — one general engine, several fixed-parameter variants).
Why: the filters are independently *played* algorithms (`:algo [:loFilter 67]`) — genuinely benefiting from being nameable/switchable via `configure-preset!`, the same real reason `weighted-shuffle-algo`'s own distribution argument already works that way. The other five cases are all plain building-block *values* — nothing anyone independently plays or configures via a preset, just occasionally handed to something else (`register-distribution!`, `smooth-pitch-algo`) when actually needed, which they already support fine as ordinary functions. Turning three one-line functions into a registry entry + factory + `configure-preset!` call trades trivial duplication for genuine indirection with no real payoff — directly against this file's own house rule (`CLAUDE.md`: "three similar lines is better than a premature abstraction").

**2026-09-03 — `gate` operates on a Leaf's own FIRST pitch only; per-chord-tone filtering (gating each pitch of a chord independently, the earlier `pitch-filter`'s own behavior) was dropped.**
Decided against: preserving the earlier version's own "a chord is filtered pitch by pitch" behavior in the new general engine.
Why: per-chord-tone splitting only ever applied to the pitch-range criteria (`:lo`/`:hi`/`:window`/`:pitch-class`) — `interval-filter`/`probability-filter` already operated on the whole Leaf. Unifying six criteria under one engine needs one consistent contract; whole-Leaf pass/fail is simpler and uniform across every criterion, matching the broader simplification this whole redesign was already committed to.

**2026-09-03 — `select-fn` receives `raw-prev` (the immediately preceding Leaf in the ORIGINAL sequence); `on-reject :hold` uses a separately-tracked `last-sounding` — two different notions of "previous," not one.**
Decided against: a single "previous" value serving both needs.
Why: `interval-filter`'s own criterion needs the RAW previous Leaf regardless of whether it was itself kept or rejected (an excluded note still counts as "the previous one" for the next note's own interval check — matches the original source email's own zip-over-raw-sequence semantics, confirmed before this redesign). `:hold` needs something different: the pitch of whatever ACTUALLY sounds immediately before this note in the OUTPUT, so a run of several consecutive rejections correctly chains back to the same real note rather than each hold re-anchoring to the previous hold's own (already-substituted) pitch. Verified live before writing real tests: `[60 67 72 50]` filtered at cutoff 65 with `:hold` produces `[60 60 60 50]` with `:tied` `[false true true false]` — both rejected notes correctly hold the ORIGINAL 60, not a chain of re-anchored holds.

---

**2026-09-02 — Micro-timing (`:micro`/`:humanization` context keys) can only ever DELAY a note's onset, never anticipate it.**
Decided against: porting the source design email's own `push`/`pull` symmetric-offset model, or trying to let `:micro` reach negative enough to fire a note early.
Why: `play-event!` has never had a wait of its own before sending note-on — it fires the instant its go-block runs, relying entirely on the previous note's own hold landing at the right wall-clock moment. There is no earlier instant left to reach back to once execution is already there, so a negative offset is structurally impossible without adding a genuine look-ahead/buffering scheme (a much bigger change, out of scope here) — clamped to 0 instead of silently ignored or, worse, becoming a negative timeout. `:humanization`'s own jitter is scaled the same way, onto a fixed `humanize-max-jitter-secs` (0.05s) — a deliberately chosen, not rigorously derived, "roughly the upper end of ordinary human timing variability" constant.

**2026-09-02 — A note's micro-timing offset never touches the voice's own running `:clock`/`:structural` atoms.**
Decided against: applying the offset directly to `@clock` before computing this note's own timing targets.
Why: `:clock` is what every SUBSEQUENT note's own nominal onset is computed from — perturbing it would compound one note's own local delay into permanent drift for the rest of the voice, and would make every note's own offset depend on whichever offsets came before it rather than staying independent. The offset is applied only as a local target for THIS note's own scheduling (`onset-target`/`played-target`/`full-target`), computed from `onset` (the clock's own value at entry) plus the offset, entirely separately from the clock's own advancement at the end of `play-event!`, which still adds `(:dur-secs midi)` to whatever `@clock` already held — the unperturbed value.

---

**2026-09-02 — `weighted-shuffle` picks its next output element from what's remaining, never sorts by an independent per-element key.**
Decided against: the more obvious-looking construction — draw one independent key from the distribution per element, sort by the keys. Tried first, in a throwaway probe, before writing any real code.
Why: ranks of i.i.d. continuous draws are uniform over permutations no matter the marginal distribution's own shape — a real, checkable probability fact, confirmed with a 20000-trial probe before deciding anything: `uniform` and `algo.random/lo-emph` came back statistically indistinguishable (1.9456 vs 1.9395 average displacement) under the sort-by-key construction, meaning the distribution's own shape would have been silently irrelevant to the result. The construction actually used — repeatedly draw the *next* output index from `(dist-fn 0 n)`, `n` the current remaining count — does respond to the distribution: with `lo-emph` (peaked low) it clearly preserves more of the original order than `uniform` does (1.26 vs 1.94 in the same probe), and with `uniform` it reduces to the same permutation distribution plain Fisher-Yates produces (1.9422 vs 1.9449), confirming it's a genuine generalization of shuffle, not an unrelated thing that happens to also permute. See `algo.common.reshape/weighted-shuffle`'s own docstring.

**2026-09-02 — A composite wall-fn factory resolves a named argument (e.g. a distribution) against its own registry, eagerly, inside the factory itself — not lazily inside the wall-fn it returns.**
Decided against: letting an unregistered name fail wherever the returned wall-fn first actually gets called.
Why: a wall-fn runs deep inside a live voice's own `go-block`; a thrown exception there is swallowed silently rather than surfaced (confirmed elsewhere in this project, not assumed here). Checking `core.wall/distribution-fn` inside the factory itself, before ever returning a closure, means an unregistered name degrades to identity with a console warning *at assignment time* — the same "degrade and warn, never throw from inside a live voice" policy `core.wall/apply-factory` already has for every other composite-resolution failure mode. See `algo.common.reshape/weighted-shuffle-algo`.

**2026-09-02 — Distributions get their own, third registry (`*distribution-registry*`), separate from `*algo-registry*`/`*preset-registry*`.**
Decided against: reusing the algo registry itself (registering a distribution as if it were a wall-fn).
Why: a distribution is a plain `(lo hi) -> value` sampler (e.g. `algo.random/lo-emph`) — it has no `(nodes ctx voice) -> nodes'` shape at all, so it isn't a wall-fn and calling it as one would be a straightforward category error. This is the concrete first case for "algorithm composition specified declaratively, not just parameters" (see the session that produced it): a composite factory (`weighted-shuffle-algo`) needs to resolve one of its own arguments *by name* against something that isn't repo material and isn't another wall-fn either — a third, independent axis of "reference something named," alongside `configure-preset!`'s existing repo-material resolution.

---

**2026-08-29 — Look-ahead: one-note-ahead single-slot design, not a whole-bar batch with a scanning coordinator.**
Decided against: the first working version — a shared coordinator scanning every voice on a tick, dispatching threads that computed roughly a whole bar ahead into a per-voice `{:cursor :pending :gen :inflight?}` map.
Why: that shape had a real, structural hazard — two different threads (the voice's own goroutine, and the coordinator's dispatched thread) mutating shared, multi-field per-voice state — and it produced a genuine bug on nearly every attempt to close it: a stale-snapshot lost-update in the consume path, an unconditional wipe of still-valid data on rearm, a replace-instead-of-append in the dispatch path, and a "first entry must match" check that (correctly, once fixed) had to become "search past stale leading entries." Each fix patched one symptom of the same root cause. The rebuilt version removes the hazard structurally instead: precompute exactly one leaf ahead (never a whole bar), hold it in a single slot (empty or one leaf's worth, nothing to split/append/search), and invalidate it eagerly via `add-watch` on the two things that can make it stale (`:tx` per voice, `:algo-assignments` engine-wide) rather than having every reader re-derive staleness from a snapshot. The real cost: less depth — one note's worth of hidden compute time, not a bar's — accepted deliberately in exchange for removing the bug class rather than continuing to patch instances of it. See `core.async-engine`'s own "Look-ahead" section header comment for the mechanism as built.

**2026-08-29 — Doc style: current-state prose in `CLAUDE.md`, reasoning here.**
Decided against: continuing to narrate history inline in `CLAUDE.md`
("Wave N", "this used to X, now it's Y, because Z") as the default style
for new or edited documentation.
Why: `CLAUDE.md` is read fresh every session and has grown large enough
that retrospective narration competes with just stating how the system
works now. The *why* is still valuable — for exactly the "don't
re-litigate a settled question" purpose this file serves — so it moves
here as a condensed entry instead of inline prose. Applies going
forward, when a doc is next touched; not a retroactive rewrite.

**2026-08-29 — Deleted the AtomicAlgo/ElementAlgo registry outright, not kept dormant.**
Decided against: leaving `input/algo_registry.clj` (and its
`musics.clj`/Forth wrappers) in place now that `@[ ]`/`@{ }` are gone
from the grammar, on the reasoning (previously the actual call, per an
earlier `CLAUDE.md` note) that "registering an algorithm still works
exactly as before."
Why: once its only two readers (`walk-atomic-algo`/`walk-element-algo`)
were already gone from the walker, the registry had no entry point left
to serve at all — keeping it wasn't "unreachable from text," it was
orphaned code with no caller anywhere. `color-talea`/`split-leaf-voice`
are unaffected as plain Clojure functions; register one as a *wall*
algorithm (`core.wall/register-algo!`) if per-voice playback reach is
wanted. The deleted registry's own surface, for the record:
`atomic-algo-registry`/`element-algo-registry` (plain `defonce` atoms,
`name -> {:fn f :doc doc}`), `register-algo!`/`unregister-algo!`/`algos`/
`register-element-algo!`/`unregister-element-algo!`/`element-algos`
(`musics.core` wrappers), plus the matching Forth words
(`ALGOS`/`ALGOS?`/`REGISTER-ALGO!`/`REGISTER-ALGO-DOC!`/
`UNREGISTER-ALGO!`) — the wall-side words
(`REGISTER-FACTORY!`/`BUILD!`/`ALGOS`/`ASSIGN-ALGO!` and the rest) are
a separate, unaffected vocabulary in `input/forth.clj`.

**2026-08-29 — Algorithm resolution (`resolve-algo`) stays in `core.async-engine`, not `core.domain.resolve`.**
Decided against: folding wall-algorithm application into
`resolve-event` itself, even though the two now read as obviously
symmetric "resolve" steps in `play-node`.
Why: `core.domain.resolve` deliberately has zero dependency on voices or
`core.wall` (tier 2, "Sound," staying ignorant of tier 3, "the
playground" — see `CLAUDE.md`'s "Shape of the system"). Moving wall
invocation into `resolve-event` would hand tier 2 a tier-3 concept it
has no business knowing about. Named `resolve-algo` instead, living
next to `voice-algo-slot-fn` in the engine, where voice-awareness
already legitimately belongs — same conceptual symmetry, no dependency
inversion.

**2026-08-29 — Algorithm assignment stays voice-path-keyed, never chain/structurally scoped like context values.**
Decided against: giving `:algo-assignments` real chain semantics (like
`ctx-value-chain`'s nearest-first search) so a nested `:algo` tag's
push/pop hack in `play-form-tagged` could be replaced with free nesting.
Why: an algorithm is a *performance* choice bound to a voice's own
identity — deliberately unreachable from `.mus` text, and surviving a
`:tx` redirect to entirely different material. Context values are a
*material* property, authored in text, scoped to structural position.
Giving algorithm assignment chain semantics would bind it to structural
position instead of voice identity, which is exactly the tier boundary
(`:algo` never reachable from text) this project has already committed
to elsewhere. The push/pop mechanism is the accepted cost of keeping
that boundary, not an oversight to fix.

**2026-09-05 — Generator parameters (r/a/b/sigma/rho/beta) go context-driven via a `pre-step-fn` hook, not a per-generator elapsed-duration accumulator or a pre-written cycling Data sequence.**
Decided against two earlier designs in the same discussion, both
concrete enough to be worth recording so they aren't re-proposed:
(1) giving each generator its own internal elapsed-duration accumulator
so `next-fn` could sample context "as if" it knew musical time. Wrong:
`voice`'s own `:structural` atom already tracks real elapsed time, for
free, the same coordinate every ordinary note's `:micro`/`:humanization`/
`:Tempo` sampling already uses (`core.domain.resolve`) — a generator
never needed its own copy of this, it just had no path to reach the one
that already exists, since `next-fn` in `core.wall/stateful-generator`
is a bare 0-arg closure with no access to `ctx-chain`/`voice` at all.
(2) feeding the algo a plain Data sequence to cycle through instead of a
context envelope — simple, and reuses `'[ ]` container resolution
`configure-preset!`'s own `resolve-config-form` already has. Rejected
directly by the user as "too static": a pre-written cycling sequence is
the same *kind* of thing as one fixed value, just plural, fully decided
before playback, unlike a context envelope, which can be changed
mid-performance via this project's own commit/`schedule-tx!`-redirect
mechanism (see "Session, the repo, and playback" in
`CLAUDE.md`) — genuinely live in a way a baked-in sequence literal
structurally cannot be.
Landed instead: `core.wall/stateful-generator` gained an optional 3rd
arg, `pre-step-fn`, called at most once per genuinely new placeholder
(same idempotency guard `next-fn` already has) as `(pre-step-fn
ctx-chain @(:structural voice))` right before `next-fn` — pure plumbing,
no new time-tracking. `core.wall/context-params-pre-step-fn` is the
shared helper built on top (`{param key} -> pre-step-fn`, sampling each
key via `ctx-value-chain` and handing the result to a setter), wired
into `logistic-algo`/`henon-algo`/`lorenz-algo` as an optional trailing
arg (`r-key`/`param-keys`) — omitted, every parameter stays exactly the
fixed literal it always was.

**2026-09-05 — `Pulse`'s `:value` is a fixed literal (always `1`) for now, not resolved from context or a function.**
Decided against: giving a text-authored Pulse (`p<Duration>`,
`PitchLetterRel`'s own long-reserved-but-unwired `p` slot in
`musics.ebnf` — confirmed live before this fix that resolving it as an
ordinary pitch threw a `NullPointerException`, `common.music-data/
diatonic-pcs`/`diatonic-degree` having no `p` entry) a way to set an
explicit value at authoring time, whether a plain literal suffix or a
context-key/function reference resolved later at play time.
Why: the user's own account of `p`'s original intent was "a pitch that
had to be looked up in the context (from a function or something),"
which is a fundamentally different mechanism (deferred, resolved at
play time) than a value baked in once at parse time — and it's still
genuinely unsettled which of the two `Pulse` is actually for: the
algorithmic side (`algo.common.pulse/grid->pulses`, an onset/pulse grid
already computed once, value known upfront) or something closer to the
old, deliberately-removed `AtomicAlgo`/`ElementAlgo` grammar mechanism
(a value computed fresh, per note, at resolve time). Committing to a
literal-value text syntax now would bias toward the former and make the
latter, if it turns out to be what's actually wanted, a breaking change
to undo. A fixed default (`p4` → `Pulse{duration 1/4 value 1}`, always)
keeps every existing capability that's actually needed today —
`algo/`'s generators build `Pulse` records with real values directly,
never through this text path at all — while leaving the resolution
question genuinely open rather than answered by accident.

**2026-09-05 — `p` excluded from `Chord` at the grammar level, not just the walker; the now-redundant walk-time guard removed rather than kept alongside it.**
Decided against: keeping `walk-chord`'s own `pulse-letter?` check (added
earlier the same session, catching `<c e p>4` with a clear `ex-info`)
once `musics.ebnf`'s `ChordPitch = !'p' Pitch` made the same case a
genuine parse-time failure instead — user's own explicit ask ("a p
should not occur in a chord" → "can you change the grammar? … yes,
exclude p from Chord").
Why: once the grammar itself makes `<c e p>4` unparseable, `walk-chord`
can never be reached with a `p` pitch in its own children through
either real caller (`musics.clj`/`grammar_parser.clj`, both instaparse-
first) — confirmed by checking every call site of the walker, not
assumed. Keeping the walk-time check anyway would be exactly the
"validation for a scenario that can't happen" `CLAUDE.md` already warns
against; removed instead of left as unreachable defense-in-depth.
`ChordPitch` stays a hidden (`<...>`) rule specifically so `Pitch`'s own
node still splices straight into `Chord`'s children — no wrapper level
added for the walker to see, so this needed zero walker changes beyond
deleting the now-dead guard.

**2026-09-05 — `algo.melodic.melody`'s scales converted to pitch-class integers, not absolute MIDI or `common.music-elements/key`'s own scale-degree representation (algo.txt's GAP 1).**
Decided against two alternatives, after surveying every pitch-touching
function across all 31 `algo/` files (not just `melody.clj`), per the
user's own ask to "look at all pitch generating algo's first to see how
we can unify output" before changing anything: (1) converting straight
to absolute MIDI — rejected, since a scale here never carried octave
information to begin with, and everything currently NEEDING absolute
values (`Leaf`'s own `:pitches`, `counterpoint.clj`) already gets there
via one uniform, always-the-same octave-offset step, regardless of
source; (2) reusing `common.music-elements/key`+`key-pitches` directly
(the project's own existing, central, well-tested scale-building
mechanism) — rejected once actually checked live: `key`'s own `:pitches`
are NOT wrapped into 0-11 (e.g. `(key-pitches (key :A :minor))` =>
`[9 11 12 14 16 17 19]`, deliberately unwrapped so an ascending scale
run from a non-C tonic stays ascending in absolute terms) — a genuinely
different, and for THIS purpose incompatible, convention from what
`algo.common.gate/pitch-class-criterion` and `algo.common.zfilter/
pc-smooth` actually need (a value already reduced mod 12, confirmed by
reading both bodies directly, not assumed).
Landed instead on a new, small, `algo/common/`-level helper (`algo.
common.pitch/build-scale`, per the user's own "centralize the
conversion in common") that wraps every interval into 0-11 via `mod` --
matching gate/zfilter's own convention exactly, letting `melody.clj`'s
output plug into either with zero further conversion, and available to
any other `algo/` generator wanting a root+interval-pattern scale
without duplicating this same wrap-around-12 logic locally. `melody.clj`
itself needed no changes beyond its own scale defs (`c-major`/`a-minor`/
`c-pentatonic`) and one stale usage example (`cadence-constraint`'s
`cadence-note` arg) -- every generator/constraint fn in the file
(`markov-generate`, `constraint-melody`, `max-leap-constraint`, etc.)
was already representation-agnostic, confirmed by reading each body,
not assumed.

**Same day, follow-up correction** — the user's own question ("we
already had keys, scales and signatures does melody reinvent the
wheel?") caught something the entry above missed: rejecting `key`'s own
`:pitches` as the *direct* source (still correct — see above) isn't the
same question as whether `melody.clj`'s own hand-typed interval
patterns (`[0 2 4 5 7 9 11]` etc.) duplicate `common.music-elements/
scale-steps`'s already-central formula table — they did, verbatim, just
re-encoded as cumulative offsets instead of consecutive steps.
`algo.common.pitch` gained a second fn, `from-key` (`key-kw scale-kw ->
mod-12-wrapped key-pitches`), a thin adapter over the SAME central
table rather than a parallel copy of the scale formulas themselves;
`build-scale` itself is unchanged and stays available for a genuinely
custom pattern with no entry in `scale-steps` at all. `melody.clj`'s
three scale defs now call `from-key` instead of typing intervals by
hand.

**2026-09-05 — `modulating-melody`'s pivot note is never de-duplicated at a segment seam; each segment always contributes exactly its own declared length.**
Decided against: dropping a shared pivot note from the second segment's
own output when a modulation pivots cleanly (i.e. treating the pivot as
one shared note belonging to both segments, so a segment's own
`length` would sometimes mean "one fewer new note" than declared).
Why: with de-duplication, `(count result)` would no longer always equal
the sum of every segment's own `length` — a fuzzy invariant depending
on whether THIS PARTICULAR run happened to pivot, which is genuinely
hard to predict from the arguments alone (a real, unrepeatable-without-
reading-the-scale side effect). Keeping every segment's own `length`
literal (a pivot just repeats that one note value once, consecutively,
at the boundary — a held tone, not an error) keeps the contract simple
and the total note count always directly computable from `segments`
alone, at the small cost of an occasional literal repeated value where
a real modulation's own pivot tone would usually just be written once.
`algo.common.pitch/resolve-scale` (accepting a plain scale vector, a
`[key-kw scale-kw]` pair, or a `"F#.major"`-style spec string, dispatch
purely by shape — a 2-element vector is only ever read as a keyword
pair when BOTH elements actually are keywords, since a real scale is
always plain integers) is what lets `modulating-melody`'s own segments
mix pre-built scales with spec shorthand freely, motivated directly by
the user's own question ("can melody become richer... with access to
new source material?") once surveying `common.music-elements` turned
up 24 named scales × 13 tonics (312 combinations) reachable via
`from-key`/`from-key-spec`, against `melody.clj`'s previous fixed 3.

**2026-09-05 — GAP 4 (algo.txt) resolved by unifying every remaining bare `clojure.core rand`/`rand-nth`/`shuffle` site onto `algo.random`.**
Decided against: leaving the split as-is on the reasoning that
reproducibility might not matter for every one-shot/static generator.
Why: a precise re-check (not the broad, alias-collision-confused grep
that first suggested this was widespread — `algo.random`'s own
conventional alias, `rand`, made namespaced calls like `rand/choose`
false-positive-match a naive "bare rand" search) found the real split
was narrow and clean: exactly 3 files, 8 call sites total
(`algo.rhythmic.rhythm/markov-rhythm`'s own `(rand)`;
`algo.melodic.melody`'s `markov-generate`/`grammar-generate`/
`constraint-melody`, 6 sites; `algo.common.gate/probability-criterion`'s
`(rand)`) — against every OTHER file in the same directories
(`counterpoint.clj`, and every `rhythmic/*` file except `rhythm.clj`
itself) already drawing consistently from `algo.random`. Every site had
a confirmed 1:1 replacement already in `algo.random`'s own public API
(`rand-double`/`choose`/`shuffle`), used identically by those neighbors
— genuinely no design tradeoff left to weigh once the scope was this
narrow and well-precedented, unlike, say, the `melody.clj`/
`common.music-elements/key` representation question earlier the same
day. `algo/`'s own generators can no longer silently mix a reproducible
stream with an unreproducible one when composed together.

**2026-09-06 — `tilt-probabilities` normalizes its own weights to
[0,1] by their max first; `indispensability` itself deliberately left
untouched.** Motivated by a real bug found while designing an
"adherence" factor on top of Barlow indispensability: `beat-
probabilities` multiplied raw rank values straight into its softmax
exponent, so the same `adherence` value tilted a 12-pulse meter's
ranks (`0..11`) much harder than a 4-pulse meter's (`0..3`) purely
because the numbers involved were bigger — `adherence` didn't mean the
same thing across different meters. Decided against normalizing inside
`indispensability` itself instead (the more literal reading of "change
the indisp function"): checked the actual call sites first
(`test/indispensability_test.clj`, `test/music_elements_test.clj`)
and found `indispensability`'s exact-integer output is load-bearing —
verified there against Barlow's own known-correct reference tables
(`[2 2 3]` -> `[11 0 4 8 2 6 10 1 5 9 3 7]`) and checked as a genuine
permutation of `0..N-1` (`permutation-of-0-to-n-1?`). Normalizing there
would have turned those clean, hand-checkable reference values into
elevenths and broken the permutation check outright, for no gain: the
only thing that actually needs meter-size independence is where
adherence gets applied, not the ranks themselves. `tilt-probabilities`
now divides its input by its own max before exponentiating (the
docstring already says "or any weights," so this doesn't narrow its
contract) -- confirmed scale-invariant with a new test comparing
`(tilt-probabilities [0 1 2 3] 2.0)` against `(tilt-probabilities
[0 10 20 30] 2.0)` for exact equality.

**2026-09-06 — `density-grid` (new, `algo.indisp.indispensability`)
selects the top-K most indispensable pulses deterministically, not via
a per-pulse weighted coin-flip.** Motivated by the user's own question
("indisp allows also to specify a density: how much of the pulses are
made into actual sound") -- checked first whether this already existed
(`algo.common.gate`'s criteria are pitch/interval/Bernoulli-based, no
metric-position awareness at all; `algo.rhythmic.stochastic/
stochastic-rhythm` builds a density-driven binary grid too, but from
statistical distributions over raw index, never from indispensability
weights -- same word, unrelated mechanism), then asked the user
directly which selection style they wanted, since the two give
genuinely different musical results: a probabilistic per-pulse
Bernoulli gate (like `stochastic-rhythm`'s own gaussian/exponential
branches, or `probability-criterion`) varies which pulses survive from
one pass to the next; a deterministic top-K by rank always keeps the
exact same subset for a given meter/density pair. User chose
deterministic top-K -- a fixed metric "skeleton" thinning. Sorts
`(map-indexed vector ranks)` by weight descending and keeps the first
`(Math/round (* n density))` positions; ties (only possible for
non-permutation "any weights" input, never for `indispensability`'s own
output) break by original position order via Clojure's stable sort.
Outputs the same 0/1 grid shape every other rhythm generator in
`algo/rhythmic/` already does, so it composes directly with
`algo.common.pulse/grid->pulses`.

**2026-09-06 — `tilt-probabilities` gained an irrational, position-
based tie-break; `power-law-probabilities` added as a second, distinct
adherence mechanism, per `indispensability-adherence.txt`'s own survey.**
`tilt-probabilities`'s softmax collapsed to an exact tie at
adherence=0 (every exponent reduces to `exp(0)=1`) -- the precise
"area of equal values" the whole adherence design was meant to avoid,
confirmed still present in the real code, not just discussed. Fixed by
adding `tie-break-phi * i` (i the pulse's own position, `tie-break-phi`
a fixed irrational constant scaled to `1e-6`, far below anything
musically audible) INSIDE the exponent but OUTSIDE adherence's own
multiplication, so it survives no matter what adherence is -- at
adherence=0 only this term is left, strictly increasing in position,
never flat. Being irrational, two pulses can only tie at an irrational
value of adherence -- unreachable by any real/floating-point input.

`power-law-probabilities` is a second, genuinely different mechanism
(same file, sharing the new private `normalize-weights` helper with
`tilt-probabilities`), not a replacement -- the user asked for both.
Raises normalized weights to an exponent driven by `adherence`; unlike
softmax, it's always order-preserving (or order-REVERSING), never
re-ranks by blending. Covering the full `-1.0..+1.0` range safely needs
a branch on adherence's sign, not one continuous exponent: exponentiate
the normalized weight directly for `adherence >= 0`, exponentiate its
COMPLEMENT `(1 - normalized weight)` instead for `adherence < 0`.
Worked out live why the naive alternative (map adherence linearly onto
a single continuous exponent, letting it go negative) fails two
different ways: `0^(negative)` is `+Infinity` in Java, poisoning the
whole normalization with a NaN; and by the intermediate value theorem,
any continuous exponent function equal to 1 at adherence=0 and very
negative near adherence=-1 MUST cross exactly 0 somewhere in between --
at that crossing, `rank^0 = 1` for every pulse, reproducing the exact
collapse bug this whole design started from, just relocated to an
interior point instead of the endpoint. The branch-on-sign design keeps
the exponent >= 1 always, on both branches, so it never has to cross 0
at all; both branches agree exactly at adherence=0 (exponent 1, raw
normalized ranks, no collapse, no tie-break hack needed here since an
exponent of exactly 0 -- the only value that could tie two distinct
positive bases -- never occurs). `power-law-max-exponent` (8.0, at
`\|adherence\|=1`) is a deliberately chosen, not rigorously derived,
constant, same spirit as async-engine's own `humanize-max-jitter-secs`
-- steep enough to make the strongest pulse dominate almost completely,
without the overflow risk an unbounded exponent mapping would carry
right at the `+-1` edge.

A genuine, confirmed behavioral difference between the two mechanisms,
not just a different curve shape: `exp(anything)` is always `> 0`, so
`tilt-probabilities` never assigns a pulse exactly zero probability, no
matter how extreme adherence gets. `power-law-probabilities` does,
whenever a position's own base is exactly `0` -- the least-indispensable
pulse for `adherence >= 0`, the downbeat itself for `adherence < 0` --
confirmed live and pinned down by test (`power-law-probabilities-zero-
rank-position-gets-exactly-zero`/`-downbeat-gets-exactly-zero-at-full-
negative-adherence`). Left as a real, documented tradeoff rather than
patched -- it directly follows from raising an actual `0` normalized
weight to any positive power, not an edge-case bug.

**2026-09-06 — `beat-probabilities` renamed to `tilt-probabilities`.**
The old name predated the "named adherence mechanisms" framing this
whole design session introduced (`indispensability-adherence.txt`'s own
survey calls this mechanism "Tilt / contrast") -- once
`power-law-probabilities` existed as its sibling, announcing its own
mechanism by name, `beat-probabilities` was the odd one out, not
naming what it actually does. Pure rename, no behavior change; every
call site (source, tests, both scratch `.txt` docs) updated together.

**2026-09-06 — `normalize-weights` made public; `normalized-
indispensability` added as the one-step subdivisions -> [0,1] floats
wrapper.** Motivated by the user's own request for a chainable starting
point: `indispensability` -> `normalize-weights` -> arbitrary ordinary
seq transforms (`reverse`, `algo.random/shuffle`, `algo.common.rotate/
rotate` for a "shift") -> `algo.common.pulse/grid->pulses`. Needed no
new combinator/pipeline mechanism of its own -- a normalized weight
vector is just a plain Clojure vector, so every one of those already
composes via ordinary threading; the only real gap was that
`normalize-weights` was private (added alongside `tilt-probabilities`'s
own scale-invariance fix, with no reason at the time to expose it more
widely) and there was no single call combining it with
`indispensability` for the common "start from subdivisions" case.
Also fixed in passing, confirmed by a failing test before the fix: raw
integer ranks divided by an integer max produced exact Clojure Ratios
(`1/4`, not `0.25`), not the floats the docstring already promised --
`normalize-weights` now coerces the max to `double` first. Purely a
type-consistency fix, not a behavior change for either
`tilt-probabilities`/`power-law-probabilities` (`Math/exp`/`Math/pow`
already coerced their input either way).

**2026-09-10 — a voice's own algorithm assignment became an immutable
field, not a live, externally-reassignable table.** Reconsidered
directly from the 2026-09-09 redesign (`core.wall`'s own ns docstring):
that design kept `:algo-assignments`, `path -> name`, as the ACTUAL
per-node source of truth — every voice re-read it fresh on every node,
and `assign-algo!` could repoint an already-playing voice to a
different name from outside, at any moment. Rejected in favor of: a
voice's own `:algo` baked in once, at mint/fork time, never reassigned
for that voice's life; the only way to change what an already-playing
voice sounds like is `build!` rebuilding what its (fixed) name resolves
to in `*algo-registry*`. Motivating argument: every genuine use case
already discussed turned out to be covered by that one remaining
mechanism plus a narrower, separate table (`:algo-prepared`) consulted
ONLY at mint time — hot-swap-by-rebuild was never in question, only
whether a voice's own *pointer* also needed to be externally mutable,
and nobody could name a capability that needed the pointer-mutable case
specifically, once "prepare a track before it starts" and "coordinate a
swap via the conductor" were each already reachable another way (the
former via `assign-algo!` on a not-yet-live path, or passing `:algo`
straight to `play-change`; the latter via `core.conductor/
register-action!` triggering an ordinary `play-change`/`assign-algo!`
call at a chosen boundary — conductor actions were always generic, so
nothing new was needed there either). The removed indirection was
specifically "a voice's behavior changing via a side table nobody
watching that voice's own call site would see" — judged not worth
keeping for a capability nothing in the project actually used.

A real, deliberate side effect: a `:PAR`/`#{}` fork's own children, when
untagged, now INHERIT the parent voice's `:algo` (since `fork-voice`
builds each child via `assoc` off the parent, carrying forward anything
not explicitly overridden) — previously an untagged fork always
resolved to identity, since a fresh path had no entry in the shared
table. Consistent with "one immutable key governs the track": an
internal fork boundary alone is not a reason to silently revert to
identity.

The one temporary-override case that genuinely needs a SPAN, not a
whole-voice assignment (`[Form :algo Name]` nested inside an ongoing
`[]` walk, reverting once that span ends) moved from
reassign-then-restore-via-the-shared-table to a LOCAL, immutable-update
shadow of the current voice (`(assoc voice :algo name)`, passed into
the recursive call covering just that span) — no shared state touched
at all, restoration is just returning from that stack frame. Considered
and rejected: a per-voice mutable atom field for this one case — would
have worked mechanically, but reintroduces mutability for a need that's
inherently lexically scoped (a span within one ongoing walk), which
plain immutable-value threading already expresses more directly, with
zero risk of forgetting to restore on an early return/exception.

See `doc/md/why/audits/algo-stages.txt` for the full current pipeline traced
stage by stage.

**2026-09-10 — `display`/the play-arg Form grammar moved out of
`core.async-engine` into a new `core.compose` namespace.** Motivated
by an audit finding: `core.async-engine`'s own file mixed real-time
execution (async, voices, MIDI dispatch) with a second, genuinely
engine-free responsibility — the Form-shape grammar (`tagged-form?`/
`split-tag`/`resolve-form-tag`/`par-form?`/`par`/`form-tag+items`/
`peel-group-contexts`) both `play` and `display` needed identically,
plus `display` itself (a fully synchronous preview that never touches
`*engine*`/a voice/`core.async` at all — its own docstring already
said so). Verified, not assumed, that every function in scope had zero
dependency on engine/voice/MIDI state before moving it — `live-repo`/
`build-chain`/`mean-pitch-rank`/`form-pitch-source` all turned out to
depend only on `core.repo`/`core.domain.*`, confirmed by reading each
one rather than inferring from name alone.

Rejected along the way: a genuine **pipeline** shape, where `compose`
would produce some intermediate result and hand it to `engine` to
execute. This was the user's own first mental model, worth naming
because the actual shape is different and the difference matters: two
walkers (`core.async-engine`'s `play-form*`, `core.compose`'s own
`realize-form*`) each recurse through a Form live, on their own,
calling INTO `core.compose`'s small functions at every node/group they
visit — neither one ever hands the other a materialized result. A real
pipeline would mean computing something ahead of time, which conflicts
directly with this project's own long-standing "nothing is
materialized between parse and play" principle (Wave 4-era reasoning,
restated in `core.async-engine`'s own ns docstring) — introducing one
here, for this specific split, would have been a real architectural
regression disguised as a refactor.

Also rejected: keeping `core.async-engine/display` as a thin re-export
(`(def display compose/display)`) to avoid updating every call site.
Would have defeated the point — the whole motivation was making the
namespace boundary honest from the OUTSIDE too, not just internally;
a passthrough would have hidden the real move from every future reader
of a `require` form. Every real call site (tests, `musics.clj`) was
updated to `compose/display`/`compose/par` directly instead.

Deliberately NOT framed as a fourth architectural tier alongside
Material/Sound/The playground (see "Shape of the system" in the main
body) — `core.compose` is a sub-piece of tier 3 (the play-arg
mini-language's own grammar), not a new layer with its own boundary;
`core.wall` and the rest of tier 3 are unaffected by this split.

---

The seven entries below were extracted from `CLAUDE.md`'s own "Repo
state" section on 2026-09-17 (condensed from its "Wave 1" through
"Wave 7" narration, per this file's own stated convention — see the
top of this file). They predate every entry above, so they're appended
here rather than sorted into chronological position; dates are
approximate, read off `git log` for the commits that did each wave's
work, not hand-recorded at the time.

**2026-06-26 — The domain model was rewritten from a mutable, atom-based tree (parent-linked contexts, `Composite` records holding `children-atom`) to a flat, immutable one: a single `repo` map of `id -> container`, contexts with no parent pointer (Wave 1).**
Decided against: keeping the tree-of-atoms model and patching it incrementally.
Why: a parent-pointer/atom-based tree conflates "where a container sits in the piece" with "what its own content is," which breaks the moment the same container id is reachable through more than one path (`\repeat`, a `Reference`) — the atom-in-place model has no clean way to represent that. The flat, id-addressed model makes every lookup explicit (an id plus a `ctx-chain` built by whoever's doing the walking) instead of implicit in a stored pointer. The old model, walker, and engine (`music_domain.clj`, `tree_walker.clj`, `engine/engine.clj`) are gone from disk entirely, not kept dormant.

**2026-07-22 to 2026-07-25 — The single `repo` map became `core.repo`, a versioned/staged store (`id -> tx -> node`, not one current value); `core.conductor` was added as a signal/schedule layer bridging structural boundaries to named actions; `Meter` became a real, computed record wired into context (Wave 2).**
Decided against: keeping a single mutable current-value map with no history, and leaving `Meter` an unwired bare string.
Why: a versioned store is what makes "prepare an edit without disturbing what's currently playing" possible at all — commit lands in history, nothing changes what a live voice reads until something explicitly repoints it. `core.conductor` exists as a generic dispatcher precisely so the engine doesn't need to know what a "scheduled action" is — `signal!`'s event is opaque to it. `Meter` needed to be real (not a string) before Barlow indispensability or per-voice bar tracking could compute anything from it.

**2026-07-28 — Comments and variables became real grammar rules (`Comment`/`VarDef`/`VarRef`), resolved by the walker in the same pass as everything else, replacing text-level pre-processing (`vars.clj`/`pre_parse.clj`, both deleted) that stripped/substituted them before instaparse ever ran (Wave 3).**
Decided against: keeping the pre-parse text-substitution approach.
Why: a confirmed, real bug — any text-shape-changing transform before parsing (a comment collapsing lines, a variable insertion) shifted everything after it, so a parse error's reported line/column stopped matching the file actually written. Parsing the original text end to end removes the cause rather than working around it.

**2026-08-09 — `core.repo/play-tx` stopped being a single pointer live playback continuously re-read; each voice now carries its own `:tx`, redirected one voice at a time via `schedule-tx!` (moved from `core.conductor` into `core.async-engine`) (Wave 4).**
Decided against: keeping one shared `play-tx` pointer for every voice.
Why: a confirmed limitation, not a hypothetical one — a single shared pointer conflated every voice's own cutover timing, so two independently-scheduled, uneven-length parts couldn't each redirect on their own boundary without one flipping the other's still-playing content early. `core.conductor` lost its only dependency on `core.repo` as a direct consequence (`schedule-tx!` needs to know what a voice is; conductor still doesn't).

**2026-08-18 to 2026-08-21 — The engine's fixed `:generation` counter and fixed-size wall-slot array were replaced by a single, unbounded `:voices` map keyed by each voice's own real path; `core.wall` (a per-voice playback-algorithm registry) was added on top of that; the project gained real-time MIDI input (`input.midi`/`input.midi-record`) (Wave 5).**
Decided against: keeping the fixed-size/fixed-slot voice bookkeeping, and staying output-only for MIDI.
Why: a path-keyed, unbounded voice registry is what makes `play`/`play-change`/`play-add` able to coexist and target specific voices by path at all, rather than by a fragile numeric slot. Per-voice playback algorithms needed real voices to hang off of before they could exist; MIDI input was a genuinely separate, additive capability that happened to land in the same wave.

**2026-08-25 to 2026-08-26 — The `play` mini-language and `musics.ebnf` converged on one vocabulary: `[]` always sequential, `#{}`/`(par ...)` always parallel, on both the Clojure-arg side and the text-grammar side — replacing `play`'s earlier `:par`/`:seq` leading-keyword tags and the grammar's earlier, unrelated bracket dialect (Wave 6).**
Decided against: keeping `play`'s own tag-guessing scheme (untagged vector defaulting to `:par` unless told otherwise), and keeping the text grammar as a close LilyPond superset (`\keyword` commands, `@[ ]`/`@{ }` algorithm invocation, `\time`/`\tempo`/`\key`).
Why: harmonizing both sides onto "the collection type alone is the tag" removed guessing entirely — vector is always `:seq`, set is always `:par`, no leading keyword to get wrong. Staying a LilyPond superset stopped being a goal once `input.lilypond-import` became a real, actively-maintained converter in its own right, so the grammar no longer needed to double as one.

**2026-08-28 — `Parallel`'s spelling moved from `#{ }` to `(par ...)`, on both the text grammar and the play-arg mini-language, closing the one gap Wave 6 left behind (Wave 7).**
Decided against: leaving `#{ }` as the only spelling for "these parts play together."
Why: a literal Clojure set can't hold the same value twice (`#{:s1 :s1}` is a reader error, not just discouraged) — `#{ }` inherited that as a pure surface-syntax accident, since nothing about a real `:PAR` container's own duplicate-tolerant vector `:children` ever required set semantics. This mattered concretely for phase-music-style writing (the same part against itself, offset) — `(par :s1 :s1)` is meaningful and was previously inexpressible. `#{ }` still works identically for the common case of naturally-distinct branches; `par` is additive, not a breaking change, and is the only member of the transient-Lisp-call family that's a registrable `Composite`.

---

**2026-09-09 — `configure-preset!`/`*preset-registry*` (a second, separate store so several independent, coexisting presets could be built off one factory) was merged away; `build!` targeting an explicit name covers the same case directly.**
Decided against: keeping a dedicated preset-registry alongside `*algo-registry*`, so "install a factory once, configure named instances of it later" stayed a two-step, two-store process.
Why: once every `build!` call already needs its own explicit target name (`(build! :bright :colorTalea {...})`, `(build! :dark :colorTalea {...})`), several independently-named, independently-hot-swappable results off one factory was already the ORDINARY case, not a special one needing its own second registry — `*algo-registry*` alone covers it. Same commit (`569c83a`) also collapsed the old single-registry, `:kind`-tagged design (plain fns and factories sharing one map) into today's two structurally separate stores (`*algo-factory-registry*`/`*algo-registry*`), and surfaced a real correctness bug along the way: the per-voice look-ahead cache's freshness check compared the captured assignment, which caught a path being reassigned to a different name but missed a hot-swap of the SAME name's own registry entry — fixed by comparing the resolved fn itself (reference equality), catching both cases uniformly.

**2026-09-11 — Every wall-algorithm factory takes exactly `(name params)`, `params` ALWAYS a plain map — not a positional arg list whose shape differs per factory.**
Decided against: leaving factories as `(fn [name & args] -> name)`, each free to define its own positional argument order (the shape `569c83a`, two days earlier, had just introduced).
Why: a uniform `{key value}` params map is what makes a built algo genuinely TOOLABLE — a GUI (or any other generic caller) can render/edit `{key value}` pairs without knowing anything about which factory produced them, which a positional arg list can't offer since the Nth argument's meaning differs per factory. All `algo/` factory files updated to the new shape in the same pass.

**2026-08-15 — A `Leaf`/`Rest`/`Drum` bakes its own `:ctx-chain` at walk time (nearest-first `[Context relative-offset]` pairs); `effective-chain` re-bases each ancestor by `(structural-time - relative-offset)` at resolve time, not by `structural-time` alone.**
Decided against: shifting every baked ancestor uniformly by
`structural-time` alone (no offset) — tried first, as the more obvious
construction.
Why: `sq` returns a container's bare `:children` with none of that
container's own `:context` (`!instrument:`/`!tempo:`/`!mf`/etc.)
attached — a leaf played standalone (`(play (times 12 (sq :verse)))`)
used to resolve against whatever minimal `ctx-chain` the *new*
top-level `play` call built (often just `[ROOT-ctx]`), silently losing
`:verse`'s own values — confirmed live with a mock MIDI receiver:
`(play :verse)` sent `[:program-change 0 32]` correctly,
`(play (times 12 (sq :verse)))` sent `[:program-change 0 0]` (piano)
and velocity 50 (ROOT's raw default, not `!mf`'s). The uniform-shift
alternative broke ramp interpolation for ORDINARY playback instead — a
ramp spanning several leaves collapsed to its start value on every one
of them, since shifting every ancestor to "right now" erases their
relative spacing. Verified live both ways: a `!vol:30<l ... !vol:80`
ramp across 4 notes plays `[30 43 55 68]` normally, and
`(times 2 (sq :verse))` on the same material plays
`[30 43 55 68 30 43 55 68]` — each repeat correctly re-interpolating
fresh from 30, not flattened, not carrying over where the previous
repeat left off. This is safe specifically because a leaf, unlike a
container, is never independently re-referenced by a different path.

**2026-08-27 — `java-reference/`/`julia-reference/`/`kotlin-reference/`/`python-reference/` (prior implementations of this same system in other languages, kept on disk gitignored for cross-checking behavior) were removed entirely, not kept around indefinitely.**
Decided against: leaving the four reference trees in place as permanent cross-check material.
Why: fully surveyed against the current `algo/` tree first, not assumed safe to delete — `algo.common.farey`/`trig`/`scaling`, most of `algo/rhythmic/` (`phase-sieve`/`poly`/`necklace`/`stochastic`/`physical`/`transform`/`sonification`/`constraint`/`fractal-geometric`/`world`), and `algo.melodic.counterpoint` all trace back to one of these four and were ported before removal. Everything else was either already ported (the reference data tables, `algo.indisp.indispensability`, `algo.melodic.melody`, `algo.common.isorhythm`) or superseded architecture with nothing left to port (the old domain model/parser/MIDI engine/GUI `python-reference` was itself ported from, and the old Context/Leaf/Source/Decorator class hierarchy `java-reference`/`kotlin-reference` carried).

**2026-09-22 — `input.forth`/`forth.clj` (the classic-Forth hosted REPL kernel) was removed entirely; `musics.lang` (the Factor-style kernel, see its own ns docstring) is now the sole hosted-DSL REPL language.**
Decided against: keeping both hosted kernels side by side indefinitely, `forth.clj` as a stable fallback alongside `musics.lang`'s continued development.
Why: `musics.lang`'s own header comment had always framed this as the plan — replace `input.forth`'s language core "once this one reaches parity and the user confirms the cutover" — and the user confirmed it directly once `musics.lang` had its own vocabulary system, quotations, `::`-locals, and the full `musics.core` word bridge (including, in the same pass, splitting `core.wall`'s own factory/algo/assignment words out of the shared `musics` vocabulary into their own sibling `algorithms` vocabulary, USE:'d by `scratchpad` by default same as `musics` — see `musics.lang`'s own header comment). `test/forth_test.clj` and `doc/forth-functions.txt` (a hand-maintained word table describing `forth.clj`'s own UPPERCASE/S"-string/bare-bracket-auto-detection conventions specifically) were removed alongside it, since both described code that no longer exists; `doc/musics-course.txt` already covers `musics.lang`'s own conventions as the current, maintained course. `dev/user.clj`'s `(forth/repl!)` nested-REPL alias became `(lang/repl!)`; the `:forth` `lein test` selector (project.clj/CLAUDE.md) was renamed `:lang`, since `musics_lang_test.clj` was the only namespace left carrying that tag once `forth_test.clj` was gone. A handful of comments elsewhere (`src/core/async_engine.clj`, `src/gui/lib/state.clj`) describing this project's own design lineage as inherited from "a Forth-hosted predecessor" were left as-is — genuine, still-true history, not a live code dependency on the removed file.

**2026-09-27 — `algo.mapper`: algos compose as plain Clojure application over a threaded param map (a tcxt), next to `core.wall`/`algo.algoline`/`algo.toolkit` rather than replacing them.**
Decided against: (1) reading a raw algo fn's params by reflecting over `:arglists` at run time, as the originating sketch did; (2) namespacing every param key by algo id (`:b2/lo`).
Why: (1) an anonymous `(fn [_ lo hi] ...)` carries no `:arglists` metadata at all — confirmed live, the sketch's `infer-ks` returned `[]` and its smoke tree threw on `(range nil nil)` — so `defalgos` reads each fn form's own arg vector at macroexpansion time instead, and `make-mapper` takes its keys explicitly. (2) the user's call: bare keys read best in a params map a GUI or REPL user edits by hand; only a name two algos in the same `defalgos` form both read gets a prefix, `:<shortest unique id prefix>.<name>` (`:b.lo`/`:c.lo`, `:b2.lo`/`:b3.lo`). The price is that a collision across two separate `defalgos` forms goes unseen. The existing layers were left untouched on purpose, so the two approaches can be compared in use before anything is removed.

**2026-09-27 — `algo.mapper` grows into the replacement for algoline/the toolkit combinators/the stack combinators: trees are inspectable, params carry specs, and live playback continues at the same position.**
Decided against: (1) algoline's pair-return "state written forward" for evolving generator state; (2) re-running a live tree from its start on every param change; (3) holding a live tree's whole `:data` so a finite material can loop by index.
Why: a side-by-side at the REPL (report: "Algoline vs Mapper Tree") found the tree easier on every writing/changing task but behind on errors, introspection and live control, so those were closed inside the tree's own model. (1) Params stay immutable through a walk (the user's own rule); a generator's evolving state is its position in a lazy seq, which the live player tracks as a count, not an opaque closure. (2) Restarting would make every tweak jump the pattern back; `drop pos` on the new material keeps the phrase moving. (3) Holding the head of an infinite `:data` retains everything realized — found while writing the player, not reported — so only a cursor is kept and an exhausted finite material re-runs the tree. Two real bugs were caught by the tests, not by reasoning: `trace`'s preview trusted `realized?`, which a chunked seq reports true after its first chunk, and the OutOfMemoryError it caused killed core.async's timeout daemon, silently freezing every live voice in the same JVM.

**2026-09-28 — `algo.mapper` renamed `algo.tree`; its uncalled unit is an "algo", not a "mapper".**
Decided against: keeping "mapper" (the originating sketch's word) for what `defalgos` defines.
Why: the user reserves "mapper" for translating between domains (0..1 to scale degrees, say), a different, future concept. The vocabulary is now algo (uncalled, `b2`), node (called with its children, `(b2)`) and tree (the composition) — `algo?`/`make-algo`/per-ns registry `algos`, namespaces `algo.tree`/`algo.tree.lib`/`algo.tree.live`. The two 2026-09-27 entries above keep the old name as written.

**2026-09-28 — `algo.tree` is the only composition approach: algoline, the toolkit, and `core.wall`'s factory system are removed.**
Decided against: keeping the older systems alongside `algo.tree` as alternatives.
Why: the user's standing priorities are simplicity, real-time efficiency, brevity and less code, and they could no longer keep several overlapping systems in view. Every job the removed code did has a place in the tree: factories/`build!`/`retune!` → `defalgos` + `algo.tree.live/install!`/`param!`; `chain-algo!` → nesting; `stateful-generator` → a lazy tree in generator mode; the per-file `-algo` wall wrappers (color-talea, gate, logistic/henon/lorenz, slonimsky, zfilter, reshape) → the plain fns they wrapped, lifted by `defalgos` when wanted; the distribution/criterion registries (which existed only so those factories could take a name) → passing the fn itself. `algo.toolkit` was a forwarding layer over namespaces that stay. Removed with them: their musics.core/musics.lang words, the `algo-algoline`/`algo-toolkit` vocabularies, and the GUI Wall window's factory/build panels (it keeps the registered-algo list and Assign). `core.wall` is now just the name -> wall fn registry the engine reads per note.

**2026-09-28 — musics.lang (FREPL) removed from the main line; kept on standby on `concat` / tag `frepl-standby`.**
Decided against: keeping FREPL in the main line as an alternative interface (tried the same day, rebuilt on `algo.tree` with `<name>` constructor words — commit 41e449b).
Why: everything musical in FREPL is a wrapper, the Clojure REPL + `algo.tree` covers all of it, and keeping a second syntax costs a bridge word for every new feature — against the user's standing priorities (simplicity, less code). The tag `frepl-standby` marks the last working, tree-based version; reviving it means merging the main line into `concat` and fixing bridge words whose functions changed. Removed with it: the JLine dependency, `project.clj`'s `:main` and `:lang` test selector, `resources/mforth.lua` (its prototype), `doc/musics-course.txt` and `doc/parse.txt` (its guides), and three things that existed only to serve it (`musics.core/algo-fn`/`apply-algo`, `parse`'s `:all-ids`, the walker's `:bare-leaf-wrapper?` marker). Carried over from `concat` because they're tree improvements, not FREPL: ranged params on the `algo.tree.lib` algos, and `notes` taking one child.

**2026-09-28 — algo.tree v3: algorithms describe themselves (`:algo` metadata, read by introspection); the tree and its settings (the tctx atom) are separate.**
Decided against: (1) param specs as arg metadata inside `defalgos`' fn forms, parsed at macro time; (2) a tctx that holds its tree; (3) a hand-written wrapper per algo in the lib; (4) the `with` overrides node.
Why: the user's priority is ease of use — brevity, expressivity, consistency — even at the cost of more code behind the scenes. (1) An existing `algo/` fn now becomes tree-usable by adding an attr-map, its signature and callers untouched; `:arglists` supplies param names and order (and keyword args' `:or` defaults), so nothing is restated, and one registry maps short ↔ full names for the REPL and the GUI. Every spec must carry a type and default (and a range for numbers) — `register!` refuses otherwise — because the GUI and the validator depend on it; `##-Inf`/`##Inf` mark open range ends, and a `##NaN` default means required. (2) The user's own design: a tree is an immutable description, the tctx only settings, so one tree runs with several tctxs and a tctx can be `fit!` to another tree. The tctx is an atom because it's the GUI's model; its validator makes every change — even a plain `swap!` — respect the specs. (3) Constructors are generated from the metadata, so a name can't drift from its function. (4) Two instances of one algo are told apart by naming one (`:as`), which gives them distinct, visible keys; a hidden override node was harder to see and edit. Keys are a pure function of the tree: bare unless two different algos read one name with different specs (`:<short>.<name>`) — the user's earlier collision rule, now scoped to one tree. Nodes check child count and `:in`/`:out` types when built, so a wrong composition fails at the REPL line that made it, not while it plays.

**2026-09-28 — `musics.core/transpose` and `musics.core/scale` removed; the tree's `transpose` and `scale` own those names, and duration scaling is the tree algo `stretch`.**
Decided against: keeping both pairs and living with `:refer :all` shadowing in `dev/user.clj`, or renaming the tree algos.
Why: the user wants `scale` and `transpose` as the tree's names, replacing the shadowed ones. `transpose` meant the same on both sides (a semitone shift); `musics.core/scale` meant something else (a duration multiplier), so that meaning moved to `algo.tree.lib/stretch` — one name, one meaning. `transpose-part` shifts with `core.domain.flat-domain/transpose` directly; the GUI Transform panel's "transpose"/"stretch" run the tree algos on the extracted material. `dev/user.clj` now refers every `algo.tree.lib` constructor with no clash.

**2026-09-28 — Every generator in `algo/{melodic,metric,random,rhythmic}` is a tree algo: samplers and closures by metadata (`:repeat`/`:pull`), rule maps and fns as tctx params, all in one collision-guarded lib.**
Decided against: (1) a wrapper `defalgo` per sampler/closure (`normal-seq`, `walk-seq`, ...); (2) rule maps, constraint sets and fitness fns as children or literals baked into a tree; (3) a lib per `algo/` subtree with namespaced constructors.
Why: (1) about 30 distributions yield one value per call and six functions return a closure; `:repeat :len` / `:pull {:via :args}` make each a sequence source in its own attr-map, so nothing is restated and no wrapper can drift from its function — the count is an ordinary param. (2) The user's choice: "put them in the tctx" — they are settings like any number, set with `set-param!`, validated (`:map`/`:fn` types), shown in the GUI; one with no sensible default (a fitness fn) is `##NaN`, required. (3) One `algo.tree.lib` (`expose-ns` per namespace) keeps a single vocabulary at the REPL; short names are chosen never to shadow `clojure.core` or `musics.core`, and `algo_catalog_test.clj` enforces that, that every public fn is an algo or says why not, and that every algo runs with its own defaults. Left out on purpose: data tables, the RNG engine, single-draw primitives already covered by an algo (`choose`, `shuffle`, `rand-int`), constraint builders (their results are `:constraints` values), `smooth-noise` (a curve of t, sampled by lib `noise`), and `vuza-canon` (always `[]`: both of its single-beat patterns start at 0 and overlap). Found while annotating: `swing-quantization` put upbeats at `i·step·ratio`, before their own beat for any ratio < 1 — fixed to the documented 0.5 = straight. Also: `t/run` with a plain map now checks values against their specs, as a tctx always did — an unknown `:pattern-name` used to fall back silently.

**2026-09-29 — `!acc:` is the written spelling of the accidentals mode; a tree's settings are always called `tctx`.**
Decided against: keeping `!accidentals:` as the emitted/documented form; naming a tree's settings `ctx` in code and docs.
Why: brevity — `!acc:` was already a registered alias of `:accidentals`, so every emitter (`notes->mus`, the LilyPond/ABC importers), test, doc and example now writes `!acc:`; the long name still reads the same (it's the key's own name), pinned by a test. `ctx` already means a musical part's Context everywhere else in this project (`m/ctx`, `ctx-chain`, the GUI's context sliders), so a tree's settings atom is `tctx` in argument names, docstrings, the cookbook, and the live registry entry (`:tctx`).

**2026-09-29 — `setp!` replaces `set-param!`/`set-params!`.**
Decided against: two names for one operation.
Why: setting params is an `assoc` into the tctx's `:params`, so `setp!` takes what `assoc` takes — `(setp! tctx :k 5 :n 16)` — or a map; one short name, and every value lands in one validated `swap!`, so a bad value leaves all of them unchanged.

**2026-09-29 — `(gui tctx)` / `(gui tree)` / `(gui tree tctx)`: a settings window per tctx, separate from the app.**
Decided against: showing a tctx only in the Wall window (live names only); one window listing every open tctx; the window holding the tree as state beyond its own lifetime.
Why: the user wants to set values without typing `setp!`, for any tree, live or not. The window has its own small state atom and renderer (`gui.lib.params`), so it opens without the rest of the GUI, and the tctx stays the model both ways through `setp!` and an `add-watch` removed on close. The tree is optional because a tctx deliberately doesn't hold one: with only a tctx the window is controls; given a tree it also previews the result (debounced, the first 32 items of an endless one) and can Play once / Live as. All three forms are kept so the user can pick later. The param controls moved to `gui.lib.components/param-control`, shared with the Wall window.

**2026-09-29 — One source of truth for numeric quantities (`common.music-data/quantities`), `common.defaults` renamed `common.context-keys`, `:scale :log` for quantities heard as ratios.**
Decided against: `common.defaults/ranges` alongside `music-data`'s `tempo-config`/`note-config` and every algo's own hand-typed numbers; a linear tempo slider; one quantity per context key where two keys mean the same thing.
Why: tempo existed three times with two defaults (92, 120), and pitch/duration/semitone ranges differed between context keys and algo params. `music-data` requires nothing, so its `quantities` table (in algo spec shape) is readable by `context-keys`, the algos (`quantity`) and the GUI alike; `context-keys` is the honest name for what `defaults` held (the `!key:` registry). Tempo, note values and multipliers are perceived as ratios — tempo's just-noticeable difference is a roughly constant fraction (Weber's law), metronome marks are a geometric series — so they carry `:scale :log` and their slider moves in equal ratios; each default sits at the log middle of its range, which is also the perceptual middle: tempo 100 over 30..300 (≈ the preferred tapping rate), note value 1/4 over 1/64..4, ratio 1 over 1/16..16. `:rate` and `:durScale` share `:ratio`; context `:transposition` takes the `:semitones` range (±60) the tree's `transpose` needs. Removed as unused: `tempo-config`, `note-config`, `pitch-bend`, `cc7-volume`, `cc11-expression`, `instrument-dynamic-ranges`, `midi-channels`, the unregistered `ranges` entries, and `min-val`/`max-val`/`clamp`/`normalize`/`context-key-default`.

**2026-09-29 — A root `README.md` for GitHub; `scripts/docs.sh` renders the docs locally to HTML and PDF.**
Decided against: converting the docs away from Markdown; relying on an editor's preview to read or print them.
Why: GitHub expects a root `README.md` as the project's front page, and Markdown keeps docs diffable and rendered on GitHub — but the user wants proper rendering and printing locally, which neither IntelliJ nor VS Code does well without export steps or extensions. `scripts/docs.sh` (pandoc + headless Chrome, the cookbook's look) turns the human-facing `.md` files into linked HTML pages and PDFs in the git-ignored `doc/html/`; the `.md` files stay the only source.

**2026-09-29 — `(build-tree)`: a drag-and-drop tree composer, with a REPL twin on the same pure draft model.**
Decided against: a composer that edits real nodes directly; a separate REPL implementation of the composing rules; free placement on the canvas.
Why: node constructors check child types on construction, so an incomplete tree can't be a real tree — the composer works on a pure draft (holes, literals, param keywords, algo nodes; `algo.tree.builder`) and builds real nodes only at Finalize, through the same constructors. Both front ends (`gui.lib.composer` and `repl-build`) run on that one model, which is what makes the REPL version "one on one" with the window rather than a second implementation that could drift. The canvas shows the tree's own brackets with numbered holes as drop targets, so where an algo is dropped is always a definite slot; the type rule (`t/fits?`) decides what a slot accepts, and the active slot moves to the next hole, so a tree grows root to leaves and the pane only offers what fits there. Settings are made once the tree is complete and kept through undo/redo (fitted to each complete tree).

**2026-10-01 — `:humanization` spreads onset and velocity both ways; `:octave` and `:durScale` are applied; the spread lives in `quantities`.**
Decided against: delay-only jitter (up to 50 ms late, never early, velocity untouched); a constant in `core.engine` with a second copy in `output.midi.midi-file`; the spread's numbers written into doc strings.
Why: delay-only jitter averaging 25 ms was inaudible at the slider's maximum, and real players vary loudness more noticeably than timing — so `core.domain.resolve/humanize` moves the onset either way and the velocity too, and the live engine and `render` both call it (one with `rand`, one with a seeded Random). How far it reaches is a number about a quantity, so it sits on that quantity in `common.music-data/quantities` (`:humanization`'s `:spread`) with the range and default, and docs point there instead of repeating it. `:octave` and `:durScale` were registered keys with GUI sliders that nothing read; `:octave` adds 12 semitones a step to the transposition, `:durScale` multiplies a note's or rest's seconds — so what follows moves too, while `:beat`, bars and marks keep the written time.

**2026-10-02 — A leaf's baked context chain fills in only what the walk didn't pass through; the walk's chain follows.**
Decided against: the baked chain replacing the walk's chain (as it did); baking only for extraction; matching ancestors by Context record identity.
Why: every walker-built leaf bakes its ancestors down to `:ROOT`, so with the baked chain in charge, `:ROOT`'s defaults answered every key first and a referencing container's `!tempo:`/`!ff`/`!key:` never reached the referenced notes — and a reused container kept its original parent's settings. Now `chain-links` puts in front only the baked ancestors nearer than the first one the walk already holds (never the baked `:ROOT`): walked normally, that's none; extracted with `sq`, it's the container's own. Ancestors are matched by `:envelopes-atom`, because the Context record is re-made as its container's `:duration` grows while the atom is shared; `core.persist` numbers each atom (`:ref`) so a round trip rebuilds one atom per context, not one per copy. Needed before a motif can follow the key it's played in.

**2026-10-02 — A note follows the key it is played in, worked out from its MIDI number and the key it was written in.**
Decided against: storing a spelling (`{:n :a :o}`) next to `:pitches` for this; replacing MIDI numbers with spelled pitches; reconstructing the written key from the leaf's baked context chain; `\transpose` storing the transposed key itself.
Why: the parser already resolves a bare letter against the key in scope, so the MIDI number plus that key (stored as `:key`, one shared record) is enough — a 7-note scale holds each pitch class once, so a scale degree's diatonic step (`el/key-step`, 0–6) is never ambiguous, and moving to another key is adding the difference of the two keys' accidentals for that step (`el/rekey`). Note names stay a parsing and writing concern; playback only ever handles MIDI numbers and Keys. A pitch outside the written key was written with an accidental and stays. The cost is that a redundant written accidental (`fn` in C) follows like a bare letter. Storing the key the parser used avoids re-deriving it from the baked chain, which samples ancestors per offset where the parser sampled the whole stack at one time. `\transpose` keeps `:key` and adds `:key-shift`, because the context around transposed notes still holds the untransposed key: storing D for `\transpose c d` would make the notes revert to C wherever C is in force, i.e. everywhere they were written. A chordmode chord moves by its root (`:key-root`) and keeps its written quality, like a written accidental: shifting its tones one by one would change the quality (`f:maj` under G would become f# a c).

**2026-10-02 — The algo registry as core.logic facts (`algo.logic.tree`); the tree builder types its draft with them.**
Decided against: plain-Clojure search (the registry's types are simple enough — 135 algos, `:same` the only type variable — but the user chose core.logic, the project's place to learn and use it); checking each slot on its own (`builder/produces` read `:same` as its declared `:any` input, so `cycled` fit everywhere and a grid source could go under it in a pitches slot, caught only by `t/check!` at Finalize).
Why: a half-built tree becomes one goal — `:any` a fresh variable, `:same` the first input's variable — so unification carries a slot's type down through any number of `:same` nodes, and the same facts answer `how`/`feeds`/`examples`/`surprise`. Two details matter for speed and sense. In searches an `:any` output stays the constant `:any` (it fills only an open slot), or every answer would be an algo that "gives anything". And `how` first checks, over types alone (`reacho`, a dozen types), that a chain exists at that depth: proving there is no bridge by searching trees means trying every depth-3 tree, which never finished. Derived data is cached against `registry/state`, the registry atom's value, because `registry/algos` builds a new map on every call.

**2026-10-03 — Species counterpoint after Jeppesen as a depth-first core.logic search over hard rules, dissonance judged as figures.**
Decided against: extending `algo.melodic.counterpoint` (motif imitation, greedy, falls back to rule-breaking notes); precomputed pair tables as the whole rule language (the rules that matter — figures, suspensions, parallels — span several notes and voices); core.logic's own `membero` search; one long search per call.
Why: a rule that can't be broken needs backtracking, so every choice (a bar's rhythm, each note) is a core.logic goal and every hard rule prunes as soon as its notes are known; the same `violations` that prune also power `check`, so the generator is tested by its own checker on all 90 mode × voices × kind combinations. A dissonance is legal or not by the figure it makes in its own voice, so its approach is checked when placed and its departure when the next note comes. Notes carry their diatonic step so a diminished fifth is never mistaken for a fifth. Running it showed three things the design had to absorb: core.logic's interleaving keeps a stream per alternative and overflows the stack on long searches (`firsto` tries alternatives depth first instead); core.logic can't walk Clojure sets, so the finished score is handed out boxed; and plain depth-first search thrashes on doomed prefixes — many short shuffled searches, with the cadence pruned up front (the last bar's notes, the penultimate's approach), find solutions in milliseconds to seconds where a few long searches found none. Voices never cross, a simplification that keeps the lowest voice — against which consonance is judged — well defined.

**2026-10-03 — JDK 25 with generational ZGC and compact object headers; counterpoint searches in parallel; JavaFX 25.**
Decided against: staying on JDK 21; adding the JDK-25-only flag behind -XX:+IgnoreUnrecognizedVMOptions or a separate profile; silencing JavaFX 17's sun.misc.Unsafe warning instead of upgrading JavaFX; racing the counterpoint searches (first to finish) by default.
Why: the engine plays from one sender thread 100 ms ahead, so a GC pause is a late note — ZGC keeps pauses under a millisecond; compact headers shrink Clojure's many small objects. The counterpoint's searches are independent, so they run one per core and are taken in seed order, keeping the exact result a run in turn gives; on 16 cores and JDK 25 the slowest of the 90 mode × voices × kind combinations went from ~7 s (one at a time, JDK 21) to ~0.5 s with identical penalties. Racing would be faster still but trades the best-of-ten and reproducibility, so it stays an idea for live use. JavaFX 25.0.4 matches the JDK, drops the Unsafe calls, and needs --enable-native-access for its native libraries.

**2026-10-03 — Drum grooves as parallel Drum/Rest layers; a hit's velocity is the Drum's `:dynamic`.**
Decided against: keeping the source's own `{:note :start :dur :vel}` tick maps and MIDI writer; one monophonic stream of drum "chords"; the source's own humanize pass; an absolute per-hit velocity.
Why: one layer per kit piece is what a drum part written in musics text is (`{ [x4\36 r4 ...] [r4 x4\38 ...] }`), so the groove plays, renders and previews through the existing Form paths, while a chord of drums couldn't carry a different velocity per hit. Positions are exact whole-note ratios, so swing and triplet rides stay exact. Onset and velocity spread already come from `:humanization`. `:dynamic` is the offset a Leaf already carries, so a ghost note stays softer than a backbeat whatever the surrounding `!p`/`!f`; `resolve-drum` now reads it like `resolve-leaf` does. Musics text has no way to spell a drum's `:dynamic` yet, so `part->mus` drops it, as it already does a note's.

**2026-10-03 — Drum accents are articulations, with four levels; generated grooves use the same four.**
Decided against: a numeric per-drum velocity in text (`\v:-20`); keeping the groove algo's continuous velocities; a ghost spelling outside the articulation rule.
Why: a drum part needs ghost notes and accents, and `->`/`-^` already mean accent/marcato on notes with a `:dynamic` offset, so a drum takes the same `Articulation` and the same table, plus `\ghost` (−20). Snapping the generator's velocities to those levels is what makes a groove written out by `part->mus` read back identically; the variation the continuous values gave comes from `:humanization` instead. `DrumMod`'s name excludes the articulation names so `x8\ghost` is never a drum called ghost. Adding this exposed two older parser bugs, both fixed: a named articulation (`c4\accent`) was ignored (the walker looked for `:Name` under `:ArticulationName`), and each extra dot multiplied by 1.5 (`2..` = 9/8, not 7/8).

**2026-10-04 — Help worked out from action facts with core.logic (`core.assist`), replacing `core.adviser`.**
Decided against: keeping hand-written suggestion sentences ranked by tier and intent (`uh?`/`advise`/`advise!`); planning from the current state only; a second algo catalog read from docstrings on disk.
Why: the adviser's sentences had drifted (`:stage`/`:commit` after `parse` began committing at once, `(advise 4)` documented as the wrong phase, nothing about `algo.tree`), and it could only react. One fact per action (needs, gives, call) lets suggestions, plans to a goal and why-not all be derived, so a command is suggested once it has a fact and disappears with it; the same style of relation `algo.logic.tree` uses for algos. History stays: what was done leaves facts no state shows (a tree made, a file rendered), and an action taken proves its needs held. The GUI shows the facts on its buttons rather than asking questions. `show-algos` prints the registry, which knows types and params and is kept complete by its catalog test; helpers that aren't algos are reached through `doc`. See `doc/md/why/assist-with-logic.md`.

**2026-10-04 — Algo types are named by their element: `:pulse` `:dur` `:pitch` `:weight` `:onset` `:number` `:point` `:stroke` `:pair` `:leaf` `:part`.**
Decided against: plurals (`:pitches`, `:durations`, ...), `:grid` for a 0/1 pattern, `:notes` for the end product.
Why: step 1 of the leaf principle (`doc/md/why/algo-audit.md`): glue is named `from->to` with one element on each side (`pulse->dur`, `weight->volume`), so the types it joins need the same singular names. `:pulse` says what one element is (a pulse on or off); `:leaf` is what every tree finally makes; `:part` is one of several parallel layers. Types appear only in `:algo` metadata, so the rename touched `:in`/`:out` positions and the code and docs that name a type, never the Leaf field `:pitches` or the `notes` algo.

**2026-10-04 — Glue as ordinary algos, leaves blended step by step, volume absolute, rests in the dur stream.**
Decided against: one leaf algo taking all five materials (unused ones given as constants); several leaf algos per combination; volume as an offset on the context's (the drum accents' `:dynamic`); a negative duration or a nil pitch as the only way to write a rest.
Why: every glue function, `leaf` and the blend steps take data children and params and give one type, so they type-check, appear in the builder and get GUI controls like any algo. `(leaf dur pitch)` plus `+volume`/`+articulation`/`+instrument` lets a tree use only the materials it has. Volume is the leaf's own level (a new `:volume` field `resolve-leaf`/`resolve-drum` prefer over the context's), as asked. A rest is its own type with no pitch, so `pulse->dur`'s leading silence is a Rest in the dur stream that `leaf` passes through.

**2026-10-04 — `gm-sound-set` holds MIDI program numbers (0–127).**
Decided against: GM's printed 1–128 numbering with a `dec` wherever a name meets MIDI.
Why: `!instrument:`, the `:instrument` context key and a program change all take the MIDI number, so a 1-based table played the patch above the named one wherever a name was looked up (the GUI's instrument dropdown and `record-midi` played Viola for "violin"). One numbering, MIDI's, everywhere.

**2026-10-04 — The algo that assembles leaves is `zip`, not `leaf`.**
Decided against: naming it `leaf`.
Why: a leaf is a domain thing (a note, chord, rest or drum, `core.domain.flat-domain/leaf`); the algo zips dur and pitch into leaves, so it is named for what it does. The `:leaf` type keeps its name: it is what `zip` produces.

**2026-10-04 — A note's `\name:value` Modifier is a per-note override of a context key.**
Decided against: leaving Modifiers as inert `mod_*` entries in `:modifiers`; one leaf field per overridable key.
Why: the grammar has always let a note carry `\name:value`, but nothing applied it, and the walker read an integer value as a note value (`\vol:90` was stored as `1/90`). A note can need any played key for itself (volume, instrument, panning, tempo), and articulation was already such an override (the leaf's own wins over the context's). So the walker stores modifiers as one `:overrides` map under canonical keys, values read as `!name:value` reads them (ModValue now takes signed numbers and ratios, as Assignment's Value does, so `\pan:-1.0` can be written), and `resolve-common` merges it over the sampled context. It is also the per-note form algo trees should write (`doc/md/algo-context.md`, 4.1).

**2026-10-04 — Generated per-note material is written as overrides, the same as a note's `\name:value`.**
Decided against: step 2a's own leaf fields (`:volume`, `:program`) beside the Modifier.
Why: once the Modifier worked as a per-note override (entry above), the fields were a second, untextual way to say the same thing. `+volume`, `+instrument` and the new `+override` (any played key) write `:overrides`; resolve reads only that; `part->mus` writes overrides back as `\name:value` and a note's articulation as its shorthand, so generated leaves round-trip through text. A drum accepts Modifiers too (`x8\38\vol:90`).

**2026-10-05 — A dynamic glued onto a note is that note's own volume; a note can't carry a hairpin.**
Decided against: LilyPond's meaning (`c4\f` holds until the next dynamic, written as a context point); hairpins glued onto notes (`c4\<`, `c4\mf<`, `c4\mf\<`); ignoring them silently.
Why: per-note material belongs to the note (overrides, 2026-10-04), so `c4\f` is the same override as `c4\vol:70` and the next note is back at the context's volume. A crescendo spans time, so it can only be written where time-spans are written: as an instruction (`!vol<`, `!vol:mf<`, `!vol<16:ff`); the grammar no longer accepts it on a note. LilyPond keeps its own meaning through the importer, which writes a dynamic as `!f` before the note and a hairpin as `!vol<`/`!vol>`, joined to that note's dynamic as `!vol:mf<`. All 128 `.ly` files on this machine still convert and parse.

**2026-10-05 — The duration type is `:duration`, and the glue that makes it is `…->duration`.**
Decided against: `:dur` (step 1's short form) next to the Leaf's `:duration` field and the Data container's `duration` type.
Why: a type means one thing under one name throughout the program -- grammar, domain, trees -- so the tree type takes the domain's spelling, and the glue named after it follows (`pulse->duration`, `onset->duration`, `number->duration`, `stroke->duration`, `point->duration`). The `notes` algo's `:dur` param is a setting, not a type, and goes with `notes` in step 2b.

**2026-10-05 — Bridges, values and streams.**
Decided against: "glue" (step 2a's word), "translator" (sounds like the importers), "mapper" (reserved for domain translation); "atom"/"list" for one versus many (an atom is also a Clojure reference, and the tctx is one); one name for a conversion whether it takes one value or a stream.
Why: "bridge" was already this project's word for a one-way conversion between types (the lib's `bridges` category, `doc/md/bridge-table.md`, `algo.logic.tree`'s `bridgeo`). A type names one **value** (`:pitch`, `:duration`, singular as in the grammar and domain); a tree carries **streams** of them, often lazy or endless. So a **value bridge** converts one value and is named in the singular (`degree->pitch`); a **stream bridge** is the tree algo and is named in the plural (`degrees->pitches`) -- the name says which. A stream bridge maps its value bridge where one exists; a bridge that needs neighbours (`pulses->durations`) or the whole stream (`weights->pulses`) exists only as a stream bridge.

**2026-10-05 — Tools are marked `>` and work within one type.**
Decided against: plain `cycle`/`take`/`map`/`filter`/`shuffle` (they would shadow `clojure.core` in the REPL's `user` ns, which refers every lib constructor); keeping `cycled`/`head`/`shuffled`/`stretch` beside the new names.
Why: the tool list from the leaf principle (zip, filter, map, scale, stretch, cycle, take, shuffle) names operations that keep the type and take any material. `cycle>`, `shuffle>`, `take>` and `stretch>` replace the old names; `map>`/`filter>` take a `:fn` param; `scale>` maps one number range onto another, lazily, so a number range onto a scale is `scale>` then `degrees->pitches` -- which is what replaces the old `degrees` bridge in step 2b. Category `tool`. "random" from the list is not built: `algo.random` already has the stream tools (`choose-from`, `choose-n`, `sputter`) and `shuffle>` covers reshuffling.

**2026-10-05 — One way to make notes: `zip` and the bridges (step 2b of the leaf principle).**
Decided against: keeping `notes`, `pair-notes`, `gate`, `degrees`, `gaps` and `density` beside `zip` and the bridges; `gate`'s rests on every 0 as the default; a pair bridge (`pairs->pitches`/`pairs->durations`) or a pairs-taking `zip` for counterpoint.
Why: two ways to make the same thing drift, and `gate` mixed rhythm into pitch. Every tree now ends in leaves made by `zip` from durations and pitches; `pulses->durations` makes rhythm legato (a 0 lengthens the note before it), and `+articulation` (`:staccato`) detaches it where a piece wants gaps. `degrees` is `scale>` then `degrees->pitches`; `gaps` is `onsets->durations`; `density` is `weights->pulses`; `color-talea`'s isorhythm is `(take> (zip (cycle> talea) (cycle> color)))`. Counterpoint and species make leaves themselves (one stream per voice), like the drums, so `:pair` has no producer left. A live generator tree must end in `:leaf`; `t/live!` says so otherwise. `density-grid` and `color-talea` stay as plain functions.

**2026-10-05 — Every namespace sits under `musics.`; no `core/` directory.**
Decided against: bare top-level roots (`core`, `common`, `algo`, `input`, `output`, `gui`); `core/` as a grouping; grouping by tier (`musics.sound.engine`, `musics.play.wall`); `core.domain.core`.
Why: a project's namespaces belong under one first segment of its own, or they can collide with a dependency's (and with anyone using this as a library). `core/` grouped ten namespaces with no common job -- the domain, the store, the sound tier, the playground, help -- under a name that says nothing. Tier directories would claim a separation CLAUDE.md says the code doesn't have. So the namespaces sit flat under `musics.` and their names carry the meaning: `musics.domain` (the old `core.domain.flat-domain`; "flat" contrasted with a pointer model that no longer exists) with `.context`/`.resolve`/`.ornaments`, `musics.repo`, `musics.engine`, `musics.wall`, ...; `musics.algo.*`, `musics.common.*`, `musics.input.*` (the reader's `walker`/`builder`, formerly `flat-tree-walker`/`flat-core-builder`), `musics.gui.*` (no `lib` level) and `musics.midi.file`/`.live`. The grammar is the resource `musics/input/musics.ebnf`. Tests mirror the source under `test/musics/` (`musics.algo.bridge-test`), so a test is found by its subject's path and no test ns lands in Java's default package; a second test file for one ns sits beside it under a descriptive name rather than being merged into one. Entries above keep the names of their day.

**2026-10-05 — No algo gives `:any` but `layer`; timed events are not a type.**
Decided against: a timed-event type for `tala`/`djembe`/`pocket`/`humanize`/`patch` (maps of seconds with accents or strokes); `pocket` as numbers for `+override :micro` (first proposed, then dropped).
Why: the leaf principle wants raw types or leaves. What those maps carried splits into what the model already has: accents are weights (`tala`, and the accent levels of `text-rhythm`/`trend-rhythm`), strokes are drums (`djembe` makes Drum leaves), and timing feel is the note's own `:micro` (`pocket` reads each note's place in the beat from the leaves and writes it there) or the `:humanization` context key (so `humanize` stays a plain fn). `pocket` as a number stream gave the type checker a path from rhythm to pitch (`numbers->pitches`), which the leaf principle rules out. `patch` is a hard-wired demo with pitch bend and stays a plain fn. `chain` gives numbers, scale degrees by default.

**2026-10-05 — `:part` is split: parallel leaf parts, pulse layers, and picks.**
Decided against: one `:part` type for both parallel music and sets of alternatives; drum parts made directly by the layered rhythm algos (a `:drums` param per layer); removing the alternative sets from the tree.
Why: `:part` held three things -- parts that sound (drums, counterpoint), pulse layers meant to sound together (polyrhythm, Clapping Music) and alternatives to choose from (necklace, crossover) -- so `layer` could only give `:any`. Now `:part` is parallel parts, each a stream of leaves, made by `drums`/`counterpoint`/`species` or joined with `parts`/`+part`, and `t/play!` plays it at once. Pulse layers are `:layer`, kept generic so any layer can become any voice: `layer` picks one as `:pulse`, and naming each pick (`(layer polyrhythm :as :low)`) routes each layer through its own subtree into `parts` -- no special evaluation, two instances of a deterministic generator give the same layers. The alternative sets give one `:pulse`, chosen by an `:index` param, so the choice stays in the tree with a slider; the full-set fns stay plain. `weights->pulses` never keeps a weight of 0 or less, so accent streams (`text-rhythm`, `tala`) give every accented pulse at `:density 1.0`.

**2026-10-11 — Text commands are bare words: `repeat`, `transpose`, `grace`, …, without a backslash.**
Decided against: keeping LilyPond's `\repeat`/`\transpose`/`\grace`/`\partial`/… spelling; renaming mu's `repeat`/`reverse`/`transpose` words to avoid sharing a name with the text commands.
Why: the backslash now means one thing -- a variable reference (`\motif`) or something glued onto a note (`c4\f`, `c4\trill`) -- and the text reads like mu, which has no backslashed words. A note letter starting a command (`grace`, `alternative`, `repeat`, `partial`, `chordmode`) can't be misread, since a note letter is never followed by more letters. A command and its mu word share the name because they do the same thing, prefix in the text and postfix on mu's stack (`transpose c d ( c e g )` is `[c e g] c d transpose`). The importers still read LilyPond's own backslashes; only the musics text they write changed. Glued suffixes, `c\breve` and `c\longa` keep theirs.

**2026-10-11 — mu: `**` makes copies, `repeat` is the text's repeat.**
Decided against: `**` joining the copies into one flat line; mu's `repeat` giving a stream of copies; a `times` word for "run this on fresh copies".
Why: a text command and its mu word do the same thing, so `[a b] 3 repeat` is `repeat volta 3 [a b]` -- one repeat, printed and read back as the text, `alternative` adding its ending. That leaves `**` the copies, each an element of its own (`[[a b] [a b] [a b]]`), which is what a quotation needs to change each one separately (`5 ** '( shuffle ) each 5 seq`), so no `times`. Volta, not unfold: they differ only by an alternative ending, which only volta takes. `R!` stores a repeat in a line of its own, as `parse` does a bare repeat.

**2026-10-11 — mu: `|` is a mark on the stack; `seq` and `par` gather to it.**
Decided against: counts (`3 seq`, `2 par`), alone or next to the mark; `|` at mu's top level as a bar value between loose notes.
Why: a count has to match what's on the stack and fails silently when it doesn't, taking an unrelated value below or leaving one behind; a mark sits where the group starts and can't be miscounted. One way, not two. `|` was free at the top level -- a bar line belongs inside brackets, `[c d | e f]`, as in the text, where it stays a bar line -- and PostScript's `mark` is the precedent. Marks will also separate a word's several inputs (an algo tree's `| color | talea`), the deepest mark it reaches being where its inputs end.

**2026-10-11 — Volta endings follow LilyPond's rule; mu builds them first.**
Decided against: an ending only after the last pass (the earlier rule, which allowed one ending); lining several endings up with the last passes; mu's `alternative` attaching an ending to the repeat below it; counting the endings.
Why: every pass of a volta repeat has an ending -- the brackets 1., 2., … of printed music -- so imported LilyPond plays as written, and the importer keeps every ending instead of the first. LilyPond's rule: the last pass the last ending, the passes before it the ones before, the earliest passes sharing the first; one ending follows every pass. Several endings are written as LilyPond groups them, one bracket each inside the alternative's (`alternative [[c] [d]]`), so the grammar is unchanged. In mu the endings come first, gathered to a mark (`| [c] [d] alternative [a b] 3 repeat`): `repeat` finds them under its body, no count can be wrong, and the endings print as they were typed.

**2026-10-11 — Tuplets are a count before a group, `3/2 ( c8 d e )`; a note value is a power of two.**
Decided against: only the per-note factor (`c8*2/3 d e`, the 2026-09-19 choice); a `tuplet` word (LilyPond's `\tuplet 3/2 { }` without its backslash); a factor after the group (`( c8 d e )*2/3`); a repeat count without its word (`2 [ … ]`); note values such as `c3`/`c20` (Humdrum **kern's `20` for a quintuplet sixteenth).
Why: printed music and LilyPond show a tuplet as a group under a count, three in the time of two, and the notes keep their written values; a factor on every note hid that. The count needs no word: a fraction before `( )` is nothing else in the grammar, since a bare number is never an element of a line. The `( )` body is transient like `reverse`'s, and every note inside keeps the factor as `:ratio`, so the printers write runs of notes back as the group, and the LilyPond importer writes `\tuplet`/`\times` as one -- which also lets it drop its per-note scaling. `c8*2/3` stays for a single note. A note value is then a power of two, dotted or not, as on paper: `c20` says only a length, not the written note or the grouping, and only lengths with a numerator of 1 have such a form. Repeat keeps its word: a whole number before `[ ]` would have been as unambiguous, but tremolo needs the word anyway and LilyPond spells it `repeat`.

**2026-10-12 — Repeat signs `[: :]`; `$`, `DS`, `DC`, `Fine` and `Coda` as marks in a sequence.**
Decided against: `|: :|` (a bar run would have to change meaning by what follows it); words with a backslash (`\segno`, LilyPond's spelling); expanding the jumps into repeats when the text is read; repeats inside the part jumped back to played once on the return pass, as printed music usually does; DC going back to the start of the whole piece.
Why: `[: … :]` is a bracket, like the rest of the text's structure, and reads as the repeat signs it looks like; it is `repeat volta 2 [ … ]`, an Iterator marked `:bars` so it prints back as written, and takes an `alternative` the same way. The navigation marks stay in the sequence as written, zero-duration nodes like a bar line, so every printer writes them back. `d/play-segments` turns them into the order the sequence plays in, and the walks (`musics.events`, `display-timed`) and `duration` follow it. Each mark belongs to the sequence it's written in, so DC goes to that sequence's start, and a `[: :]` inside repeats on every pass, unfolded the plain way. A pass jumped back to re-enters the sequence's context at the place it's written, so a `!tempo:` written after the segno doesn't carry into the return pass. `Coda` is written twice, as on paper: the return pass leaves at the first for the second. The walk while reading measures positions as written (`d/written-duration`), each child once.

**2026-10-12 — mu: `[a b] 2 repeat [c] [d] volta`, the passes varied by `vary`.**
Decided against: the endings first, gathered to a `|` mark (`| [c] [d] alternative [a b] 2 repeat`, the 2026-10-11 order); `alternative` as the word's name; a quotation inside `repeat` (`[a b] '( shuffle ) 2 repeat`); cycling the quotations, or LilyPond's endings rule for them, when there are fewer than passes; a pass number handed to the quotation (left for later).
Why: the repeat is written first and its endings after it, as they are read and played; `volta` takes what lies above the nearest repeat, so the repeat is the mark and no count can be wrong. Volta is the musical term for the endings; alternative isn't, so the text writes them `volta [ … ]` too (`repeat volta 2 [a b] volta [[c] [d]]`, `[: a b :] volta [c]`) -- the rule and the Iterator's field keep the name `alternative`. Varying the passes is a word of its own after the repeat, so `repeat` keeps one shape, a repeat fetched with `R@` or written as `[: :]` can be varied too, and several quotations, one a pass, vary each pass differently. One quotation means every pass, as many as passes one each; any other number is an error rather than a guess.

**2026-10-12 — `repeat 2 [ … ]`: no type word; `volta [ … ]` names the endings.**
Decided against: LilyPond's `repeat volta 2`/`repeat unfold 2` in the text; keeping `unfold` as a way to say "no endings".
Why: with the endings written `volta [ … ]`, `repeat volta 2 [x] volta [e]` said volta twice, and `volta` and `unfold` played the same -- only volta took endings, which a repeat now takes or not. So a repeat is `repeat 2 [x]`, its endings `volta [[e1] [e2]]` after it, and tremolo keeps its word (`repeat tremolo 8 [ ]`), being a different thing. The LilyPond importer writes every `\repeat volta`/`unfold`/`percent` as `repeat n`; the Iterator keeps `:repeat-type :volta`.

**2026-10-12 — A tuplet's count is written with a colon, `3:2( c8 d e )`.**
Decided against: the fraction count `3/2 ( c8 d e )` (the 2026-10-11 choice); the factor before the group (`2/3( … )`, `*2/3( … )`); the count in the text and the factor in mu.
Why: `/` meant two reciprocal things -- a count in `3/2 ( )`, a factor in `c8*2/3` and mu's `2/3 *` -- so `[c d e] 2/3 *` printed as `3/2(…)`, reading like the opposite of what was typed. mu can't use another notation than the text: a literal is musics text and mu prints what it reads. So the count gets the score's own spelling, `3:2`, three in the time of two, and the rule is one: a fraction is a value or factor, a colon ratio a count. The old `3/2 (` is refused, so no text changes meaning silently. The LilyPond importer writes `\tuplet 3/2` as `3:2( … )` and `\times 2/3` the same.

**2026-10-13 — mu: `>>` starts material at a boundary; `>>>` joins; `[]` stops; `./.`, `[<]`, `[^]`.**
Decided against: `>>` as play+ (now `>>>`); `>>` joining rather than replacing (joining at a boundary is `>>+`, a word of its own); a new conductor table for "the next mark"; inverting around the first note.
Why: a performer changes material in time with what plays -- at a bar line of a chosen strength or when the current material (or its repeat's pass) ends -- and the conductor already signals both: a `:mark` per bar line, a section `:exit` per pass. `>>` registers a one-shot action on those keys and replaces what plays when the first one comes due; the signal carries its due time `:at`, so the new voice's `:t` 0 is the boundary itself, not the moment the sender got to it. "The next mark of strength c" is the one-shot key `[:mark c]`, which `signal!` also tries, rather than another table. In mu `|` … `||||` are marks with a strength, both for gathering and as `>>`'s boundary. `[<]` is the crab and `[^]` the inversion around the mean pitch, the axis `musics.algo.common.reshape/invert` already uses (through `d/invert`); with a fixed axis crab and inversion commute, so `[<^]` and `[^<]` agree. `./.` repeats the bar between the two bar lines before it and stands alone in its bar (a bar line before, a bar line or the end after), as the sign does on paper: a bar is always written out to repeat, and `./. ./.` or `./. e` are refused rather than making a bar of unclear length; it is a mark like `DS`, unfolded by `d/play-segments`.

**2026-10-13 — mu: a symbol in brackets acts on the whole, `[*]` copies.**
Decided against: `**` for copies.
Why: on material a bare symbol acts on every element (`*` scales each note's length, `+` transposes each pitch); the same symbol in brackets acts on the line as one thing -- `[*]` multiplies the whole into copies, `[/]` divides it into n parts, `[+]` adds two lines into one, `[%]` rotates it (modulo), `[?]` puts it in a random order, `[~]` loops it (an endless repeat, a value rather than a play, so `>>`/`>>+` can start it at a boundary; the text writes it `repeat ~ [ … ]`), `[&]` sets two lines side by side as `[+]` sets them one after the other, `[:]` puts it in repeat signs, `[!]` writes it out as it plays (the order `d/play-segments` gives), `[|]` bars it by its meter -- a note across a bar line cut into note values and tied, a nested part or tuplet note that crosses one left whole and that bar line left out, rather than guessing a split -- `[<]` turns the whole around, `[-]` mirrors it around its mean (negation is a mirror around zero, and a line's zero is its mean), `[^]` around its first note, the classical inversion, so `[<^]` and `[^<]` differ. `[+]`, `[%]` and `[?]` are the tools `then`, `rotate` and `shuffle` under a symbol. A qualified name's namespace is a name, so `[/]` isn't read as `ns/word`. One reading for every bracketed symbol, where `**` was a second star with no rule behind it.

**2026-10-13 — Gervill beside Fluidsynth.**
Decided against: replacing Fluidsynth; Gervill with its own Emergency GM sound set; Java's default 200 ms latency.
Why: Gervill needs no setup (no qsynth, `snd-virmidi` or `aconnect`) and loads any `.sf2` from the REPL, which makes trying sounds quick; Fluidsynth keeps the better effects and stays the default. Gervill's own sound set is too thin to judge sounds by, so it loads FluidR3_GM when present. 200 ms is heard as a lag on `>`; 30 ms needs one `--add-exports` for the internal `AudioSynthesizer` -- the only way to set it.

**2026-10-13 — mu: `sounds` goes through drums and instruments by number.**
Decided against: `+` stepping a drum's key (transposing a drum line would change its sounds); a writer for a leaf's instrument or key.
Why: trying a soundfont means hearing one note across many instruments or keys; `sounds` builds a line of copies, as `zip` builds one, so leaves keep readers only. Built on Gervill's branch, where soundfonts change from mu.

**2026-10-13 — mu: `[.]` pauses, and again resumes.**
Decided against: `[||]` for the pause sign (`||` is a bar-line mark, which `>>` waits for); separate symbols for pause and resume.
Why: one word works like a play/pause button; `[.]`, a held point, pairs with `[]`, nothing playing. Like `[]` it acts on what plays rather than on the line, so the playback words stand apart from the rule that a bracketed symbol acts on the whole.

**2026-10-13 — Drums: a bare `x` is the previous drum, and a tie means one stroke.**
Decided against: a tie on a drum as on a note (no note-off, the next note struck again) -- a drum is one stroke, so that would change nothing heard.
Why: written drum parts repeat one sound (`x8\36 x x x`), so the key is inherited as a duration is. A tie on a drum is a longer value, one stroke: the next drum of the same key is a held continuation (`:held`), played as a rest. That lets `[|]` cut a drum at a bar line as it cuts a note.

**2026-10-13 — A key is a mu value, and is spelled as notes are.**
Decided against: `b` for a flat tonic (`Bb.major`) beside `&`; a quoted key literal (`'D.major`); a separate word for playing in a key (`rekey`).
Why: a key was only a setting inside a context; as a value words take and give it (`with`, `scale`, `degrees`, `tonic`, `key`, `+`). `D.major` can't be mistaken for anything else -- a scale is required, without it `D` is the note -- so it needs no quote. `with` already means "this under that", so a key is one more thing it takes. One spelling for accidentals everywhere: notes use GUIDO's `#`/`&`, so keys do too, and the importers write `&`. A key `!key:` can't name is an error now, not ignored.

**2026-10-13 — Every key a tonic can name; pitches print as written.**
Decided against: spelling every black key as a sharp; respelling enharmonic keys (G# minor as A& minor).
Why: with the 13 circle-of-fifths tonics alone, `G#.minor`, `D#.minor`, `A#.minor`, `C#.major` and `C&.major` named nothing; the key table now has their tonics, and moving a key picks, of the tonics on its new pitch, the spelling with fewest accidentals for that scale. A printed pitch keeps what was written -- its token, else its key's letter, else the side (flats or sharps) it was written on -- so B& minor reads back in flats and printing stays isomorphic to reading.

**2026-10-14 — `!i:40,73,0`: several instruments on one context.**
Decided against: one event per instrument in `musics.events` (a doubled note is one note of the music; `events` stays the music, the engine and the file renderer sound it per instrument); a list for every context key (only an instrument has a meaning as a set; other keys refuse one). A note takes a list too (`c4\i:40,73`), as a per-note override like any other.
Why: a written line doubled by several instruments -- a flute and a clarinet in unison -- is one line with several timbres. The context's `:instrument` holds a vector, `resolve` passes it as `:program`, and the engine plays each program as a layer of the voice, on its own channel from the `[program cc]` pool, so three instruments take three channels and 15 timbres stay the limit.

**2026-10-14 — A layered drum is one drum with several keys.**
Decided against: `\i:` on a drum (a drum has no program; its sound is its key on the drum channel); a drum chord in `< >` (a chord is pitches, a drum is a stroke).
Why: a kick layered with a clap is one stroke, so it is one Drum whose key is a list, written as an instrument list is (`x8\36,39`, `x8\kick,clap`). It resolves to one event with all its keys as pitches on channel 10, which the engine and the MIDI file already sound together; a bare `x` repeats the layer, and a tie holds it when the next drum has the same keys.

**2026-10-14 — Ratings keyed by mu text; keys at the prompt; sounds first.**
Decided against: `l`/`n`/`d` as words (`d` is a note, and a word can't be typed mid-input); Alt+l/n/d and Alt+arrows (too far apart, and arrows not sent by every terminal); plain keys (`>` plays, `.s` and `[/]` are words); a notation of its own for what was rated; fixing per-dimension bitmaps now; ratings in the repo.
Why: rating should never interrupt work, so Alt keys rate from the prompt while a line is half typed -- three neighbours, `,` `/` `.` to rate (dislike, meh, like) and shifted `<` `?` `>` to move (back, again, next) -- answering above it as `echo` does, and the words `like`/`meh`/`dislike` do the same from code. What was heard is stored as mu prints it -- it reads back exactly, so it can be played again and anything can be derived from it later; the machine-readable signatures (a bitmap per dimension of the material) wait for the material's dimensions to be settled, and will be recomputed from that text. The file is the user's taste, not composed material, so it lives beside `~/.mu-history`, appended and never rewritten. Sounds come first because a soundfont is chosen by ear and its instruments are many; an audition plays them one by one in the background so the prompt stays free, and a rating moves it on.

**2026-10-14 — mu: `[.]` stops, `[,]` pauses.**
Decided against: `[]` for stop (it reads as an empty line, not a word) and `[.]` for pause.
Why: a full stop ends, a comma holds -- the two marks say what they do, and they sit side by side with the feedback keys (`,` `.`). They act on what plays rather than on the line, like every playback word.


**2026-10-14 — Algos are offered as the half products they deliver.**
Decided against: hand-written wrappers per source and half product (148 of them, drifting from their source); one specialised algo per half product with a param choosing the bridge (`walk` by range or as scale steps are two ideas, so two names: `pitch/walk`, `pitch/walk-degrees`); merging number→pitch's two bridges; dropping raw sources and bridges from the registry (coupling and raw-only operations still need them).
Why: a composer thinks in pitch, duration, volume and articulation, not in pulses and numbers; how an algo works inside matters little. The registry derives each specialised algo from a source and a bridge, so it can't drift and needs no code. Bridge params carry the half product (`:pitch-lo`), so a source's pitch and volume never share a setting, and its input range defaults to what the source gives -- a bridge's 0..1 default would clamp most sources to one note. Half products that belong together share one run through `:as`, keeping each swappable on its own. The catalogue groups by what an algo delivers; raw material moves to a workshop shelf. The names are namespaced by half product (`pitch/lorenz`), which reads "a pitch from lorenz" and groups in completion.

**2026-10-14 — A seed of 0 starts xorshift from a fixed state.**
Why: xorshift's state 0 never leaves 0, so `(seed! 0)` made every draw 0.0 and the rejection samplers (gamma, beta, chi-square, student-t) loop forever.

**2026-10-14 — Pulse algos vary durations through a grid inside the box.**
Decided against: rewriting emi, mutate and the rest on durations (two versions of each idea); a public durations→pulses bridge (bridges go one way, raw to half product; the way back stays inside a specialised algo).
Why: on the shop floor a rhythm is durations, and the rhythm algos think in pulses. Lifting each pulse algo with its grid (`:duration-pulse`, the same param going in and out) gives `duration/emi` and the rest for free, derived like the other specialised algos. A duration rounds to whole pulses, so the grid is the resolution; mid-line rests are absorbed into the note before, as a duration stream already holds them.

**2026-10-14 — mu: a leaf reader on a line takes the line apart.**
Decided against: separate plural words for a line (`pitches` already reads a chord's pitches); `map` alone (`'( duration ) map` works, but taking a line apart is common enough to read as one word); bridges as mu words (they are inside the algos now).
Why: with half products, varying one aspect of a line means taking out that stream, changing it, and zipping it back. `pitch`, `pitches`, `duration`, `volume`, `articulation` and `instrument` already name the half products of one leaf; on a line they give each leaf's, so `x duration x pitches zip` is `x`. Selection takes a quotation as its test, as `each` and `vary` do, and `mute` keeps a line's rhythm where `remove` closes the gap.

**2026-10-14 — Algo params are `@name:value` in a context; a tctx becomes a Context.**
Decided against: algo params as plain `!` keys (`!k:5` is already the key, `!p` panning -- aliases collide silently); `$` as their sigil (the segno in musics text, a local in mu); a flat tctx beside the music's contexts; mu bindings as an algo's settings.
Why: a tree's settings are a scope like any other -- set on a node, on the tree, or in the music where it plays -- and contexts already give scoping, saving in the repo, text, the GUI and envelopes. `@` is free in both grammars and keeps algo params in their own names inside the same context, so `@k` never meets `!k`. A qualified name (`@bass.k`, `@euclid.k`) is read before the plain one, replacing the flat tctx's renamed keys. The tctx stays, as an ordinary Context with `@` keys, first in the chain. Values are read once per run, so no timing is involved (no ramps on `@`).

**2026-10-14 — mu: the algos are words by shelf, their settings a context on the stack.**
Decided against: same-named bindings as an algo's settings (`'k 5 =`: mu's bindings would become a second, flat tctx); the workshop and the tools as words (raw material stays inside the algos, and mu has its own tools); the shelf namespaces in use by default (lorenz is pitch, duration and volume: ambiguous unqualified).
Why: a context is already a mu value, so `^{ @k:5 @n:16 } duration/euclid` needs no new syntax, prints and stores like any other context, and sits in the same chain a tree reads -- the context first, then the music's (`:ROOT`), then the defaults. The words are generated from the registry, so a new algo is a new word with no code.

**2026-10-14 — mu: `durations`, not `duration`.**
Why: on a line it gives a stream of durations, and it pairs with `pitches` in `x durations x pitches zip`; the plural reads as what comes back. On one note it still gives that note's length.

**2026-10-15 — mu: a reader's singular reads one note, its plural a line.**
Decided against: `pitch` as a chord's lowest (a chord's pitches would need a word of their own, and `zip` couldn't rebuild chords); both forms working on both (softer rule, more surprises).
Why: `pitch`/`pitches` already sounded like one/many; the same pair for every half product (`duration`/`durations`, `volume`/`volumes`, `articulation`/`articulations`, `instrument`/`instruments`) makes the rule one to remember. `pitch` gives a chord's pitches as a list, so `pitches` on a line gives what `zip` needs to put chords back. The singular on a line is an error naming the plural, rather than a guess.

**2026-10-15 — mu: `<.>` stops, `<,>` pauses.**
Decided against: keeping `[.]`/`[,]`, square brackets being the sign of a word that acts on the whole line.
Why: stop and pause act on what plays, not on a line, so they take playback's own signs, `<` and `>`, beside `>`, `>>`, `>>+` and `>>>`. The full stop ends and the comma holds, as before; only the brackets changed, so `[ ]` again means "the whole line" without exception.

**2026-10-15 — mu: `with` writes the settings in front of a line.**
Decided against: wrapping every value in a line that holds the settings (`[!ff [c d e]]`).
Why: it sounds the same -- the line's own settings come after the inserted ones, and of two at one moment the later counts -- but a wrapped line is one element, so the next form tool silently acted on it as a whole (`1 rotate` changed nothing, `count` gave 1). Inserted, it stays a line of notes and reads as written by hand. A value on the stack is a copy, so nothing stored changes. A `{ }` or a repeat, with no line to write into, is still wrapped.

**2026-10-15 — A context written before the music comes first in its chain.**
Decided against: the material's own contexts nearest (a leading context only filling in what the music leaves open), which is how the walk had come to work -- each container's context and each note's baked chain went in front of a play arg's leading context.
Why: a context written before music is meant to set how that music plays: the play engine's own design said so from the start ("applies nearest, partly overriding", 2026-07-14), and the user relies on it -- `(play [:loud :verse])`, mu's `x ^{ !mf } >`, and in the text a `^{ }` or `:loud` in front of a line. It is kept first as an override link: `build-chain`, a group's fresh context and `chain-links` insert behind it, so nested lines and each note's baked chain stay under it. In the text the walker leaves a marker (the context's id, plain data for `write`/`load`) and still replays the points for what parsing reads. `with` keeps filling in: a value it makes is the music itself, not a performance of it.

## 2026-10-15 — mu: Alt+. stops, Alt+, pauses

`<.>` and `<,>` are awkward to type, and stopping is wanted most while
typing something else. The unshifted Alt keys go to playback (Alt+.
stop, Alt+, pause, Alt+/ again); rating moves to the shifted ones (Alt+<
dislike, Alt+? meh, Alt+> like), and an audition's back/next to Alt+- and
Alt+=. Decided against: Alt+[ / Alt+] for back/next (Esc [ starts a
terminal escape sequence).

## 2026-10-16 — mu: rating on Alt+j k l

Rating and moving through an audition sit on three home-row neighbours:
Alt+j k l rate (dislike, meh, like), Alt+J K L move (back, again, next).
A letter sends a distinct code with Shift, where Ctrl+Alt with `<` `>`
can't be sent by a terminal. Decided against: z x c (left hand, equally
free), q w e and a s d (terminal menus on Alt+E and Alt+S), digits
(JLine's digit-argument). Lost: Alt+l, JLine's lowercase-word.

## 2026-10-16 — mu: the row forms [R] [I] [RI]

mu's crab and inversions take the serial names: `[R]` retrograde, `[I]`
inversion around the first note, `[RI]` the inversion backwards;
transposition stays `+` (I5 is `[I] 5 +`), so no number in the word and
no `[P]`. `[-]`, around the mean, stays: it keeps the register. Dropped:
`[<]`, `[^]`, `[<^]` (IR is RI transposed), `[^<]`. `[R]` is musics
text for a line with a bar's rest, so mu's grammar reads exactly `[R]`
as the word, before the literals; `[ R ]` stays the rest. mu never
prints `[R]`. Decided against: `[C]` (the note C), `[K]`/`[KU]`
(German beside English I). The same words in `.mus` text are parked,
doc/md/row-forms.md on branch `grammar`.

## 2026-10-16 — mu: {2} {3} … {n} in place of [&]

`[&]` put the top two side by side; `{n}` puts the top n, with the
count in the brackets that make a parallel: `[c] [e] [g] {3}`. `{2}` is
no musics text (a bare number is no element), so the grammar reads it
before the literals. `par` still gathers everything above a `|` mark.

`[2]` `[3]` … (the top n as a line, `seq` counted) and `{+}` (the parts
of two parallels in one, the first keeping its settings; a line is one
part) complete the pairs: `[ ]` makes or acts on a line, `{ }` on a
parallel; `[n]`/`{n}` group, `[+]`/`{+}` join.

## 2026-10-16 — mu: twins for every sign; >+; no <.> <,> stretch

Every sign word has a named twin, a name that is also a valid Clojure
symbol, so the vocabulary could be offered from Clojure too:
`retrograde` `inversion` `retrograde-inversion` `forever` `repeat-signs`
`unfold` `barred` `measures` `copies` `parts` `line` (`n line` = `[n]`)
`together` (`{n}`) `beside` (`{+}`) `chord` (`<>`), beside the existing
`then` `rotate` `shuffle` `invert`. `loop` was avoided (Clojure's), so
`[~]` is `forever`. Playback is regular: `>` now, `>>` at the next
boundary, `+` joins (`>+`, `>>+`); named `play` `play+` `play-next`
`play-next+`. `>>>` is gone (it was `>+`). `<.>` and `<,>` are gone:
`stop` and `pause` (which now also resumes) are words, Alt+. and Alt+,
the keys. `stretch` is gone: it was `*`.
`[:]`'s twin is `repeat-signs`, not `twice`: a word of one's own called
`twice` (`: twice dup ;`) is too likely, and would be ambiguous.

## 2026-10-16 — mu: numbers by words, the dot only Forth's

The number operations are words: `add` `sub` `mul` `div` (assembly's,
Forth's) and `lt` `gt` `le` `ge` `eq` `ne` (Unix test's, Fortran's),
beside the existing `mod` `min` `max` `neg` `abs`. The plain symbols act
on material, so numbers needed their own spelling; a dot in front
(`.+`, `.<`) made twelve dotted words beside Forth's `.` `.s` and the
range `..`. Words read as what they are, match `mod`/`min`, and are
Clojure names (`.+` is not -- a leading dot is Java interop). Decided
against: a letter prefix (`n+`, `n<`), still a sign to decode; `minus`
for subtraction (`min` is the minimum). `=` stays binding: next to `eq`
it no longer reads as a test.
Binding is `:=` (`'motif [c e g] :=`), not `=`: assignment's own sign,
so `=` can't be read as a test; `=` alone is no word and points to
`:=` and `eq`.
`invert` is `[I]`, the inversion around the first note, so the word and
the serial sign agree; `[-]`, around the mean, is `mirror`.
`[-]` became `[M]` (mirror), beside `[R]` `[I]` `[RI]`: a letter like
theirs, and `-` on the whole never read as an inversion.

`[H]` and `[T]` (`head`, `tail`) take a count from the top if there is
one, else 1: `x [H]` is the first element as a line, `x [T]` the rest
(Lisp's head and tail), `x 2 [H]` and `x 2 [T]` the line split in two
(`take`, `drop`). The tail is what follows the head, not Unix's last n
(that is `take-last`). They take the place `[-]` might have had as
`split-at`'s sign.

## 2026-10-16 — mu: times counts plays, repeat counts repeats

`[*]`/`times` plays x n times (the text's `repeat n [ ]`, which counts
plays, as LilyPond's `\repeat` does). `repeat` counts as a musician
does: one repeat is one more pass, so `n repeat` plays n+1 times and
`0 repeat` leaves x. `[:]`'s twin is `repeats` (played twice). `[~]`'s
twin is `cycle`, merged with the stream word: on music a loop, on data
or a stream an endless stream; a loop's elements are what it plays, so
`[c d] cycle 5 take` takes from it as from a stream, and a repeat's
elements are its passes (`[c d] 2 times reverse` is `[d c d c]`).
Dropped: `[*]` as nested copies -- `x n [*] [!]` writes the passes out
as lines, each its own element.

## 2026-10-16 — mu: namespaces by what the words are for

`kernel` keeps the stack, quotations, numbers, binding, the repo, help
and files. The symbols on material (`+ - * /`, `cr`, `decr`) move to
`music`; playback and the synthesizers (`play` … `>>+`, `stop`, `pause`,
`echo`, `gervill`, `soundfont`) to a new `play`; the ratings and
auditions (`like` … `taste`) to a new `rate`. All are in use by
default, so nothing typed changes; `words` and qualified names
(`play/stop`, `rate/like`) show where a word belongs.

## 2026-10-16 — mu: cresc, dim, clear, cls; see takes a quoted name

`cr`/`decr` became `cresc`/`dim`, the score's own abbreviations (`decr`
read as decrement). `clear` clears the stack (it was `cs`) and `cls` the
screen (it was `clear`): the stack is cleared far more often. `see`,
`use`, `in` and `load` take a quoted name as well as one in quotes
(`'[R] see`, `'pitch use`), since `'name` is mu's own way to name a word.

## 2026-10-16 — mu: retrograde only, store/fetch, prev

`reverse` is gone from mu: `[R]` and `retrograde` say it, beside
`retrograde-inversion` (the text command `reverse ( … )` stays). `R!`
and `R@` have the twins `store` and `fetch`, for whoever doesn't read
Forth. The audition's previous item is `prev` (was `back`), as vim and
most tools say it.

## 2026-10-16 — mu's words from Clojure

`musics.mu.words` interns a function per mu word that has a Clojure
name, built from the registry at load (`musics.mu.bridge`), so a new
word needs nothing more. A function takes its arguments in mu's
stack order and returns what the word leaves (nil, a value, a vector):
the word runs on a fresh stack, so mu's own words keep one definition.
The letter signs are short forms (`R I RI M H T`); `line`/`together`
count their arguments. A Clojure fn is accepted where a quotation goes
(`musics.mu.value/quotation?`, `musics.mu.eval/call`). The namespace
refers nothing from clojure.core, since mu's names (take, first, map)
are its. Decided against: one wrapper per word written by hand (two
lists to keep in step); parsing stack effects for arities (optional
arguments, `[^{ }]`, `[n]`, make them unreliable -- variadic is exact).
Left out: the stack and control words, which mean nothing off the stack.
From Clojure, the words clojure.core already has by name and meaning
(take, filter, first, map, count, …, whatever their argument order) are
Clojure's, not mu's: one name, one function. `mu/elements` gives a
value's elements as a seq for them (a loop's endlessly, each element
printing as mu prints it) and `mu/line` makes music again. `cycle`
stays (on music it makes a loop, which Clojure's can't), as do
`repeat`, `key`, `next` and `load`, whose Clojure meaning differs.

## 2026-10-17 — transpose and reverse reach their whole body

`transpose c d ( … )` and `reverse ( … )` change everything inside, not
only the notes written directly in the `( )`: a nested line or parallel,
a referenced part and a repeat's body (and its endings, for transpose)
move or turn round too (`builder/deep-children!`). A part referenced
from outside the command (`:mot`, or one written earlier in the text) is
changed as a copy under a fresh id, so its other uses keep it as written;
one written inside the command is changed where it is, keeping its name.
A parallel keeps its parts' order, each reversed. `reverse` refuses a
repeat with `volta` endings: no repeat plays its passes backwards, so it
must be written out first. A drum isn't transposed. Both stay parse-time
and transient, as before, so playback and the printers are unchanged;
decided against for now: keeping them as nodes, realized at play time
(the row forms may need that; this needed only the walk).

## 2026-10-17 — mu: repeat counts plays, as LilyPond

`repeat` is `times` (and `[*]`): `[a b] 3 repeat` plays three times and
prints `repeat 3 [ … ]`, the number the text and LilyPond write. The
musician's count (one repeat = two plays, `n repeat` n+1 times) made the
mu word and the printed keyword disagree by one. Decided against:
dropping `repeat` from mu (the word typed then differs from the one
printed) or from the text too (`times 3 [ ]`, away from LilyPond and the
importers, `times tremolo` reading badly).

## 2026-10-17 — a name inside a nameless body is refused

`transpose c d ( x: c d )`, `reverse ( x: … )`, a tuplet's `n:m( x: … )`,
grace, and a variable's own `motif = [x: c d]` named a body that is never
stored under a name (spliced into its parent, or kept as the variable's
value), so the name was lost without a word. It is now a parse error
pointing to a line of its own inside, which keeps its name:
`transpose c d ( [x: c d] )`, `motif = [[x: c d]]`. This was the last
entry under CLAUDE.md's "Known rough edges".

## 2026-10-17 — mu: up, down, stretch, shrink

The symbols on material get twins like the bracketed signs: `+` `up`,
`-` `down`, `*` `stretch`, `/` `shrink` -- so the commonest operations
have names in mu and functions in Clojure (`(mu/up x 7)`), where `+` can
be no name. `stretch` comes back: dropped in the audit as a duplicate of
`*`, it is `*`'s twin under the twin rule. Not `diminish` for `/`: too
close to `dim`, the diminuendo.

## 2026-10-17 — shuffle [ … ]: a part ordered as it plays

`shuffle [ … ]` is a line marked `:shuffle`: playback (`musics.events`,
`display-timed`) orders its notes, lines and repeats anew each time it
enters it (`musics.compose/play-order`), so every pass of a repeat
around it differs -- what `vary` can't do for an endless repeat.
Instructions, bar lines and jumps keep their places. It stays a `:SEQ`,
so duration, the printers' brackets, write/load and everything else
treat it as a line; only the walk and mu's printer (`shuffle [ … ]`)
look at the mark. mu's `[?]` makes one (on data it still shuffles now;
`shuffle` always does). Spelled as a prefix command like `repeat` for
now; how mu's words and the text's spelling come together is the next
design question (doc/md/row-forms.md). Randomness is musics.algo.random's
seeded generator, so a seed repeats a performance.

## 2026-10-17 — mu's retrograde sounds backwards; naturals print with n

Four faults of `[R]`/`[I]` (doc/md/row-forms.md): a tie stayed on the
note it was on, now the note before its partner gets it; a line's own
instructions were dropped, now what they change (volume, a ramp, any
key with a point after the line's start) is written into each note as
its override, read where the note is written -- so a crescendo plays
as a diminuendo, note by note, and the instructions are left behind (a
setting at the start stays one); a line with jumps is refused. The
inversion's fault was the printer's: a natural the key alters printed
bare (`C4` in D major) and read back as the key implies, so printing
didn't read back -- `musics.input.reader.leaf-parser/spell-pitch` now
writes it with `n` (`Cn4`). `[R]` also reverses nested lines,
parallels' parts and repeats' bodies (a repeat stays one; one with
endings is refused), as the text's `reverse` does since 2026-10-17.

## 2026-10-17 — mu and the text, one vocabulary

One name, one meaning, on both sides; only the order differs: text
`name args body` is mu `body args name` (`transpose c d ( x )` is
`x c d transpose`). The bracket says when: a `( … )` body is changed
now, while parsing; a `[ … ]` body is a part that plays that way each
time (`repeat`, `shuffle [ ]`, `rotate n [ ]`) -- which settles
`shuffle`: `shuffle ( … )` once, `shuffle [ … ]` each time. The text
uses names, plus the row forms' letters because they are notation:
`retrograde`/`R`, `inversion`/`I`, `retrograde-inversion`/`RI`,
`mirror`/`M` ( … ), with an optional transposition (`I 5 ( … )`), nouns
as serial music and LilyPond name them (mu's `invert` became
`inversion`; the text's `reverse` became `retrograde`). mu keeps its
signs as shorthand for the prompt (`[R]`, `[?]`, `[*]`, …). Decided
against: the signs in the text (`* 3 [ ]`, `+ 7 ( )`, `% 2 [ ]`, `? [ ]`)
-- a score reads like a formula, and `%` is the comment; words after a
part (`[c d e] [R]`) -- the `{ [c] [R] }` rest-part trap and a word that
looks back; `up n ( … )` -- `transpose n ( … )` says it. `transpose`
takes semitones too (`transpose 5 ( … )`, mu `x 5 transpose`). The
retrograde in the text turns ties round and writes into each note the
value its body's instructions give it where it is written (from the
nearest context with a point there, else :ROOT's default), so it sounds
backwards; jumps and repeats with endings are refused. mu's new names:
`shuffling` (`[?]`), `rotating` (`rotate n [ ]`).
Short forms for three commands, in the text and as mu words: `TRP`
(`transpose`), `SFL` (`shuffle`), `ROT` (`rotate`); the printers write
the long names. Three capitals, so they can't be read as a note (`A`–`G`)
or as the bar rest `R`; single letters (`T`, `S`) were considered and
not taken.

## 2026-10-17 — choose [ … ]; [|] chooses, [||] bars

`choose [ … ]` (short `CHS`) plays one of its elements, picked at random
(musics.algo.random, seeded), each time it is entered -- a repeat around
it picks anew every pass; each alternative is one element, so a group
is written as a line of its own. Its length, where one is needed
(`d/duration`), is its longest element's. mu's `[|]` (`choosing`) makes
one: the quotations on top applied to the line make the alternatives
(`x '( [I] ) '( [R] ) [|]`), or without them the line's own elements.
`|` reads as "or"; barring by the meter, which was `[|]`, became `[||]`
(`barred`), the double bar standing for the bar lines it writes.
Picking evenly, the same alternative may come twice in a row; weights
are left for later.
`alternate [ … ]` (short `ALT`, mu `[\]` / `alternating`, made as `[|]`
makes `choose`) plays its elements in turn, one each time it is
entered, counted per voice as `rotate` counts. `[\]` was free (mu can't
read it as music); `\` elsewhere always introduces a name or a setting
(`\motif`, `c4\vol:90`, `x\38`), which `[\]` doesn't clash with.
`choose 3,1 [ … ]` weighs its elements, one weight per element in
order (whole or decimal, not all 0; a count that doesn't match is an
error); mu's `[|]` takes them as data on top (`x '[3 1] [|]`).
`alternate` takes none: its order is its own.

## 2026-10-17 — the random generator is xorshift32 again

`musics.algo.random.core/rnd-step` applied its three shifts to the
original state instead of each to the one before, so its draws were
skewed (rand-double averaged 0.34; `choose 3,1` played 7:1). It is
Marsaglia's xorshift32 now, each step kept to 32 bits; every seeded
sequence changed, no test depended on the old one, and the cookbook was
regenerated. `seed-test/draws-are-uniform` holds the line.

## 2026-10-17 — `eq` compares music by its notes

`eq`/`ne` compared music by identity: two lines read from the same text
are separate values (their own ids and contexts), so `[c d e] [c d e]
eq` was false. Music (a line or a note) is now equal when it prints the
same -- printing is isomorphic to reading, so equal text is equal
music, however it was written. Anything else still compares with `=`.

## 2026-10-17 — the readers keep a repeat; two loops zip into a loop

`pitches`, `durations` and the other plural readers read a loop's body
once, losing the loop. Reading every note as it plays (an endless
stream, printed by its start) was tried and rejected: the value no
longer says what it is. A repeat or loop around the line now stays
around the values -- `[c d e] [~] pitches` is `'[60 62 64] [~]`, `[c d]
3 times pitches` `'[60 62] 3 times` -- and data repeated by `[~]` or
`times` prints that way too (its elements are still all of them, or
endless). A repeat inside a line is written out; a loop inside one has
no end, so reading it is refused. Two loops zip into a real loop, the
notes they take to line up again (lcm of the lengths, counting only the
durations that use a pitch), so the result prints, plays and stores
like any loop.

## 2026-10-17 — mu/= is eq

From Clojure, `=` on two mu values compares identity, as mu's `eq` did,
so two lines read from the same text differ. `mu/=` is `eq`, comparing
music by its notes; clojure.core's `=` is left as it is.

## 2026-10-17 — algo words keep a repeat around their result

An algo word read a loop's body once and gave a line, and on a looped
stream (`x [~] durations duration/emi`) it read without end. As the
readers do, an algo now runs on what a repeat or loop repeats, and the
repeat goes back around the result: `[c8 d e4] [~] durations
duration/emi` is `'[ … ] [~]`. Several inputs must repeat by the same
count -- lining up loops of different lengths, as zip does, would make
the algo read a body it was not given. Inside a line a repeat is
written out and a loop refused, as for the readers.

## 2026-10-17 — LilyPond's \retrograde and \inversion import as row forms

The importer dropped `\retrograde` and `\inversion` and kept their body
as written. They now become `retrograde ( … )` and `inversion n ( … )`.
LilyPond inverts around a pitch it is given and then transposes it to
another (`\inversion around to`); musics inverts around the body's first
note, so the importer works out that note's pitch while converting the
body and writes n = around + to − 2 × first. No grammar change was
needed for a given axis. Checked against LilyPond 2.24's own MIDI: the
same pitches for `\retrograde` inside or around `\relative`, and for
`\inversion` around it or in absolute music. Only `\inversion` inside
`\relative` differs: LilyPond reads the inverted notes relative again
(`\relative c' { \inversion c' g' { e f g } }` sounds 87 110 132), the
importer gives the inversion meant (63 62 60).

## 2026-10-17 — swing as heard

`:swing` was a registered key nothing played, its scale (0 straight,
0.5 `!swing`, 0.67 `!shuffle`) at odds with the swing algo's (0.5
straight). It is now the long note's share of a pair, the jazz
convention and the algo's: 0.5 straight, 2/3 triplet swing, 0.75
dotted (`!straight` 0.5; `!swing` 0.6, as jazz swings, lighter than
2:1; `!shuffle` 2/3, the strict triplet feel of blues and rock -- 0.75
was too long), range 0.5..0.75. The pair
is two `:swingUnit`s, eighths by default -- chosen over "half the beat
from the meter", which would swing a 6/8 piece's dotted quarters into
an odd shape; a piece that wants sixteenths says so. Swing warps time
within each pair (the first unit stretched to the ratio, the second
squeezed into the rest) and moves each note's start and end by it, so
lengths follow -- a swung pair plays long-short with no gap, which
moving onsets alone would leave. Like `:micro` it changes only what is
heard: the voice's own clock, bars and conductor signals stay
straight, so a swung part stays in step with a straight one.

## 2026-10-17 — a fork inherits the pickup

Every forked voice started with `:partial-pending?` true, so a `{ }`
after a `partial` pickup counted the pickup a second time: its bar
numbers were off, and with swing every note of the branch was swung
from the wrong place. A fork now inherits the flag from the voice it
forks from. A `partial` opening a branch before any note still applies
there, since the flag is still set.

## 2026-10-17 — data holds nil and lists; eq without names

The plural readers give a rest's pitch as nil and a chord's pitches as
a list, so `[c r] [~] pitches` printed `'[60 nil] [~]`, which didn't
read back: data took atoms and numbers only. Data now takes `nil` and
a `'[ ]` inside it, read as a list of values, not a container of its
own, so a stream of values reads back as it prints. `eq` compares
music printed without names -- two lines of the same notes are equal
whatever they are called -- loops by what they repeat, and data
element by element; an endless stream that is no loop is refused
rather than compared forever. `times` on data keeps it data, printed
as its repeat.

## 2026-10-18 — a live voice reads the music it plays in

A live tree ran with its tctx's params, defaults filled in, so the
music's own `^{ @k:5 }` or `!key:` never reached it. It now runs with
what the tctx sets, then the voice's chain, then the defaults -- the
order `t/run` already has, so the tctx stays the strongest and the
music fills what it leaves. A generating tree reads the chain once per
run (at the voice's first note and after a change), not per note: a
setting that changes in the music mid-way isn't followed until the
tree runs again, which keeps the per-note cost a cursor step.

## 2026-10-18 — a rhythm's accents, metric or agogic

A rhythm gave durations but no accents. `pulses->volumes` and
`pulses->articulations` give one accent per onset -- one per note
`pulses->durations` makes, none for a rest before the first -- chosen
by `:accent`: `:metric` (the default) weighs an onset by its place in
the bar, Barlow's indispensability at the pulse's resolution in the
music's meter (`!Meter:`, read where it plays, 4/4 otherwise);
`:agogic` by its length, the log of its pulses against a bar's, so a
note a bar long is heaviest. One bridge with a setting rather than two
names: both read the same rhythm into the same half product, and a
setting lets a context switch them. Both are lazy, so an endless rhythm
works. A bar that isn't a whole number of pulses, or whose factors
aren't 2, 3, 5 or 7, weighs every onset alike.

## 2026-10-18 — groove: laid back or pushed

A groove template per position (as drum machines have) was offered and
not chosen: one value, `:groove` from -1 (pushed) to 1 (laid back), is
what a player varies. It moves a note by the weakness of its place in
the bar -- 1 minus the meter's Barlow weight at a sixteenth's
resolution, so the downbeat never moves and a weak sixteenth moves
furthest -- up to a 32nd note at 1.0, so the feel scales with the
tempo. Like swing it is heard only (`:micro`), and lengths stay as
written: a laid-back note ends later with its start. The metric weights
moved to `musics.common.music-elements/metric-weights` (memoized),
shared with the accent bridges.

## 2026-10-18 — an instrument by its General MIDI name

`!i:seashore` parsed, kept the name as a keyword, and failed only when
played. A name for `!i:` or `\i:` is now its General MIDI program
(`musics.common.music-data/program-of`, the `gm-sound-set` table),
written camelCase where the table has a hyphen (`birdTweet`,
`electricPiano1`), since a name in musics text can't hold one; a name
the table doesn't have is refused while parsing.

## 2026-10-18 — instrument is a half product

The instrument type was there (`+instrument`, a note's `\i:`, mu's
`instruments` reader) and so were the instruments (`musics.common.
music-data/gm-sound-set`), but no source delivered one. Instrument is
now a half product beside pitch, duration, volume and articulation:
`numbers->instruments` and `points->instruments` place a number in its
range on a `:palette` (programs or General MIDI names; empty is all
128, in General MIDI's order, so families sit together), and every
number or point source is also `instrument/walk`, `instrument/lorenz`,
... (`@instrument-palette:(40 73 seashore)`). The bridges give
programs, never names, so what `+instrument` and `\i:` take needs no
second spelling.

## 2026-10-18 — streams back onto a line; short names; a shared seed

mu could make volume, articulation and instrument streams (the plural
readers, `volume/euclid`, `instrument/walk`) but not put them on a
line. `with-volumes`, `with-articulations` and `with-instruments` do,
a value per note in written order, the line keeping its form; a rest
takes none, as a generated stream has none for it (so `x dup volumes
with-volumes` is `x` only when `x` has no rests -- the readers keep a
rest's nil, which `zip` needs). Articulations and instrument names are
keywords in data (`'[:accent :staccato]`, `'[40 :Sea 73]`); a keyword
may stand beside numbers, since it is never taken for one, and prints
as itself so a stream reads back. Bare names stay out of data: `e`
would be a pitch or a name.

An instrument's short name (`Sea`, `EP1`) is written as
`gm-sound-set` writes it, capitalized, because several match a drum's
short name ignoring case (`Vib` the vibraphone, `vib` the vibraslap,
which drums already read).

Two half products of one random source read one run when they share a
seed, `@seed:7` in their settings -- chosen over a name (`:as`, as trees
have) because mu runs each word on its own and a seed says exactly what
is shared. `markov-gen`'s `:seed` param, its opening notes, became
`:opening` so `@seed` means one thing.

## 2026-10-18 — instruments and drums, two worlds

In General MIDI an instrument is a program on a melodic channel whose
notes are pitches; a drum is a key on channel 10, the key choosing the
sound. mu's `instruments` read a drum's key with the programs and
`+instrument` turned a note into a drum given a drum's name, so one
number meant a program on one note and a drum on the next. They are
kept apart now: `instrument`/`instruments`/`with-instruments` and
`+instrument` are programs only (a drum has none, and is refused);
`drum`/`drums`/`with-drums` are a drum's key; `as-drums` and the tree
algo `+drum` cross on purpose, a note made a drum keeping its length,
volume and accent. Drums keep their accents (an articulation is a
drum's weight). The one place the worlds meet is the drum kit, the drum
channel's program: `!kit:` (by name, `drum-kits`, or number), which the
engine and `render` send on channel 10 when it changes. Short
instrument names are read in any case: they only ever meet instrument
names, so `vib` is the vibraphone, and as a drum the vibraslap.

## 2026-10-19 — named music is a voice

The engine could replace one voice (`play-change`), but mu dropped the
ids `play` returned and had only words for everything: `>` replaced
all, `>>` waited for the end of all, `stop` stopped all. A voice is now
named by the music's own name -- `[bass: c d e]` plays as `:bass` --
rather than by a word or a setting, since the name is already written
and a keyword addresses it (`:bass stop`). Named music replaces only
its voice and follows the play words' timing (`>` now, `>>` at its own
boundary: each voice keeps the ids that end its pass; a bar line is
the next of any voice, as marks aren't per voice); a name is one voice,
so `>+` on it is `>`. A loop or repeat plays as the line it repeats.
Unnamed music keeps its meaning (`>` stops all, `>+` joins under
`:TAA` …). `hush` and `solo` silence in the engine at the note-on, so
a hushed voice keeps its place and comes back in time. `play-change`,
`play-at!` and `stop-voice!` share one `replace-voice!` under the lock.
Short forms: `<<` for `voices`, `<` for `playing` (the mirror of `>`;
on numbers it still points to `lt`). `..` stays the range: stopping a
voice with it was considered and dropped, one sign two meanings.

## 2026-10-19 — voices by register: soprano, alto, tenor, bass

Engine ids (`:TAA` …) follow the order voices start, not their pitch.
The voice types are offered as roles beside the ids: ranked by the mean
pitch of what each voice plays, highest soprano, lowest bass, next
highest alto, next lowest tenor -- chosen over fixed choir ranges, which
could leave no soprano or two altos, while a rank always finds one. The
roles are words (`soprano <`), not keywords, so `:bass` is only ever a
name and `bass` only ever the role. Ids aren't renamed as the ranking
changes: a role is read each time it is used. To alter a voice
without its name, a play word takes a voice's id on top as the voice to
play as (`soprano < 12 + soprano >>`). An index addresses a voice the
same way, 1 the lowest with pitch up to n, 0 the one without (drums:
they have no place in a pitch order, and 0 keeps them out of the
count); several drum voices make 0 ambiguous, refused. So a number on
`<` is an index now; comparing still points to `lt` for a fraction.

## 2026-10-19 — track ids :TA .. :TZ

A voice's engine id was T and two letters (`:TAA` .. `:TZZ`, 676), more
than a session plays and longer to type at mu's prompt (`:TAA <`). They
are T and one letter now, `:TA` .. `:TZ`; past 26 -- a parallel of more
than 26 parts -- they go on with two letters, so nothing runs out.

## 2026-10-19 — voices by index; the roles removed

The register roles (`soprano`, `alto`, `tenor`, `bass`) were built and
taken out the same day: an index by mean pitch says the same more
simply and goes past four voices (`1` the lowest with pitch .. `n`).
Drum voices have no pitch to rank, so they count from `0` down, ordered
by their lowest drum key (a plain `x` plays 35): `0` the kick, `-1` the
hi-hat -- rather than one `0` refusing when several drum voices play.

## 2026-10-19 — Gervill is the default synthesizer

`(connect)` -- what mu does when it plays with nothing connected --
opened Fluidsynth, which needs qsynth, a virtual MIDI port and an ALSA
connection set up first. Gervill, the JVM's own synthesizer, needs
nothing, so it is the default now; `(connect :fluidsynth)` (mu:
`fluidsynth`) picks the external one.

## 2026-10-19 — the key is K

The key had two entries in the context-key registry: `:key`, the Key
playback reads (alias `k`, though only the literal `!key:` reached the
rule that makes a Key), and `:Key`, a tonic name as text (alias `K`)
nothing read -- so `!K:D.major` and `!k:D.major` were silently
ignored. The significant keys are capitals, `Tempo` `T`, `Key` `K` and
`Meter` `M`: the key's context name is now `:Key`, with `K`, `key` and
`k` its names, all read by `KeyAssignment` (which writes back the name
as written); the text entry is gone. Contexts saved by `write`/
`persist-session` before hold the key under `"key"` and lose it on load.

## 2026-10-19 — a meter as the factors of its pulses

A meter can be written as the factors indispensability takes: `!M:223`
is 2 x 2 x 3 pulses (12/8), `!M:232` the same bar grouped otherwise,
which weighs its pulses differently (the accents and the groove read
it). A pulse is an eighth unless `/n` says (`!M:2232/16`, `!M:22/4`) --
one rule, written as a meter's denominator, chosen over reading it off
the last digit (compound when it is 3). Two or more digits, each 2, 3,
5 or 7, are factors; a single digit means the same either way (`3/4` is
three quarters), and an ordinary meter with another digit (`12/8`,
`9/8`) reads as before. A real 22/4 or 35/16 can't be written with
digits then -- the quoted `"N/D(…)"` form still can.

## 2026-10-19 — indispensability for an additive meter

Barlow's indispensability is defined for a meter whose pulses are the
product of factors. An additive meter's groups (`7/8(2+2+3)`) were
handed to it as if they were factors, giving ranks for 12 pulses
(`meter-indispensability`); the metric weights the accents and groove
read fell back to a flat 7, ignoring the grouping. Now an additive
meter -- groups that sum to the numerator but whose product doesn't,
so `4/4(2+2)`, both, stays factors -- ranks its groups' starts above
every other pulse, the starts among themselves as a group of k pulses
is ranked (three groups: Barlow's table for 3), the rest by their place
in their own group, ties to the stronger group. `additive?` asks that
now, not merely whether a meter has groups, since a factor meter
(`!M:223`) has them too.

## 2026-10-19 — accents as a setting

Metric accents could be heard only through an algo word (`volume/euclid
with-volumes`), with its settings. `!accent:metric` weighs every note as
heard, like swing and groove: its velocity scaled by its weight in the
bar (the same metric weights the groove reads, so a factor or additive
meter is heard), `!accent:agogic` by its length; `!accentDepth:` how
much, the weakest note losing and the strongest gaining up to half its
velocity at 1. Multiplying the velocity, rather than replacing it with
a volume, keeps a note's own dynamic and accent: they are heard, with
the meter's accent over them. Drums too.

## 2026-10-19 — metric accents by level

`!accent:metric` first weighed a note by Barlow's indispensability,
which gives every pulse its own rank: a smooth slope, in which the
starts of `232`'s pairs overlapped its strongest off-beats, so the
grouping was hard to hear. It weighs by level in the meter's grid now
(`metric-levels`): the downbeat, then each division, every pulse of one
level alike, each level a clear step -- an additive meter's group starts
one level, their insides below. Barlow's ranking stays as
`!accent:barlow`, for its finer differences, and is still what the
groove and the algos' probabilities read.
At depth 1 the weakest note lost half its velocity and the strongest
gained half: too pronounced. Depth 1 is a quarter each way now, the
default 0.5 an eighth.

## 2026-10-19 — volumes, articulations, instruments, drums leave rests out

`x dup volumes with-volumes` gave the notes the wrong values when `x`
had rests: the reader gave a rest nil, `with-volumes` takes a value per
note, so every value after a rest moved one note on. The readers of
what only a note carries (`volumes`, `articulations`, `instruments`,
`drums`) now leave rests out, a value per note, matching the `with-*`
words and the algo streams (`volume/euclid` has no value for a rest
either). The other way -- `with-*` taking a rest's value and dropping
it -- would have made a generated stream lose one at every rest.
`pitches` and `durations` keep a rest's value, since `zip` rebuilds the
rests from them.

## 2026-10-19 — dotted tempo marks; `meter` for Meter

A tempo's beat is written as a note is (`!T:4.=80`, `!T:2.=60`), dots
on the value as LilyPond's `\tempo 4. = 80` has them; the fraction
(`3/8=80`) stays for any other beat. `!meter:` is an alias of `:Meter`,
beside `!M:`, as `!key:` is of `:Key` (`!tempo:` already was of `:Tempo`).

## 2026-10-20 — mu review fixes

A review of `src/musics/mu/` found: a repeat or loop had no mean pitch
(`d/mean-pitch` reads a container's baked sums, and an iterator's
source is an id), so a playing loop ranked among the drums -- mu now
walks a value's leaves itself (`material/leaves`, also what `[M]`/`[I]`
and the drum ranking read, instead of rebuilding the value through
`map-leaves`); `reachable` overflowed past a few thousand parts
(nested `concat`); `>>` with only voices mu didn't start waited for a
`|` that might never come, and now plays at once; `each`/`reduce`
refuse an endless stream; a word calling itself without end is an
error, not the end of mu; `:motif >` says to fetch with `R@`; the
aliases (`>`, `..`, `[+]`, the twins) look their word up when they run,
so a redefinition reaches them; `defaults` writes `!M:`.

## 2026-10-20 — moving music moves its key

mu's values pass through printing and reading, and the text has no way
to say "written in C, moved up a semitone": `[c d e f] 1 +` was
`[C#4 D#4 F4 F#4]` read as written in C, so under another playing key
the F (e moved) was re-keyed onto F# beside the real F#. `+`, `-` and
`transpose` now write the moved key at the start of the line (its own
`!K:` moved, else the key its context gives; a `{ }`'s, a repeat's
body), and every `!K:` inside moves too, so the notes are degrees of
their own key wherever they play -- the line's own key wins over a
`with` key, as any line's does. Whole octaves leave the key alone.
The alternative, printing a moved run as `transpose n ( … )` to keep
the text's `:key-shift`, would show the command instead of the notes.
Changing a value's leaves (`map-leaves`) now changes its nodes and
reads them back, so instructions inside a line (`[c !f d] 1 +`) and a
`shuffle`/`rotate` mark survive; it rebuilt from the elements and the
leading instructions before, dropping the rest.

## 2026-10-20 — `( … )`, a group

`( … )` runs what is inside and gathers what it leaves into one line,
`| … seq` in brackets: so a word after it reaches all of it --
`( [c d] 2 times [e] [f] volta ) 1 +` moves a repeat and its endings
under one key, where on the bare repeat only the body's line could
carry it. It mirrors the text's `( )`, which holds what a command
changes now (`transpose 1 ( … )`). A quotation, `'( … )`, stays code
held: making every word that takes music run one was the other way,
heavier for the same result. Bare parentheses meant nothing in mu
before; a definition's stack effect has its `--`.

## 2026-10-20 — flat keys spell with flats

A note outside the key that wasn't written that way (moved, inverted,
generated) was spelled with a sharp unless the note had been written
with flats: `[c e g] [I] 5 +` printed `C#4` in F major. A key that
writes flats (one of its letters flatted: F major, D minor) now spells
such notes as flats too (`D&4`); a note as written keeps its spelling.

## 2026-10-20 — a pushed groove is capped live

`!groove:-1` moves the weakest notes up to a 32nd early; at slow
tempos that is more than the engine's 100 ms lookahead (150 ms at
`!T:50`), so live those notes come 100 ms early, as any negative
`:micro` does, and `render` plays them exactly. Reading each stream
further ahead by the largest push was the fix considered; left, since
it delays every live change for an effect heard only in slow, strongly
pushed music.

## 2026-10-20 — a sound output that doesn't open is an error

Gervill's open waits in ALSA until the default output takes sound; a
Bluetooth speaker asleep kept it waiting without end, mu's prompt with
it. The open runs on its own thread and gives up after 5 s with an
error naming the likely cause; if it opens later after all, the synth
is closed again. The thread itself can't be stopped (a native call),
so it is left to end or not.

## 2026-10-20 — a voice alone plays its own music again

`1 >`, `:bass >>`: a voice's index or id with nothing under it starts
that voice's music again from its start, under its own context -- the
short form of `1 < 1 >`. Only with nothing under it: mu's stack lasts
the session, so with music under the voice that music is what plays,
as before. A name that plays nothing keeps its hint to fetch what is
stored (`:motif R@ >`).

## 2026-10-20 — chord symbols outside chordmode

`c4:7` was a tremolo of 7 until now, which is why chord symbols lived
only in `chordmode ( )`. A tremolo's subdivision is now 8, 16, 32, 64
or 128 (LilyPond's own), every tremolo in the tests and corpus already
one of them; no quality is, so a note with a `:` quality is a chord
anywhere, and the corpus parses as before. Outside chordmode the
quality is required, since a bare root there is a note. The shorthand
gives `M` the major triad -- the usual chord-symbol reading, and the
triad's missing word -- where LilyPond's `maj` alone is maj7; `M7` is
maj7.

## 2026-10-20 — progressions and the walking bass write text

`musics.algo.harmonic` gives musics text, not leaves or a tree algo:
a progression and its bass are parts to parse, name, read and edit,
and the bass reads its chords back from the parsed part, so it walks
under whatever chords are written, chordmode, symbols or spelled out.
A walking bass in a repeat plays one line each pass; `:choruses`
walks a new one each time.

## 2026-10-20 — an absolute letter without an octave keeps the octave before it

`C5 D E` was C5 D4 E4: an uppercase letter without a digit meant octave
4. It now takes the octave number of the pitch before it, the way a
duration carries over, so absolute music, chords and chord symbols can
be written with the octave once. The octave number, not the nearest
pitch (that is what a lowercase letter does), so `C5 B` is B5 and the
writing stays absolute. Nothing in the tests or corpus relied on the old
octave 4 (corpus pitches compared before and after); the importers and
mu's printer always write the octave.

## 2026-10-21 — chordmode removed

With chord symbols written anywhere a note can be (`F3/1:7`), the
`chordmode ( … )` block only added LilyPond's bare-root default (a
colon-less entry a major triad), which `:M` spells; three ways to
write a chord became two, spelled out (`<c e g>`) and chord symbols.
`chordmode` is no longer a command or a reserved word. LilyPond's own
`\chordmode { }` is documented in `lilypond-chordmode-chords.md`.

## 2026-10-21 — mu's words are Clojure functions

A mu word was a stack function, and its Clojure version a wrapper that
ran it on a fresh stack. Now the function comes first: `musics.music`'s
public functions are the words, the arguments taken from the stack,
music first, the one value they return pushed (one value only: the few
words that left several were stack words anyway); a name ending in `!`
is done for its effect. `:mu` metadata names the signs and the tests of
optional arguments -- declared on the function, as algos declare
themselves with `:algo`, rather than inferred by a rule. Words that read
the stack's shape (gathering to a mark, a count the grammar pushes, any
number of quotations, `split-at`'s two values, the play words' optional
context, mark and voice) stay stack words. All five word namespaces
went this way (`musics.kernel`, `musics.tool`, `musics.music`,
`musics.play`, `musics.rate`). The algo words stay generated from the
registry (`musics.mu.algos`): the algos already are Clojure (the tree
constructors, `musics.algo.pitch` …), and a var per algo would only
repeat the registry. The cost is code: about +280 lines over the stack
words, a `defn` with its docstring per word where a `word!` line was;
the gain is one definition per word, readable, callable and testable
as a function, with the bridge's `mu/…` the function itself.


## 2026-10-22 — an algo's param is ?name:value

An algo's param in musics text was `@name:value`; it is `?name:value`
now, and the context stores it under `"?name"`. The prefix only has to
keep a param apart from `!`, the music's keys; `?` is free in musics
text and reads as asking the algo. `\` was considered and rejected: it
is already a variable (`\verse`) and, glued to a note, an override of a
music key (`c4\k:5` is that note's key), so `\k:5` would read as
either. A bare `k=5` (no prefix, its own sign) was the other candidate.
A session saved before this keeps its `"@name"` settings, which no
algo reads any more.


## 2026-10-23 — no Clojure REPL: mu and the GUI are the interfaces

The program is used through mu (`lein mu`) and the GUI (`gui`), not a
Clojure REPL. `musics.core` (the REPL API), `dev/user.clj` and the `mu/…`
bridge (`musics.mu.words`/`bridge`, mu's words as Clojure functions) are
gone; what mu and the GUI used from `musics.core` moved to the namespace
it wrapped: the session to `musics.registries`, the MIDI output
(`connect!`, `soundfont!`, `receiver`) to `musics.engine`, `ids`/`lookup`/
`children`/`usages` to `musics.repo`, `sq` to `musics.compose`, `ctx`/
`ctx-value` to `musics.domain.resolve`, `write`/`load` and the session
pair to `musics.persist`, `render` to `musics.midi.file`, the assist
printer to `musics.assist/explain`. What only the REPL reached got a mu
word instead of being lost: `load` reads `.ly`, `.abc` and `.gmn` too,
`render` writes a MIDI file. `build-tree`'s REPL mode went with the
REPL. Kept for now, to be decided: live trees (`t/live!`), the tree
composer and params windows and the GUI's Wall, which nothing in mu or
the GUI starts; the GUI windows that do what mu does (Play Builder,
Transform, Persistence, Assist); the namespaces no entry point reaches.
A headless nREPL stays as a development tool.

## 2026-10-23 — one language: a .mus file is mu input

`.mus` text and mu input were one grammar file with two start rules:
`Program` for a file, `MuInput` for the prompt. Now `MuInput` is the only
one; `musics.ebnf` defines the literals, `mu.ebnf` the top level.
`musics.mu.store/read!` runs a file's text (or the GUI editor's) as mu
input on a stack of its own and stores the music it leaves, in one
batch (`musics.mu.material/store-all!`, with the "redefining" warning
`parse` had). `Program`, `TopElement`, `VarDef`, `walker/walk`,
`grammar_parser.clj` and the session's variable map are gone.

Variables are mu's: `'motif [ … ] :=` binds, `\motif` reads -- one store,
so a file's variables are mu's after `load`. To make that work in a
file, an input's literals are read up to each `:=`, just before that part
runs (`musics.mu.eval/segments`), instead of all before the input runs:
`'m [c d] := [\m e]` now works in one input, at the prompt too. After a
`:=` the reading starts afresh, as a `VarDef`'s body did. Keeping
`name = [ … ]` as a second way to bind was the alternative, rejected for
having two. The corpus and the LilyPond importer write `:=`.

Three readings that differed now agree or are refused: `[R]` is mu's
retrograde (a bar's rest is `[R1]` or `[ R ]`); a text command at the top
level (`transpose c d ( … )`, `R ( … )`, `grace …`) is refused,
pointing at the line it belongs in or the postfix word, rather than
silently running as words on what is already on the stack (`TopCommand`);
and storing a line now keeps an inline `^{ }` override's context, which
`R!` used to drop.


## 2026-10-23 — live playback in mu: a play word takes a recipe

The Clojure REPL's live trees (`t/live!`, `setp!`, `retree!`, playing
music through an `:algo`) come back in mu without new play signs: a play
word (`>` `>>` `>+` `>>+`) takes an optional recipe, a quotation under the
voice and context. Each note the voice reaches is then the next note of
what the recipe gives now -- run on the music under it, or on nothing
when a mark `|` (or nothing) is under the recipe -- and `set`, `retree` or
a GUI slider runs it again, the voice going on at its position.
Considered and dropped on the way: a tree literal `t( … )` (a second
language inside mu, against its postfix reading), a type-chosen bridge
`=>` (mu's algo words already deliver half products, named by shelf), a
separate `live` word and play families `==>`/`~>` (one family with an
optional recipe covers generators and transforms alike). Repetition stays
in the music: a recipe ending in `[~]` is endless, once otherwise.
The recipe's settings are a tctx per live name; mu's algo words, run by
the recipe, read it first and fit it to their trees, so it knows every
param the recipe reads -- for `settings`, the checks and the sliders.


## 2026-10-24 — +volumes, not with-volumes

mu's words that put a stream onto a line, a value per note, are
`+volumes`, `+articulations`, `+instruments` and `+drums` (were
`with-volumes` …), the names the trees' blend steps already use
(`+volume`, `+articulation` …). A mu word name may now start with `+`
and a letter; `+` with a digit stays a number (`+5`). This is the first
step towards a `zip` that takes every half product at once.

## 2026-10-25 — zip takes every part of a note

mu's `zip` builds leaves from all their parts at once, in the order a
leaf holds them (duration, pitch or drum, articulation, dynamic,
ornament, tremolo, tie, then overrides by key), rather than adding
`with-*`-style words one per part. Above a `|` mark it takes them all,
as `seq` and `par` gather; without one the top two, so `x durations x
pitches zip` stays. A stream says what it is by the reader or algo word
that made it (`:mu/part` metadata), a `:name` before one says it
explicitly, and the rest are positional; tagging every stream by
content was rejected, since a volume and a pitch are both numbers.

Every part steps once per note, rests included: a rest's values are
used up and dropped. An earlier zip let a rest among the durations
take no pitch, which kept pitches in order but let the parts drift
apart once there were several; with one rule the n-th value of every
part belongs to the n-th note. `nil` is explicit "nothing here": a
rest as a pitch, the context's value as anything else. The durations
set the length and the other parts cycle (color and talea); durations
in a loop give a loop of the lcm. The same rule holds outside zip:
`volumes`, `articulations`, `instruments` and `drums` give a rest's
`nil`, as `pitches` does, and `+volumes` and the other writers use up
a value at a rest, so a stream read from a line goes back onto it in
step. A volume is 0..100 as written, any number in it, mapped to MIDI
when the note is resolved. The trees follow the same rule: their `zip` and blend steps
(`+volume`, `+articulation`, `+instrument`, `+drum`, `+override`) use a
rest's value unwritten, and `pulses->volumes`/`pulses->articulations`
give `nil` for the Rest `pulses->durations` makes of the 0s before the
first onset, so a rhythm's accents still land on its notes. A melody
under a rhythm that opens with a rest now starts on its second pitch.

A dynamic part is only taken where the text can write it -- the
articulation's own weight, or -20 alone (a ghost note) -- since the
leaf's `:dynamic` has no spelling of its own; a free weight would be
lost when the line is printed and read back.

## 2026-10-25 — require: Clojure words while mu runs

With no Clojure REPL, mu's `require` is how Clojure code becomes words
without a restart: `"ns" require` loads (and on a second call reloads)
a namespace from the classpath or a `.clj` file and registers its
public functions as `musics.mu.library` registers the built-in ones, in
a mu namespace named by the last segment or by a short alias written
after it (`'r`), Clojure's `:as`. The alias is an optional second
argument rather than a separate `require-as`, one word for both. A
file's namespace is removed before it is loaded again, so a function
taken out of the file goes too; a classpath namespace is reloaded with
`:reload`, as Clojure does, since other namespaces hold its vars. An
alias may not take over one of mu's own namespaces.

## 2026-10-25 — half-products, and no constructor namespaces

From an algo to its mu word is three steps, each with one job: a
source is written once with its `:algo` metadata (`euclid`);
`musics.algo.tree.half-products` derives each half product a bridge
makes of it (`:duration/euclid`, euclid then `pulses->durations`); and
`musics.mu.algos` makes the word under that same registry name
(`duration/euclid`). The namespace was called `half`, which read as
"half of something" without algo-space's vocabulary (raw material,
half products, products); it is `half-products` now.

`musics.algo.{pitch,duration,volume,articulation,instrument}` and their
`defhalf` macro went: they held the specialised algos as Clojure
constructors so `(duration/euclid)` could be typed at `lein repl`, and
with no Clojure REPL only a test and the cookbook script used them (the
test now builds nodes from the registry, the script makes its own
aliases). A specialised algo's `:full` is its key as a symbol,
`duration/euclid`.

Two further collapses were weighed and rejected. Deriving during
registration, folding half-products into the registry, would give the
registry two jobs and make derivation depend on load order (a source
can only be specialised once its bridges are registered, which is why
it runs as one pass after them). mu looking algos up in the registry
directly, instead of copying them into its word table, would give mu
two tables and a rule for the second in `words`, `see` and completion;
the short copy is the simpler of the two.

## 2026-10-27 — Combining algos: four joints, zip recursive, bundles as columns

A fresh look at combining algos named four joints, after the musical
analogy: a **chain** (words in a row, one material), **zip** (the parts
of a note into a line, step by step), **par** (lines side by side,
meeting only in time) and **seq** (lines one after another). At the
level of lines `par` and `seq` are `:PAR` and `:SEQ`; `par` stays the
name, mu's word already, rather than a new `merge` -- `blend` already
means what zip does and `fuse` suggests losing identity, while lines
in a `par` keep theirs.

zip is recursive: it takes parts or bundles and gives a bundle, a line
being the bundle that can sound. An unnamed line among its inputs is
written on, keeping its form, so `+volumes`, `+articulations`,
`+instruments` and `+drums` became `zip` (`x volume/walk zip`); a part
given replaces the line's own. An unnamed line used to give zip its
durations by rank; a line now gives that one part only when named
(`:duration x`), and onto a line every stream must name its part, so
an untagged number stream can't silently become durations.

Duration is the one obligatory part of something that sounds, and has
no default: a quarter by default would make time the one part that
appears unasked and hide a forgotten rhythm. Without durations and
pitches (or drums) zip gives a **bundle**, valid material refused only
where sound is needed (the play words, `render`, `par`, `seq`, `{n}`,
`[n]`). Its parts keep their own lengths: a bundle has nothing that
sets a length until durations join it, and then each part cycles on
its own, as loose parts do, so zipping a bundle later gives what
zipping its parts now gives -- cutting it to the shortest part would
throw material away and turn a color against a talea into one length.
Durations without pitches
give a bundle too, not rests: rests would drop every other part, and
a groove of durations and volumes would lose its volumes. A bundle is
written as **columns**, one stream per part, `'[:pitch '[60 62]
:volume '[90 70]]` -- data mu already reads and prints, the same shape
as zip's own input, each part keeping its own length until it is
pulled; rows would need a notation for a note without a duration. A
loop inside a bundle is written as a looped stream prints, `'[:pitch
'[60 62] [~]]` -- the grammar's `DataLoop`, a list followed by `[~]`
inside data -- and stored as `{:type :LOOP :items (60 62)}`, plain data
that survives `write`/`load`, rather than as metadata that would not.
An endless stream that isn't a loop has no text, so it is taken to the
longest finite part's length, and refused with nothing finite beside
it.

Processing stays pull-based dataflow on lazy seqs: the voice pulls, a
node computes when asked; a change is heard at the next note (one note
later at fast tempi, within the lookahead). Settings flow down as
context rather than a threaded map of algo keys and material. A change
to a live recipe reruns only what it reaches: each algo word keeps its
last result, by the word and how many times it ran before in the run,
and gives it again while its inputs (the same value, or one printing
the same) and its settings are as they were -- so a branch the change
doesn't reach keeps its random values, and a heavy one isn't computed
again on the sender thread. An endless result isn't kept, since the
cache would hold its head. Still to come: the trees' zip made recursive
(their blend steps folded in), a pass inserting bridges where types
differ, time alignment (a part sampled by beat), and the loop inside a
bundle.

## 2026-10-27 — The trees' zip joins any parts; the blend steps go

The trees' `zip` is a **join**: two children, each one part's stream,
leaves or a bundle, giving leaves (durations with pitches or drums, or
leaves with a part written on, replacing their own) or a bundle of the
parts. More children fold from the left, `(zip d p v)` being `(zip (zip
d p) v)`, so the tree stays binary underneath -- the type checker, the
core.logic typing and the composer see a join of two -- while it is
written, printed and shown in the composer as one, with a `+` for one
more child. A multimethod was considered and isn't the shape: nothing
dispatches on a value, the extra arity folds. `+volume`,
`+articulation`, `+instrument`, `+drum` and `+override` became `zip`,
one family of words.

A join's type follows its children, as `:same` follows the first: the
parts a child gives are its type, a bundle's type carries its parts
(`[:bundle :pitch :volume]`), so a missing or doubled part is refused
when the tree is built, not when it runs. A literal (`:any`) has no
type to say its part; it takes durations, then pitches, by its place
(as in mu), and `(as-part :articulation x)` names any other -- a node of
its own, since a keyword child already means a param read, and a part
name can't be a param (tctx values come at run time, the type is needed
when the tree is built). `+override`'s `:key` param became that name.
`as-part`, not `part`: `part` already picks one of a `:part`'s
streams. In the composer a join's holes are any part of a note,
durations then pitches first, so raw material still dims there.

## 2026-10-27 — Bridges inserted where a child doesn't fit

A child whose type doesn't fit its slot gets the smallest chain of
one-input bridges from its type to the slot's, found by `how` and
cached per registry state, before the type check: `(zip euclid scale)`
is built as `(zip (pulses->durations (euclid)) (scale))`. The bridge is
a real node, so the tree prints with it: what runs is what is shown,
and the printed tree reads back the same -- hiding it would make a
tree's text and its run differ. Only single-input chains count: a
chain that brought in a second source would add material nobody wrote.
In a join the bridge goes to the part neither child gives yet,
durations then pitches, the same place rule a literal follows. Where no
chain reaches (an `:index`), the build fails as before. The builder
offers an algo wherever it fits inside its bridges and places the chain
with it, so the composer stops dimming what a bridge can reach. mu's
algo words take half products already, so nothing there changes.

## 2026-10-28 — An algo's settings are @{ }, apart from the music's ^{ }

There are two kinds of context. A **ctx**, `^{ }`, holds the music's
`!` keys as timelines; a **tctx**, `@{ k:5 bass.k:3 }`, holds an algo's
params, one plain value each with its spec. They used to share one
container, told apart by a `?` prefix, so `^{ ?k:5 !mf }` and `[c ?k:5
d]` were both accepted -- the 2026-10-14 decision that an algo's
settings are "a scope like any other", settable in the music where it
plays. That mixing is reversed: looking at a context, you know at once
what it is for, and a `?k` written in a line can no longer reach an
algo somewhere else. `?name:value` is parsed only to be refused.

`@` comes back: `@k:5` was dropped on 2026-10-22 because a sign on every
key didn't look good, while one sign before a whole container, `@{ }`,
reads well. Inside it the names are bare.

An algo reads its settings and its defaults. From the music it reads
only what a param's spec names as a music key -- the bridges' `key` and
`meter` -- and only when it works in music; nothing an algo does
writes a context.

In a recipe, an `@{ }` is either the **head** -- the item the quotation
opens with, reaching every algo word in it, what `set`, `settings` and
the GUI work on -- or **local**, right before one word and used up by
it. Threading every `@{ }` down the recipe (each holding from where it
stands) was weighed: it reads in order, but what a word receives is
then the sum of everything above it, and `set` could no longer say
which `len` it changes. The head is the broadcast, a local one the
exception, so a word's settings are always its local `@{ }`, the live
voice's, the head, then the defaults. Recipes are trees already -- the
stack builds them -- so this covers trees written as recipes; the
composer's trees keep their tctx and naming (`bass.k`).

## 2026-10-28 — An algo's results as context: >ctx, points at @time, ./. as idem in data

zip lays values on notes, one per note; what changes over time --
volume, tempo, pan, key, anything a context holds -- is a context
instead, and an algo had no way to make one. `>ctx` turns a control, a
`:duration` column beside one or more context keys (and an optional
`:curve`), into a `^{ }`; the existing `with` lays it under music. No
separate timeline type or time-aligned joint: a context already is a
timeline, sampled at each note's onset, so the one missing piece was
the step from values to a context. It makes a ctx only; making an
`@{ }` from the stack belongs with modulating an algo's settings, still
to be discussed.

Time comes from durations as a column, so the durations can be
generated too, and a fixed step is a looping one (`'[1/1] [~]`). The
longest finite column sets the length, the shorter ones cycling --
unlike zip, where durations count notes and so set it: here they only
mark when values change, so none is lost by being longer. Steps first;
ramps by the `:curve` column, written with the ramp marks a context
already has.

A `^{ }` could hold no later point: everything in it was at its start,
so chained timed ramps overwrote one another. `@t` after an
instruction places its point, in whole notes as a timed ramp's duration
counts them (`@4`, `@3/8`). Spacers (`s1`, LilyPond's) were weighed:
they are relative and need a carry-over, where `@t` maps one to one onto
a context's points and reads alone. In a line `@t` counts from the
line's start, where `with` writes a context's instructions.

`./.` inside data is idem, the value before once more (`'[1/1 ./.
2/1]`), expanded when read; in a line it stays the bar simile. `>ctx`
is named as `>` reads, "to a context"; word names may now start with
`>` before a letter, the play words `>` `>>` `>+` `>>+` unchanged.

## 2026-10-29 — Recipes as a tree: @( ) @[ ] @{ } with @^{ } settings (written in RPN since, see below)

An algo tree is written like music: the music domain is a Composite (a
leaf is a part, a composite a part with parts, every part with a
context), and the algo tree follows it -- a param is a leaf, an algo a
composite, an input with inputs. The brackets are the music's with `@`,
each naming what it makes: `@( )` one algo (a process, as `( )` runs now
in mu), `@[ ]` a line (zip), `@{ }` a parallel (par), `@^{ }` the
settings (the music's `^{ }`); the settings moved from `@{ }` to `@^{ }`
for that. An `@( )` is written as a sequence is, a name and its parts:
an optional alias (the key prefix, as `[bass: …]` names a sequence), the
algo, then params and inputs in any order. `@{{ }}` for par and
`@<< >>` were weighed and dropped once the brackets were shifted so that
each makes its own kind.

A recipe is built in three phases, each a depth-first visit, as music is
read and played: collect every param into one flat tctx (no hierarchy),
associate the tree with it, run with each param resolved by name at the
moment of use, as a leaf samples its context. A flat tctx still aims a
setting at one node by naming: the alias's name, the algo's, the plain
one, the default. A param written in a node is a local override because
it is collected under its specific name, not by an extra ordering rule;
two un-aliased nodes of one algo writing one param would share that
name, so they are refused. Collecting keeps every name with its spec, so
the settings can all be shown and a typo is refused before running.

It reuses `musics.algo.tree` (its trees, tctx, naming and live playing)
rather than a second evaluator, and lives in `musics.recipe` beside the
RPN recipes `'( … )` for now. The result is lazy, so an endless recipe
plays note by note.

## 2026-10-29 — Tree recipes in RPN: @<< … >>, the bracket form dropped

The bracket recipes had the model right -- a Composite, three phases, a
flat tctx resolved by name -- but not the writing: brackets made the
tree a second, nested language beside mu's stack. A tree recipe is now
written concatenatively, as mu is, between `@<<` and a `>>` that stands
alone. Inside, the words build the tree on a stack of their own: an algo
takes its inputs from the top and pushes its node; `zip`/`par` join the
top two or all above a `|`; `dup` `swap` `over` `rot` arrange. Params and
an alias come *before* their algo, as everything in RPN precedes what
consumes it; the algo takes them off the top. The three phases are
unchanged.

The data is threaded by the stack, as the voice state threads the music
through `musics.events`: no music literal is written inside a recipe.
What the tree needs below its own stack is an input, taken from the
stack under the recipe when it runs (its count the recipe's arity), so
one recipe works on any music, and a generator simply takes nothing.
Bridges (`leaves->durations`, `leaves->pitches`) take such a line apart
into what a slot wants; the type searches leave those bridges out unless
they start from leaves, since zipping a part on and taking it off again
makes nothing. A `dup`'d node is one node, evaluated once per run, so
both uses read the same draws. Settings outside a recipe stay `@^{ }`;
one under a recipe is merged at use, as `set` is, so a recipe written
without values runs with whatever it is given.

`'( … )` stays the simple recipe: mu words run as written. Weighed and
dropped: a simple `@( )` form beside it, a quoted `@"…"`, and a `( )`
Forth mode.

## 2026-10-30 — Recipes are material: @( … ), stored as their text

A recipe kept for a piece belongs with the piece, so it is stored in the
repo, beside the parts, not in mu's own state as a word or a binding
(both still work, for a tool of one's own). Once it is material it is
spelled like material: `@( … )`, the algo twin of `'( )` as `@^{ }` is
of `^{ }`, with an id first naming it as a part names itself
(`@( riff: … )`). `@<< … >>` read as play words, its closer one more
`>>`; `@: … @;` read as a definition, which a recipe isn't. `@( )`
was the bracket recipes' spelling once; it means only this now.

It is stored as its text, a `:RECIPE` node rebuilt when read: the tree
holds algo constructors, which EDN can't carry, and the text holds
everything written inside -- head, a node's own params, aliases -- so
`write`/`load` keep a recipe with nothing of their own to add. The
settings given at use and what `set` gives a live voice are not the
recipe's: a voice's settings are a copy, so `set` acts during play only,
and keeping what was tuned means writing it into the text and storing
it again. Old values are not changed but replaced, as in Elixir's
rebinding: `R!` binds the id to a new recipe, and a voice playing the
one stored there follows it by id, from its next note, with the new
recipe's settings. Weighed and dropped: `set` reaching the stored
recipe, and a word writing a voice's settings back into it.

## 2026-10-30 — mu's words and bindings saved with the session, as mu text

A session file (`persist-session`, mu's `save-session`) holds mu's own
state beside the repo: the namespaces required and in use, the words of
`: … ;` and the bindings of `:=`, written as mu text, an input that
defines them again (`musics.mu.session`), restored after the repo so a
binding may name what is stored. Text rather than the evaluator's maps,
since printing is isomorphic to reading and the text can be read and
edited; the values would otherwise need a freezing of their own, as the
repo's do. A definition's literals are written as their values print,
since a duration or a relative pitch carried over from earlier in its
input would read otherwise alone. A binding is written only when its
value reads back as itself and holds no word's locals; the others are
named and left out. Restoring replaces mu's words and bindings, as it
replaces the repo; the stack is not kept, as Forth keeps none. Weighed
and dropped: a separate `.mus` file beside the session file, merging on
restore, and saving a performance mid-play (a voice's position is a
chain of continuations, which no file holds).

## 2026-10-30 — A session file keeps nothing of what plays

`persist-session` no longer saves each live voice's algo name, which
`restore-session` prepared again for the next play at that path. It was
half a performance: the name without what it held, and no voice
restarted. A session is what is stored plus mu's words and bindings; a
performance isn't a document, and with recipes stored by id a piece's
live parts are kept as what they are. `assign-algo!` stays, for
preparing a track by hand.

## 2026-10-30 — A voice keeps its MIDI channel through a change of program or pan

A channel's pan (CC 10) and program apply to the whole channel, so
voices share one only when they play the same `[program pan]`. But a
voice alone on its channel has no one to disturb: it now stays there
when its program or pan changes, the program change or CC sent before
its next note. A pan ramp is one channel and a CC per step, as MIDI pan
automation is, a note still sounding there following the pan; before,
each step claimed a new channel, which the file writer, never giving
one back, wrapped round after 15, panning other voices' notes. The pool
is one pure namespace, `musics.midi.channels`, used by the engine and
`render` alike, so the two can't go apart again. Drums stay unpanned:
channel 9 is the whole kit's.

## 2026-10-31 — Edit a line by index; settings stay with their notes; concat, not then

`,` (`edit`) puts the top of the stack back into the prompt as its printed
text, because mu is edited through the history and history holds what was
typed, not what is on the stack; printing is isomorphic to reading, so
the text reads back. It was first `.` without the drop, which `.s` and
`.` already cover.

A bare `!name` at mu's top level reads what a note plays with (its own
value, else the context's where it sits; a line's at its start). The
existing readers (`volume`, `instrument`) stay the note's own value:
`x volumes x zip` must give `x` again, and writing context values onto
every note would break that. The spelling is mu's alone (`LooseInstruction`
in `mu.ebnf` already parsed it, only to refuse it); `musics.ebnf` is not
touched, and inside a line `!volume` is still no instruction. Rejected: a
word per key (`played-volume`, …) and one word with the key as an
argument -- the context-key registry and `!` completion already name every
key. A drum's `!instrument` is its key of the kit (38 for `x8\38`), not
the kit's program, which is `!kit`.

Replacing a whole note is enough as a setter, so there is no per-part
setter: `!` put, `insert`, `_` delete and `[_]` cut (a range), `@` for
`nth` -- Forth's store and fetch for the elements of a line, as `R!`/`R@`
are for the repo. `put` keeps its value as one element and `splice`
spreads; an index may be a path (a data list) down through nested lines.
`[]`, the empty line, is read in mu only (`grammar.clj` turns it into the
Sequence with nothing in it): it is the start value of a joining and what
a one-note `delete` leaves, and it gives `cut` and `splice` a way to
replace a range by nothing; musics text still needs an element in its
`[ ]`. `[[]]` is the measures word, ahead of the literals as `[R]` is,
so `[ [] ]` has no spelling. `[] [~]` is refused (a loop of nothing would
spin the sender thread).

`then` is `concat`: "a then b" read as control flow, `append` says the
same as `concat` without Clojure's name, `join` and `chain` already mean
something else in mu (`>+` joins what plays, `chain` is an algo). It is
binary: `a b c 3 concat` is `a b concat c concat`, and a count or a `|`
mark would only shorten that. `flatten` (one level) is the inverse of
`line`. Nesting (`[2]`) stays the way to keep each line's settings
apart; `concat` is the text operation, so a line with no settings of its
own takes on those that came before it.

Reshaping by elements dropped every instruction in the middle of a line
(`[c d !mf e f] 0 g !` lost the `!mf`). The words now act on a line's
children (`musics.mu.material/items`, `reshape-keeping`): an instruction
stays in front of the element it was written before; with that element
gone it waits for the next that stays, and none follows, it is dropped;
with elements reordered it travels with its note; a one-for-one change
(`map`, `mute`) gives each place its settings; those before the first
element are the line's own and stay at its start (`with` writes them
there). The alternative, baking the effective settings into every note as
the retrograde does, would fill the text with `\vol:` and friends; the
retrograde keeps its way. (`splice` and `within` first brought the
elements of what they put in, not its settings; they now work on the
line's children as `put` and `cut` do, so a line put in brings its own:
those before the first element replaced stay in front of it, those
between the replaced ones wait after it for the next element to stay.)

## 2026-10-31 — Access by time: length, at, bar, bars

`length` (whole notes, as written -- a jump is not followed, `[!]` writes it
out first -- a `{ }` its longest part), `at` (the leaf sounding t, a
number or ratio, a float taken as the ratio it names) and `bar`/`bars`
(`measures` and `nth` in one). Bars are counted from 0 as `nth` and
`slice` count, not from 1 as a score numbers them: one rule for every
index; the engine's own bar signals are the voice's. `at` refuses a `{ }`
(which of its parts?) and asks for `nth` first. A bar carries every
setting written before it, since a bar cut out of its line would
otherwise play at the defaults (`!Meter:3/4` goes with its bar).

## 2026-10-31 — Arithmetic on a stream: sum mean max min sort intervals

They read a data list or a stream of numbers, which `pitches`,
`durations` and `volumes` give; a line itself is refused with a pointer
to those, one way in rather than a pitch reading of every line.
`max`/`min` keep the two-number meaning and take a stream when one is on
top (the arity with the optional second argument is the two-number one,
`:mu :optional {:b number?}`), so `3 5 max` and `'[3 5 1] max` are one
word. `mean` is exact (a ratio; `float` converts). No `reverse`: the
retrograde `[R]` is it for a stream.

## 2026-10-31 — Searching: find and index-of

`find` (the element) and `index-of` (its place, counted as `nth` counts,
bar lines included) take a quotation as `filter` does; `index-of` also a
value, compared as mu prints it (as `distinct`). Not found is `nil`, a
value mu already has (a rest's pitch), not an error and not -1. An
endless stream is refused like for `count` and `sort`, because a search
that finds nothing would never return and Ctrl+C reaches only the prompt;
`take-while` and `take` come first. `indexes` (every place) is left
until it is wanted.

## 2026-10-31 — Offsets between voices: delay and delays

A voice offset against the others is a rest in front of it, written by
`delay` (a line, one rational) and `delays` (a `{ }`: k times a step, or
a data list with one delay for each part). The singular and plural follow
`pitch`/`pitches`. A rest keeps the offset in the music, so `length`,
`bar`, `at`, `render` and the printers see it, where a time shift beside
the notes (`:micro` is seconds, not musical time) would be invisible to
all of them. One word for both with a number would be ambiguous (all parts
late is no offset between them), hence two. A shorter list than the
parts, or longer, is an error, not a cycle. `partial` (the pickup) was
not it: it moves where the first bar line falls, and the notes still
start at once. The same pass found that `length` and `at` ran forever on
a loop (`[c d] [~] length`); they now refuse it.

## 2026-10-31 — Repo housekeeping: forget and rename

`forget` is refused while another stored id refers to the name, and says
which, rather than deleting what would leave a reference to nothing;
`referrers` finds them wider than `usages` does (a repeat's body, an
override marker), and `usages` stays the direct children it was, which
`R!`'s "also affects" message depends on. `rename` rewrites every place
the name is held in one `swap!`, so no reader sees half of it: the
children (nested too), a marker's `:ref` and its `:raw` text, an inline
context's `^{ name: }`, a recipe's `@( name: ` text, since `R@` rebuilds
a recipe from it. Only those positions are rewritten, not every keyword
equal to the name: a part may be called `:type`. The new name must be a
valid id (`Name` in the grammar) and not stored; renaming over a stored
name would be `R!`'s silent replacement by another road. A voice keeps
its name and a live voice following a recipe its id: a performance isn't
a document.

## 2026-10-31 — Reading a line's context: the readers were enough

Item 6 of the access survey (tempo, meter, volume at a time of a line) is
`!Tempo`, `!Meter`, `!volume` after `@` or `at` -- no new words. What
the check turned up: an interpolated value came out a BigInt (`60N`),
now a plain number; a `Meter` printed as a record, now as it is written
(`3/4`; it reads back as a ratio, so a session skips a binding of one);
`ctx` takes a line that is not stored (its own settings, where they
begin); and a name that is both a key and a mark (`!swing`, and `!p` whose key
is panning) can't be read as `!name`, because the mark wins there as it
does in a line -- `:swing context-of` is the way. (`!shuffle`, `!straight`,
`!laidBack` and `!pushed` are marks only: they set the keys `swing` and
`groove`, which `!swing` and `!groove` would read.)

## 2026-10-31 — classes: the pitch classes of a line

A line's pitches reduced to their place above C, every class once and the
smallest first, as a data list. Not `degrees`, which is the key's scale
steps (numbers and a key give a line); not `semitones`, which also means
pitch numbers like 60 and the amount `up` moves by; not `steps`, which
the `degrees` doc and the rating word `step` already use. `classes` is the
pitch class of set theory. A sorted set, not the order of appearance,
because it is the input of the set-theory words (`prime-form`,
`interval-vector`), which read a set; the order of a tone row would be a
word of its own. Numbers, not note names, as every number word reads
them. Absolute, C = 0: reading a line in a key is the inverse of
`degrees`, not built.

## 2026-10-31 — profile: scores, not durations

How much each pitch class counts in a line, twelve numbers C first.
Scores from 0 to 1, the largest 1, as `normalize-weights` scales a weight
vector and for the same reason: two lines of any length can be compared,
and a key estimate multiplies it against a key's profile. Not durations:
the time is `length`, and a list of whole notes would be 0..1 only up to
one whole note. The time a class sounds is what is scored, a chord's time
shared among its pitches (the alternative, the full time for each, makes a
chord weigh three times a single note), rests and drums none. Exact
ratios, not floats: `'[1 0 0 0 1/3 0 0 1/3 0 0 0 0]` reads at a glance
where `0.3333333333333333` does not. That needed the data check to let a
whole number stand among ratios (`musics.input.reader.walker/
check-data-element-type!`: an int and a ratio make a list of ratios, as
`'[1 0 1/3]` is), without which a ratio list printed readably could not be
read back; an int with a float, or a pitch with a duration, is still
refused. It also lets `'[0 1/3] delays` be written without `0/1`.

## 2026-11-01 — Pitch-class sets are values: $[047] $(037) $<001110>

`classes`, `prime-form` and `interval-vector` give values of their own,
`musics.mu.value/PcSet` (a kind and the numbers), and each is written as
the books write it, with a `$` in front: `$[047]` the classes, `$(037)` a
prime form, `$<001110>` an interval vector. The `$` is what keeps them
clear of mu's own bracket forms: bare `[047]` is the word `[n]` (a line of
the top 47), `(037)` is a group and `<001110>` looks like a chord, while
`$` + `[`, `(` or `<` has no other reading (`$a` is a local, a segno is
inside a line). Ten and eleven are `T` and `E`, a number above 11 puts the
numbers apart; the Forte names (`3-11`) wait.

The set is not a data list with a kind key and not a symbol (a symbol is a
word's name to `execute` and `:=`): a record is read by one function,
`musics.mu.material/elements`, so everything that reads a list (the number
words, `@`, `find`, `eq`) reads a set with no change, and what changes the
numbers (`sort`, `take`, `intervals`) gives a plain list back, so a kind
lasts only while the numbers are as they were made. `eq` ignores the kind.
Reading is checked: classes sorted, once each, mod 12; a prime form must be
one (the message shows the real one); a vector has six counts. The
conversion to a plain list is `>list`, in the family of `>ctx`, not
`$list`, which would be read as the local `list`; `**` stays `spread`.
Printing is isomorphic to reading, so a session keeps them. `profile` stays
a plain list: it is scores, not a set.

## 2026-11-01 — key-of: Krumhansl and Kessler's profiles

A key is guessed from how long each pitch class sounds (the weights
`profile` is made from), by Krumhansl and Schmuckler's method: Pearson's
correlation with the probe-tone ratings of Krumhansl and Kessler (1982),
major and minor, rotated to each of the twelve tonics, and the best of the
24 wins. Rejected for now: Temperley's profiles, which fit some corpora
better, and a list of the best few with their scores; the answer is one
key, as `key` is, and a close second shows only by asking about a phrase
in another way. A set of classes counts each once, a list of numbers how
often; a weight vector with no emphasis (every class alike) has no
correlation and is refused, as is silence. Tonics are spelled `E&`, `A&`,
`B&`, `D&` for the major keys and `C#`, `G#`, `E&`, `B&` for the minor, the
usual spelling in each mode. Major and minor only: the modes of the 23
scales need a different method.

## 2026-11-01 — chord-name: the inverse of the chord symbol

A chord's classes are matched, for each possible root, against the quality
words the reader already has (`musics.common.music-data/chord-qualities`:
`M m d A 5 s2 s4 7 M7 m7 d7 6 m6` and the extended ones, plus `m7.5-` for
the half-diminished, which the reader writes as `m7` with the fifth
lowered), so a name always reads back as the same chord. A string is the
result because a chord symbol written on its own is not a value (it needs
a place in a line); `[C:M7]` is how it goes back into music. Ambiguity is
settled by the lowest note: when a quality fits with the lowest note as the
root it wins (`C:6`, not `A:m7/C`), because that is how the chord is heard;
a set has no lowest note and the simplest quality wins, then the lowest
root (`A:m7`). An inversion is the chord over its lowest note, with a slash.
Spelling follows the key words: flats for major and dominant roots,
sharps for minor and diminished, the commonest spelling of each. Only exact
fits are named; clusters and anything the table has no word for are
refused, and an altered chord beyond `m7.5-` is left for later.

## 2026-11-01 — pulses: a rhythm as a grid

A line's rhythm as the algos hold it, a list of 1 and 0 (an onset, a hold
or a rest), so a rhythm taken from music can go back into `pulses->durations`
and the pulse algos. The pulse is the largest note value every length is a
whole number of (their gcd, so the grid is exact and a triplet gets a
twelfth); a given pulse is a grid to quantise to, rounding as
`durations->pulses` does (each length at least one pulse), and so is the
way to read a loosely played line. A chord is one onset, a tie's second
note a hold, a rest all 0, a drum a note. Not a parallel (its parts have
no one rhythm), not data (it has no durations), not a loop. The list is
plain numbers: the onsets are `pulses sum`, the length in pulses
`pulses count`; no meter is involved, so a grid does not know its bars.

## 2026-11-01 — indexes: every place a search matches

`index-of` gave the first place and `find` the element; `indexes` gives all
the places, as a list (`'[0 2]`, empty `'[]` when none matches, not `nil`:
a list has no first), counted as `nth` counts and with a quotation or a
value as `index-of` takes. The first is `indexes 0 @`, and the places feed
`@`, `put` and `delete` (one at a time, since a delete moves the later
ones). An endless stream is refused as for the others.

## 2026-11-01 — A bare !name that is no mark is refused

`[!mff c d]` was read and printed back and did nothing, because a bare
`!name` is looked up in the table of dynamics, tempo words and feels
(`instruction-context`) and, found nowhere, simply appended with no effect;
a typo in a dynamic changed no volume and said nothing. It is now an error
at reading, naming the marks within two letters of it (`!mff`: `!ff` or
`!mf`), or, when the name is a context key, saying it needs a value there
(`!volume:value`). `!name:value` is untouched: any key, a custom one too,
which is how algo settings and extra keys travel. The corpus scores and
the whole suite read as before, so nothing relied on the silence. Top
level is not involved: a bare `!volume` there reads the key, and `!mff`
is refused as an instruction that needs a container.

## 2026-11-01 — setting and with replace the !name readers

The top level has no `!name` words. A bare `!volume` there had read the
setting a note plays with, and it clashed with the marks (`!swing` the mark
and the key, `!p` pianissimo and panning's alias) and put an instruction's
sign to a use it has nowhere else: `!` is an instruction, inside a line.
The reader is `setting` (a note or line, a key keyword: `x :volume
setting`), `context-of` its other name; the writer is `with` extended to a
key and its value (`x :volume 70 with`), since `with` already put a
context's settings in front of a line. A bare `!volume` at the top level
is the refusal it was before the readers, with the way in its message.
Rejected: plain words (`volume`, `instrument`, `articulation` and `key`
already read the note's own value, and their plurals zip back, so the
singular cannot change); a `setting/volume` namespace; `set`, which
changes a live voice's algo settings, a different kind of setting kept
apart on purpose; `settings`, which prints a voice's, one letter from
`setting`. `with` is told from its older forms by the stack, not by a test
on one argument: a word's `:mu` metadata may hold an `:arity` fn that picks
the arglist (`x D.major with` and `x :Key D.major with` end in the same
value). The value is written as `!name:value` reads it, a number only for a
number key (a name for `:instrument` and `:kit`).

## 2026-11-01 — A runnable jar and a launcher

`scripts/build.sh` writes the version into the jar (`musics/version.txt`,
read before git, since a jar runs where there is no repo) and runs `lein
uberjar`: `:main musics.mu` with `(:gen-class)`, `:aot [musics.mu]` in the
`:uberjar` profile only, so nothing about `lein mu`, `lein test` or the
nREPL changes. The compiled classes go to `target/uberjar-classes`: in
Leiningen's default `target/classes` they sit on every run's classpath
and a stale one can hide an edited source file. `bin/mu` is the
launcher: it finds `mu.jar` next to it or in `target/`, checks for Java
25 and starts it with the options of `:jvm-opts` (ZGC, compact object
headers); the two a jar's manifest can carry (`Add-Exports` for Gervill,
`Enable-Native-Access` for JavaFX) are in the manifest too, so `java -jar
target/mu.jar` also works, without ZGC. The JVM options are therefore in
two places, `project.clj` and `bin/mu`, with a comment in each.

Compiling found one real bug: `expose-ns` loaded the algo namespaces when
the macro expanded, which for a compiled namespace is at build time, so the
jar's `musics.algo.tree.lib` found them unloaded and their vars empty. The
macro now expands to a `require` too. Not done: a bundled runtime and
soundfont (`jpackage`, a licensed GM bank), other platforms, a config file.

## 2026-11-01 — The soundfont that comes with mu: FluidR3_GM

Gervill needs a General MIDI `.sf2` and the JDK ships none, so a download
that does not carry one is silent. The chosen bank is FluidR3_GM: MIT, a
known author (Frank Wen), distributed by Debian as free software, and
already the file mu looked for. MuseScore_General is MIT too but built on
it and larger (208 MB; its 36 MB `.sf3` cannot be loaded by Gervill);
GeneralUser GS is smaller (about 30 MB) and good, but its own license v2.0,
which says the bank may be used in software projects, also says its author
cannot be sure of every sample's origin, and it is no standard license;
TimGM6mb is GPL-2. `soundfonts/` holds the license text and a checksum,
and the `.sf2` is git-ignored: 148 MB in history would weigh on every clone,
so it belongs in a release download. mu searches that folder first
(`bin/mu` names it with `-Dmu.soundfonts`, or `soundfonts/` in the folder
mu runs from), each folder once.

## 2026-11-01 — CI on GitHub Actions

`.github/workflows/ci.yml`: on a push to `main` or `develop` and on every
pull request, `lein verify` (the lint, then the tests), and after it a job
that runs `scripts/build.sh`, starts the jar (`--version`, `--help` and a
short session that must print `$[047]`) and keeps `mu.jar` and `bin/mu` as
the run's artifact for 14 days. Java 25 from Temurin, Leiningen from its
own `stable` script (no third-party action to trust), the Maven repository
cached by `project.clj`'s hash. Two things in the checkout are for the
version, which counts commits (`musics.version`): the full history, and
local `main` and `develop` branches, made from `origin/` only when they do
not exist, so the branch being tested is never touched. The one test that renders audio through Gervill
(`gervill-renders-notes-and-drums`) skips itself without a soundfont, so
the test job installs the small `timgm6mb-soundfont` package for it. Not in CI yet: a
release on a tag (the jar, `bin/mu` and the soundfont), other platforms, and
a run that plays sound; the tests mock soundfonts and need no display or
audio device.

## 2026-11-01 — Tagged releases: v0.4.0-alpha.1

A release is an annotated tag `vX.Y.Z[-pre]` on `main` after CI is green
on it, and the jar built from the tagged commit carries the tag as its
version (`scripts/build.sh` reads `git describe --exact-match`); any other
commit keeps `0.3.<merges>.<commits>`, which counts work and is not a
release. The first tag is `-alpha.1`: the words are new and still changing,
sound needs a soundfont the jar does not carry, and only Linux with Gervill
has been tried. The tag message is the release notes: what works, what does
not, what is next.

## 2026-11-01 — A bare machine says what is missing

The clean-room test (a sandbox with no system soundfont, an empty home and no
audio device, running the release folder) found mu starting without one
error and playing into nothing: `gervill` said "Connected", `soundfonts` and
`list-soundfonts` printed nothing, `>` played silently. Now, without a
SoundFont, `gervill` (and the first `>`) prints where mu looked and where to
put one and that Gervill plays its thin built-in set meanwhile, and the two
listings say the same instead of nothing. An output Java does not know at
all, or that will not open, is an error that says so, not a Java stack
(`output-available?`, `open-error-message`). Not detectable: an audio device
that is not there while Java still lists a default one (the ALSA default
device accepts lines with no hardware behind it, as in the sandbox), so a
machine with no sound hardware can still be silent without a word. Java's
own first-run line, "Created user preferences directory", is turned down to
warnings (`musics.mu/quiet-java-logging!`).


## 2026-11-03 — + - * / work on everything; add sub mul div are gone

`3 5 +` was refused with a hint (`on numbers write add`) and `'[60 62] 12 +`
succeeded without changing anything (a data list counts as material, and a
number is no note). The audit (`doc/md/why/audits/mu-repl-audit.md`, H3/H4) read
both as one fault: the signs knew what was meant and did not do it. Now
`musics.arith` holds `+ - * /` as one multimethod over the kinds of the two
values: numbers (the exact result), a list or stream of numbers with a number
(each element, either side, lazy for an endless stream), two lists (in step,
as long as the shorter), music with a number (`up`, `down`, `stretch`,
`shrink`, which stay as music's own words), a key with a number. The named
`add sub mul div` are removed rather than kept as a second spelling: the
plain signs are what a person at the prompt tries first. Comparison keeps its
names (`lt gt le ge eq ne`), since `<` and `>` are the play words and cannot
be dispatched by type. Rejected: dispatching inside `up` and the others (they
would stop being music's); a Clojure `defmulti` var cannot be a word by
itself (`musics.mu.library` registers `fn?` vars), so each sign is a thin
`defn` over the multimethod. `up` and its three siblings now refuse numbers
and lists, pointing to the sign, where they used to do nothing.

## 2026-11-03 — up, down, stretch and shrink are gone too

With `+ - * /` working on music, the four named twins were a second spelling
of the same thing, the doublure that removing `add sub mul div` was meant to
end, kept only by the convention that every sign has a named twin. That
convention suits `[R]` and `[~]`, which are awkward to type or read; `+ - * /`
are plain. The four operations are private helpers of `musics.arith`; `up`
etc. are no words any more, and `x 7 up` is `x 7 +`. The tree algos named
`up` and `stretch>` (`musics.algo.tree.lib`) are a different thing and stay.

## 2026-11-03 — Forth comparisons, flags, and `.>` for play

A Forth programmer's first guesses failed in mu: `<` and `>` played, `<>` made
a chord, `=` and `<=` were "not a word" stubs, comparison went by `lt gt le ge
eq ne`, `true false and or xor` did not exist (two conditions could not be
joined) and `0 not` was `false`. The audit (`doc/md/why/audits/mu-repl-audit.md`,
H4 and the Forth list) asked for the Forth set, which needs `< > <>` free.

- **Comparison** is `= <> < > <= >=` (`musics.compare`); `lt gt le ge eq ne`
  are gone (one spelling, as `add sub mul div` went). `<` `>` `<=` `>=` take
  numbers, ratios and durations only; ordering notes by pitch is a guess, so
  it stays explicit (`'( pitch 65 < )`). `=` and `<>` take any two values, two
  numbers by value (`1 1.0 =` is true; a musician writes both), music by its
  notes as `eq` did. Broadcasting a comparison over a stream waits for a
  consumer of a stream of flags (a mask select).
- **Flags** are `true` and `false` only. `and or xor not if when` refuse any
  other value, naming it: in mu a note or a line is never a condition, and a
  silent `false` for `0 not` hides a mistake. Forth's 0-is-false was rejected
  for that reason.
- **Play** is `.>` `.>>` `.>+` `.>>+`, what a voice plays `.<`, the voice list
  `.<<`: today's family with a dot, the dot being Forth's output family (`.`
  prints, `.s` shows the stack) and `.>` playing the top and dropping it.
  Rejected: `:>` (reads as an id, `:bass :<`), `.$` (`$` already means sets,
  locals and the segno), `->` (Clojure's threading macros, and 1241 lines of
  the sources contain `->`). A lost dot is met with a hint: `[c d] >` says
  "to play, write .>", and `>>` `>+` `>>+` `<<` are words that only say what
  replaced them.
- **The chord sign** `<>` is gone (`chord` stays; the text `<c e g>` is
  untouched).
- **Stack words** `2dup 2drop -rot 1+ 1-` and `negate` (for `neg`) are Forth's
  names; `1+` and `1-` go through `+` and `-`, so they move a list of numbers
  or music by a semitone too.

## 2026-11-03 — help, and what mu says after an unknown word

`help` was an unknown word, and a misspelt word (`retrogrde`) or a word renamed
the day before (`add`) got `unknown word: x` and nothing else, while a misspelt
`!name` had always named the marks within two letters (audit M7).
`musics.mu.suggest` answers an unknown word with, in this order: the name it
used to have or another language has (`renamed`: `add` is `+`, `pop` is
`drop`, `quit` is `bye`), else the words a typo away (an edit distance of 1,
or 2 for names over three letters; a swap of two neighbours counts one; the
ones in use before those of a namespace not in use, which are written with
it), else where to look. Only words that start with a letter are suggested:
signs would match every short typo. `see` says the same for an unknown word.
`help` alone is a short way in, with a word it is `see`, with other text it
lists the words whose name or description mention it (an `apropos`, names
first, 20 at most): one word instead of a second one for searching, at the
cost of an argument whose kind decides what it does (a string or a quoted
name; nothing else on top is taken).

## 2026-11-03 — Fewer second spellings: ROT SFL TRP, [%], repeat, context-of

Three of the audit's doublure findings (M1 to M3), each a name that said a
thing a second time.

- **`ROT`, `SFL` and `TRP`** are gone altogether, as mu words and as the
  text's short commands (`[TRP 5 ( c d )]`, grammar included): `ROT` differed
  from the stack's `rot` only by case, and the short forms saved nothing the
  long names, which the printers always wrote, did not. A word typed that way
  says what to write. The text's `ALT` and `CHS` (alternate, choose) went the
  same way; the row-form letters `R` `I` `RI` `M` are a different matter, being
  the established notation (and `R` alone is a bar's rest).
- **`[%]` is `rotating`**, as `[?]` is `shuffling`, `[|]` `choosing` and `[\]`
  `alternating`: the signs of the family that acts as the music plays. The two
  words that act now, `rotate` and `shuffle`, have no sign. `rotating` of data
  or a stream rotates now (there is no playing), as `shuffling` does.
- **`repeat` is gone as a word**: it was `times` (`[*]`) under the text's name,
  a separate function listing the other two as its twins while they did not
  list it. `x 3 times` prints, as before, `repeat 3 [ … ]`; the text's
  `repeat n [ … ]` literal is untouched. **`context-of`** was a second name of
  `setting`. Both say `it is now written …` when typed.

## 2026-11-03 — Brackets are printed tight

`repeat 2 [a b c] volta [c b a]`, `[a b c]`, `{[a b] [c d]}`: mu's value printer
already wrote brackets with no space inside them; the other writers of musics
text did not (`repeat 2 [ x ] volta [ [ y ] ]`). `display`, `prog/->mus`,
`walking-bass`, the counterpoint and notes writers and the MIDI recorder now
write the same tight form, so a text printed anywhere reads like one printed
by `show`, and stays valid if a space after `[` ever becomes significant (a
`[` followed by a space as a stack word). The LilyPond, GUIDO and ABC
importers are left as they were: their pretty printer
(`lilypond-import/pretty-print-mus`) lays a piece out over many lines with
each bracket on a line of its own, which is a layout, not a printing
convention; they would need to change with the grammar if that rule comes.
`^{ … }` contexts keep their spaces.

## 2026-11-03 — One variadic gather: the group; `seq` is gone, `par` takes a line

Building a line from a number of values had three spellings (`[n]`, `| … seq`,
`( … )`) and a parallel two (`{n}`, `| … par`) (audit M4). A line is now
counted (`[n]`) or gathered by the group (`( … )`, which also makes a data
list of numbers); a parallel is counted (`{n}`) or the group's line of parts
turned into one: `( [c d] [e f] ) par`. `seq` and the `| … par` form are gone;
`par` takes a line (`par: takes a line of parts` otherwise). The group also
takes a bar line or jump mark among the elements, as `seq` did.

`zip` and `>ctx` keep reading a `|` mark. They were to take a group's list
(`( d p :volume v ) zip`), but a group builds its data list by printing its
values and reading the text back, so it cannot hold an endless stream
(`volume/walk`, `1 '( 1 + ) iterate`: "can't build a value from … 16 …]]") and
it mangles a loop (`[c8 d e] [~] durations` becomes a stray `[~]` element),
nor a line next to the streams that are written on it. Those are ordinary
`zip` inputs, so the mark stays for the two words that take a variable number
of live, named parts; `|` is also still the bar strength of `.>>` and the
"no music" of a live recipe. Rejected for now: a group that keeps its values
as they are instead of as text (a bigger change to what a data list is).

## 2026-11-03 — `line`, `together` and `beside` are gone

The named twins of `[n]`, `{n}` and `{+}` were a second spelling of three
signs that are plain to type; `x 2 line` and `[c d] [e f] 2 line` were the same
as `[2]`, and `line` without its count ended in a Java `ClassCastException`.
Typed, each says `it is now written …`. (A twin stays where its sign is awkward
to write or to say: `[R]` `retrograde`, `[~]` `cycle`.) `{+}` is now defined
in `musics.mu.tools` beside the other stack-shape signs, and refuses what is
not music with a message.

## 2026-11-03 — A group keeps its streams; zip and >ctx take one

The entry above left `zip` and `>ctx` on the `|` mark because a group wrote its
values to text and read them back. A group of plain values now makes a list of
the values themselves when one of them is a stream (`(apply list xs)`, so an
endless stream, a loop and the part a stream knows keep their metadata), and
the text-backed data list as before when none is (so `( 60 12 + 62 )` is still
storable). Either is marked as a group's, and `zip` and `>ctx` take such a
list as their parts: `( d p :volume v ) zip`, `( :duration d :volume v ) >ctx`.
The `| … zip` form is kept beside it for now. `chord` takes the notes above a
`|` mark, else the whole stack, instead of the leaves on top.

## 2026-11-03 — The mark for the variadic words; the group for what it alone does

The group that kept its streams (`( d p :volume v ) zip`, the entry above) and
`par` taking a gathered line were two more ways to do what `| … zip` and
`| … par` already did, and the code to carry them (a marked live list, a
second path in `zip` and `>ctx`, a check in `par`) bought nothing the mark
lacks. Both are out again: **the words that take as many values as you like
gather what lies above a `|` mark** (`zip`, `>ctx`, `par`, `chord`), one
spelling for all of them. `( … )` stays for what the mark cannot do: run a
sub-computation on a stack of its own and gather by its first value into a
line or a list of numbers. `seq` stays gone, a group being the line.

## 2026-11-03 — One rule for every word that takes as many values as you like

`zip` took the top two without a mark, `par` and `>ctx` refused to run without
one, `chord` and the bare `()` took the whole stack. Now they all gather what
lies above the nearest `|` mark, or the whole stack when there is none
(`musics.mu.eval/to-mark`, one function). `durations pitches zip` still works
on a stack that holds just those two; with something else below, a `|` marks
where the parts start. `zip` of fewer than two values is refused (a lone
bundle is allowed); `par` and `>ctx` of nothing say there is nothing to gather.

## 2026-11-03 — head is the first element; the rating words wait for "rate" use; optional arguments stay

Three closing choices from the REPL audit (M6, M10, M11).

- **`head` is Haskell's**: `x head` is the first element, `x n head` the first n
  elements; `first` is gone (`unknown word: first -- it is now written head`).
  `tail` is all after the first n, 1 without a count; `last` stays; `count` is
  the number of elements and `length` the duration in whole notes, as before.
  The result of `head` depends on its arity (an element, then a list), which
  was weighed and accepted against a second word.
- **Optional arguments chosen by the top value's type stay** (M10): `see` shows
  the optional argument in brackets, and the words where a stray number could
  pick a voice (`stop`, the play words) already require a keyword or an
  integer that names a voice.
- **`rate` is not in use at the start** (M11): `next`, `prev`, `step`, `gap`,
  `again` and `ask` are names a user wants for their own words, and a
  definition of one silently replaced the rating word. `"rate" use` (or
  `rate/like`) brings them; Alt+j, k, l, J, K, L call the functions directly
  and work either way.

## 2026-11-03 — A stack effect is Forth's comment, with `$` for the inputs that bind

Every input of `: name ( a b -- c ) … ;` used to be taken off the stack and
bound as a local, so the textbook `: sq ( n -- n' ) dup * ;` failed with
`dup: needs 1 item, has 0`, and the output side promised what nothing
checked. Now:

- an input is bound only when written with a `$` (`( $a $b -- c )`); a plain
  one stays on the stack, so Forth's own comment style works as it reads, and
  the two mix (`( $m n -- m' )`);
- the names after `--` are kept: the count must match what the body leaves
  (`musics.mu.eval/check-effect!`, at the call) and a name without a prime that
  is also an input must come back equal to it. Names ending in `...` are
  any number and skip both checks. Types in names (`n m l q t id flag`) and
  `x'` for a changed one are documentation, not checked: that would need a
  type system;
- mu's own words follow the same reading (`musics.mu.library/stack-effects`
  for the ones better named than their arglists say; the rest are generated:
  a changed first argument is primed, a transformer algo word primes its
  input's name). `library-test` ties the table to the functions' arities.

Rejected: Gforth's `{: a b :}` / `{ a b -- }` locals (ugly, and `{ }` is the
parallel bracket); making the comment pure documentation (it would lose the
locals, which `[$m $m r4 $m]` needs); `…` in comments (hard to type: `...` is
written, `…` still read).

## 2026-11-03 — A data list is a vector, not a material

`'[ ]` was a `Material` of kind `:DATA` while every other list a word handed
back (`pitches`, `map`, `take` on a stream, `range`, `cycle`) was a plain
sequence; a list nested in data was a plain list. Words had to know both
(`grouped` took data for music and failed on `'[1 2 3 4] 2 partition`,
`flatten` and `mute` silently did nothing on data). "Always a material" could
not be done: a material holds its children finite in a repo map, and the
streams are lazy or endless.

Now a data list is a vector of its values, its type (`:data-type`) on the
vector's metadata, nested lists vectors too. One conversion where text is
read (`musics.mu.material/as-value`, from `read-text` and the input's
literals) and one where the repo is read (`fetch`); the walker builds the
`:DATA` node as before, and `->material` builds it again when `R!` stores a
vector, spending an auto id (`read-material` with keep?). Words take any
sequential, give a vector back when they were given one (`reshape`,
`grouped`), and `mt/kind` of data is nil. `:SEQ`/`:PAR` stay nodes in the flat
repo: they carry ids, contexts and the addresses a voice's snapshot reads,
none of which survives on metadata, and the engine never sees data.

A vector was preferred over a seq for the canonical form: `count` and `nth`
are cheap, `conj` appends (on a list it would prepend, silently reversing a
result), and a stored vector is evidently finite. Lost metadata costs only the
type in a print (`'[60 62]` for `'[pitch C4 D4]`), never a sound.

## 2026-11-03 — Errors say what was wanted

- A word given a value that has no elements says what it takes: `sum: needs a
  line, a list or a stream, got 3`, with the way on for a number (`( 1 2 )`)
  and for a stored name (`:a R@`). It used to say `has no elements: 3`.
- Every error is named by its word, those of words written with `word!` too
  (`musics.mu.eval/named`, used by both kinds), so `reduce` no longer fails
  nameless.
- `times` and `[:]` of an empty line say so, instead of the rebuilt text that
  could not be read back; the generic rebuild failure names the text it could
  not read as one value.
- A data list refuses what it can't hold when a word rebuilds it (`'[1 2 3] 1 c
  !`: "a data list holds numbers, names and lists, not music"), as the reader
  already did when it was a material.
- A parse error shows the line with a caret and the literal symbols that could
  follow, no grammar regexes: `c/4` points at the `/`, `{c d}` at the space
  after `c`.

## 2026-11-03 — length counts, duration measures

`count` was the number of elements and `length` the time a line takes in whole
notes, the reverse of what the names say elsewhere (`'[1 2 3] length` was `0`,
a duration data doesn't have). Now `length` is how many elements (any line,
list or stream) and `duration` is how long: a note's own, a line's as
written, a `{ }`'s longest part, so `x duration` and `x durations sum` agree.
`count`, `size` and `len` answer `it is now written length`. A line typed as
`[c d e] length` now gives `3`, not `3/4`.

## 2026-11-03 — A key with a range holds a number in it; volume is a whole number

`:volume 700 with` and `!volume:700` were accepted and played, and a default
volume read back as `50.0` where one set was `70`. The registry already knows
each key's range and type (`musics.common.context-keys`, from
`music-data/quantities`); now `volume` is an `:int` 0..100 (the default 50, not
50.0), and the walker passes every number it stores (`!key:n`, `\key:n`, a ramp's
target) through `ck/conform`: a decimal of an `:int` key becomes the whole
number it is (70.0 is 70, an interpolated 72.5 is 73, `setting` reads it so),
and a number outside the range of a linear key is refused with the range
(`volume is 0..100, got 700`). A log-scale key's range (tempo, a swing unit
written 16 for a sixteenth) is only where its slider goes, so it is not
enforced; a custom key (`!bogus:70`) has none and stays legal.

## 2026-11-03 — head and tail take no count

`head` was the first element, or with a count the first n elements, and `tail`
all after the first n (1 without a count): one word with two result shapes (an
element, then a list), and `n head` was `n take` again. Now `head` is the first
element and `tail` all after it (`[H]`, `[T]` the same); `take` is the first n,
`take-last` the last n, `split-at` cuts at any n. Dropping the first n elements
has no word of its own. `drop-last` and `drop-while` keep their names beside the
stack word `drop`; `[/]` stays the twin of `parts` (n pieces), `partition` is
chunks of size n.

## 2026-11-04 — Bar lines and jump marks are in a line, not elements of it

A `|` is a `Bar` record of no duration among a line's children (the engine reads
it to signal `:mark` to the conductor), and mu counted it as an element:
`[c d | e f] length` was `5`, `2 @` was the bar, `[/]` and `partition` counted
it, and a dozen words (`filter`, `remove`, `map`, `spread` …) each special-cased
it. Anchoring it to the note after it, as an instruction is, was considered and
rejected: after a word selects, inserts, splits or reorders, a mark kept near
the wrong notes means nothing. Now `musics.mu.material/elements` and `items`
leave `marker?` things out, so every word counts notes only and a rebuilt line
has none (`from-items`); a word that only changes each note (`map-nodes`:
`+` `*` `with`) or wraps the whole line (`times`, `cycle`) keeps the line as
written. `retrograde` also drops them, and refuses jumps instead of dropping
them (it reads the node's own children). The special cases are gone.

## 2026-11-04 — A key orders anything

`<` `>` `<=` `>=` took numbers only, `=` any two values, and music had no order
at all (`sort` refused a line). An order of music depends on the question: a
line has a first note, a highest note, a duration and a length. So the question
is asked: a quotation on top is a key, read from each side
(`c d '( pitch ) <`, `[c d] [e f g] '( duration ) <`, `x y '( length ) >`),
the numbers it gives compared; `=` and `<>` take a key too, comparing whatever
it reads (`c C5 '( pitch 12 mod ) =`); `sort` takes it and orders any elements,
the first of equals first, a setting staying in front of its note. The key form
is the optional third argument (`:mu :optional {:q quotation?}`, as `with`
picks its shape), the two-value forms are as they were; without a key, music
is refused with the way to give one. Rejected: ordering notes by pitch and lines
by duration with no key (the right order is the question's, not the type's).

## 2026-11-04 — The play signs are arrows: ->, ->>, ->+, ->>+, <-, <<-

`.>` `.>>` `.>+` `.>>+` `.<` `.<<` borrowed the dot of Forth's print words (`.`
and `.s`), so one prefix meant print and play. The play family is now arrows:
`->` plays, `->>` at the next boundary, `->+` and `->>+` join, `<-` is what a
voice plays and `<<-` the voices; `-` and `>` alone stay subtract and
greater-than. The arrow is what the first `>` was, sending to the player,
without the clash with comparison; `<-` reads from a voice, and a doubled sign
widens it, as before. Every sign keeps its named twin (`play`, `play-next`,
`play+`, `play-next+`, `playing`, `voices`). `->` and `->>` are Clojure's
threading macros, which mu does not use. The dotted forms and the earliest
signs (`>>`, `>+`, `<<` …) are not words and answer with the arrow
(`.>: isn't a word; write ->`); `<` and `>` as comparisons say
`to play, write ->`.

## 2026-11-04 — R! refuses to redefine what other parts use; R!! does it and says so

Storing under an id that other stored parts use printed
`[musics] Redefining :a also affects [:b]` and went ahead: a warning in a style
no other word has, easy to miss at a prompt, and a change that reaches `:b`
by surprise. `R!` now refuses before anything is stored, in the error style
(`R!: :a is used by :b -- R!! stores it anyway, changing them too; or give it a
new id`); `R!!` (`overwrite`) stores and says which parts change with it
(`R!!: :a is used by :b, so storing it changes them too`). An id nothing else
uses is replaced silently, as before; parts stored in the same call count as
covered. Reading a file or the editor's text (`load`, `read!`) behaves as `R!!`,
labelled `load:`, since re-reading a file is how a piece is edited. The check
is `musics.mu.material/store-all!`'s, with the word's name and a refuse flag.

## 2026-11-04 — A successful input says ok

A successful input printed nothing and the prompt showed only the stack's
depth, so `[c d e]` left `mu<1>` and no sign that it had worked. The REPL loop
(`musics.mu/run-input`) now prints `ok` after an input that ran, after
whatever the input printed, as Forth does; an error still prints `error:` and
the reason, and nothing is added to the evaluator (`eval-input` stays silent, so
the GUI and the tests that read it are unchanged). Showing the top of the stack
instead was considered and left out: a value is read with `.` and the stack
with `.s`, and the prompt's depth says that something was pushed.

## 2026-11-04 — help and see read the word after them

`help dup` ran `help` (the general help) and then `dup`, which failed on an
empty stack; the working spellings were `'dup help` and `"dup" see`. In
postfix a word cannot see what follows it, but Forth's `see dup` works because
`see` reads the next token. `musics.mu.eval/run-items` now does that for `help`
and `see` only: when the next item in the same input is a plain word, it is
pushed as the quoted name and not run. A sign, a literal or the end of the
input is as before (`help` alone is the general help, `help 3` is the general
help and a 3). The rule holds inside quotations and definitions, since they run
through the same loop. Rejected: only improving the error (the Forth habit
would still fail), and a general "next word" form for other words.

## 2026-11-04 — about says what a name is and where it can appear

A guessed word (`tempo`, `louder`, `save`) failed with the nearest spelling, and
`help` explains only words. `about` (read like `help dup`: `about tempo`,
`'tempo about`, `"tempo" about`) answers in one sentence for each thing the
name is: a musical parameter (a context key, with its aliases: `tempo is a
musical parameter (Tempo|T) and can appear in ^{ }, { } and [ ]`), a mark, a
word of mu, an instrument, a drum, a kit, a scale, a chord quality, an
articulation, a rule of the grammar; `pitch`, `duration` and `articulation`
are properties of a note (a duration also of a line; not something written in a bracket), read by the words of the same name. Only that first sentence: the detail is two more
words, `settings tempo` (`30..300, default 100, Beats per minute. Written
!tempo:100, or set on a line with x :tempo 100 with`; with a voice on top,
`:riff settings` is still the live voice's) and `marks tempo` (the marks that
set it, by value, names only). Where it can appear is
read from the grammar, not written down: `musics.mu.about/homes` follows the
rules each bracket (`^{ }`, `{ }`, `[ ]`) allows directly, not entering another
bracket or a command's body, until it reaches the rule that stands for the
thing (`Assignment` for a parameter, `BangConst` for a mark, `Drum`,
`ChordSymbol`, `Leaf`), so a note is `[ ]` only while an instruction is all
three. A name that is nothing lists the parameters, marks and words that start
with it. An unknown word's error ends `about <name> looks for it`. A search
over words, settings, marks and grammar with examples (`howto`), a table of
guesses, and a core.logic planner were tried or weighed and set aside: the
question is "what is this and where does it go", and one sentence answers it.

## 2026-11-04 — tempo marks are camelCase keys, no hyphenated originals

`tempo-markings` kept four kebab-case keys (`:marcia-moderato` …, ported from
the Python data) that `!name` could not spell, with camelCase aliases added in
`instruction-context`; so `marks tempo` listed each mark twice. The keys are
camelCase now (`:marciaModerato`, `:andanteModerato`, `:allegroModerato`,
`:allegroVivace`) and the aliases are gone. Scale names (`harmonic-minor`) keep
their hyphen: `KeyValue` allows one, as in `!key:D.harmonic-minor`.

## 2026-11-04 — about, settings and marks after a probe

A bare letter after `about`, `help` or `see` (`about c`, `about e`) reads as a
note, so the word saw no name and printed its usage; the prefix reading now
takes a literal whose text is only letters as the name. `marks T` looked at
one of the two parameters called `T` (transposition, not Tempo); it now
gathers the marks of every parameter the name reaches. `settings Key` and
`settings Meter` printed the record (`#musics…Key{…}`); a key is written as
`C.major` and a meter as `4/4`. `marks` of a line says it takes a name. The
stack effect of `settings` shows both forms, `( voice -- ) or ( 'name -- )`.

## 2026-11-04 — raw algos as mu words (`raw/`)

The half-product words reach a raw source only through the ~4 bridges someone
derived for it, and 22 workshop algos (the layer makers, `markov-train`/`gen`,
`konnakol`, `swing`, `tilt`, `threshold` …) had no word at all. All 117
workshop algos (sources, transforms, bridges) are now words of `raw/`, made by
the same `algo-word` as the shelves; a stream carries its type (`:mu :part`).
Known cost, left for the next step: nothing checks a bridge against that type
(`raw/lorenz raw/numbers->pitches` is a `ClassCastException`) and a bridge's
input range defaults to 0..1, where the derived `pitch/lorenz` probes the
source. A type-directed `>pitches`-style converter (`lt/bridge`, the range read
from the stream) is the weighed answer; not built yet.

## 2026-11-04 — algo/ grouped by what it makes, functions named as their short names

`musics.algo.rhythmic.rhythm/euclidean-rhythm` said "rhythm" three times, and
the mu word was `euclid`. The directories mixed four criteria: what is made
(`rhythmic`, `melodic`), how (`random`, `random/lorenz`), tradition
(`rhythmic/world`) and theory (`metric`, `indispensability`). They are now by
what is made, the method being a file inside, and each algo's function is named
as its registry short name, so `:short` is dropped (77 functions; one exception:
`polymeter-layers`, since a plain `polymeter` function already exists).

- `numeric/` holds the number sources for any parameter: random draws, walks,
  Markov, the chaotic maps, the xorshift engine and the small maths. Random and
  chaotic are not separate -- both are number streams; seeded or deterministic is
  a property of the file, not a directory.
- `rhythmic/` is `pattern`, `sieve`, `meter`, `indispensability`, `process`,
  `nature`, `data`, `world`, `feel`, `drums`, `decompose`: number-theory and
  geometry grids, combinatorics, simulation, sonification, traditions and how
  a rhythm is played. `metric` and `indispensability` moved in; `random.clj`'s
  rhythm generators moved to `process`.
- `counterpoint/` beside `harmonic/`: `jeppesen` (species, core.logic) and
  `imitation`. The first was `logic/counterpoint`, the second `melodic/counterpoint`.
- `random.clj` was split along its own section banners into `numeric/random`
  (draws, distributions, picks), `walk`, `markov` and the shared param specs in
  `numeric/spec`; every caller kept its alias.
- A registry entry's `:category` is the namespace segment, so `random` is now
  `numeric`, `metric` and `indispensability` `rhythmic`, and the species
  counterpoint `counterpoint`. The registry itself (473 entries, shorts, shelves,
  types) is unchanged, so no mu word, recipe or session file changes.
- Kept in place, not moved: the tree machinery (`tree*`, `bridge`, `logic/tree`),
  the dead modules (`clam`, `farey`, `split`, `trig`), `common/`.

## 2026-11-04 — algo docstrings describe, history lives here

A docstring now says what a function does and how to call it; what it used to
do, the bug it once had and how it was found are here instead. What the old
docstrings recorded (dates 2026):

- `euclid` (09-14): a bucket-merging loop whose stopping test was true at once
  gave k ones then zeros for every input, and the test had baked that output in
  (`[1 1 1 0 0 0 0 0]` for `(euclid 3 8)`). Bjorklund's pairwise merging replaced
  it, checked on E(3,8) the tresillo, E(2,5) and E(5,8).
- `lsys-rhythm`, `cfrac` (09-03): the zero padding was put before the real
  values, so the final `take` returned zeros only.
- `glide` (09-03): the step multiplier was `inertia` itself, which inverted its
  meaning (0 stayed put, 1 snapped).
- `cyclic` (09-12): the exhaustion check read locals from before the reset, so
  the lookup at the boundary used the stale pool and returned nil; reset, lookup
  and increment are one `swap!` now.
- `direction-limit-constraint` (09-03): the loop ended at `(< i 0)` while its
  body read `(nth melody (dec i))`, an `IndexOutOfBoundsException`; it ends at
  `(< i 1)`.
- `markov-rhythm` (09-05): its own cumulative-sum loop did not normalise, so
  probabilities not summing to 1 could run off the list (a NullPointerException);
  it uses `numeric.random/markov`, which normalises and is seedable.
  `probability-criterion` was the last non-seedable draw in `gate`.
- `interval-transform`, `clamp-optional` (09-05): duplicated code found by the
  reuse audit (`zfilter`'s two interval functions; `walk` and `biased-walk`).
- `emi`: the Python reference loops a fixed count while inserts and deletes
  resize the list, an `IndexError` in about 27% of runs at similarity 0.3; this
  port checks the current length each step. `csp`: the reference's random
  initial pattern and `max-attempts` change nothing (the search overwrites every
  position), so both were left out.
- `weighted-shuffle`: sorting by an independent draw per element was tried first
  and is blind to the distribution (ranks of i.i.d. draws are uniform over
  permutations); live probe, average displacement over 20000 trials: uniform
  1.9456 vs `lo-emph` 1.9395 that way; with draw-from-remaining, uniform 1.9422
  equals Fisher-Yates 1.9449 and `lo-emph` gives 1.2626 on n=6.
- `logistic`: its default r = 3.0 is the first bifurcation (a slow two-value
  oscillation, about 0.649 and 0.684), not chaos; r = 3.8 and 3.9 were checked
  as aperiodic. `henon` at 1.4/0.3 stays within about [-1.28, 1.27] over 500
  steps; `lorenz` at the classic parameters with RK4 at dt 0.01 stays bounded.
- `squarr`/`sawr`/`trianglr`: `Math/sin` of exactly pi is a tiny positive and of
  2*pi a tiny negative number, so a square wave's value on an exact
  zero-crossing is noise; the composed arcsin(sin) triangle is off by about
  1e-15 between idxs a period apart.
- `from-key-spec "G.dorian"`: `music-elements/key` once added an extra
  transposition to every mode but major/ionian (`(key :D :dorian)` built E
  dorian); fixed there, and `melody`'s test checks it.
- `from-key`: `key`'s `:pitches` are not wrapped into 0-11 (an ascending run from
  a non-C tonic must keep ascending, A minor is `[9 11 12 14 …]`), so it wraps.
- `modulating`: a pivot note is never merged at the seam, so each segment adds
  exactly its length and the pivot is repeated once.
- `gate`: `last-sounding` (what the output last played, for `:hold`) is separate
  from `raw-prev` (the original sequence, for `select-fn`) on purpose, so a
  rejected note still counts as the previous one for the next note's test.
- `zip-parts` generalises `color-talea` but does not replace it: the
  `[pitch duration]` pair return shape is what `color-talea` commits to.
- `power` vs `tilt`: softmax never gives a probability of 0, a power law does
  (for the base-0 position); `power` needs no tie-break term because its
  exponent never goes below 1.

## 2026-11-04 — small algos: a parameter stays only if the algo needs it

The rule for the algo space: a parameter that is part of what an algo is stays;
one that does what another small function already does goes. First case,
rotation:

- `rotate` is a tree tool (`musics.algo.tree.lib`, `:steps`, plain name: it
  does not clash with `clojure.core`). `euclid` lost `:rotation` and takes `k`
  and `n`; it is also the only algo whose keyword tail mu's `require` could not
  call without writing the tail out, so `3 8 r/euclid` works now.
- `necklace` is gone: the index-th unique rotation, wrapping, is the same
  pattern as rotating by the index (a rotation by the number of unique rotations
  leaves a pattern as it is); checked on every pattern of 1-8 pulses, indexes
  0-19, and kept as a test. `duration/necklace` went with it; `duration/bracelet`
  is the lifted example in tests and docs (a bracelet's order differs from the
  necklace's, so its index 1 is not a plain rotation).
- Kept: `modular :offset` (the constant of `i*multiplier + offset`, not a
  cyclic shift of a finite window), `polygon :offset` (a continuous start
  angle), `bracelet :index` (rotations and reversals, a larger set than
  `rotate`), `necklaces :index` (picks among generated classes), `phases
  :total-phases` (how many layers), and `duet`: it builds a `:layer` from a
  pattern and its rotation, and no tool joins pulse patterns into a layer
  (`parts` joins note streams).

## 2026-11-04 — the tree tools lose their `>` suffix

The tools were `cycle>`, `shuffle>`, `take>`, `map>`, `filter>`, `remove>`, `mute>`,
`scale>`, `stretch>` so that referring every constructor into the REPL's `user`
namespace would not shadow `clojure.core`. With no Clojure REPL API that
reason is gone, and mu's own words are `take`, `cycle`, `shuffle` and the rest, so
the same tool had two names. They are `cycle shuffle take map filter remove mute
stretch rotate` now.

- They live in `musics.algo.tree.tools`, which excludes the six `clojure.core`
  names and says `clojure.core/take` where it means the real one; `lib.clj` keeps
  its own use of `map`, `take` and `filter` untouched. `lib` loads `tools`, so the
  registry has them. Clojure code that builds trees calls `tools/take`, or refers
  them in a namespace that excludes the core names (the cookbook does).
- `scale>` is `rescale`, not `scale`: `scale` is the tree's pitch scale (root plus
  intervals), kept by the 2026-09 decision that `scale` and `transpose` are the
  tree's names. `rescale` maps a number range onto another.
- Registry short names changed, so a saved `@( … )` recipe or session that names
  `take>`, `cycle>` and the others stops reading; they take the new names.
- Kept as they were: `catalog_test`'s rule that `lib`'s public names never shadow
  `clojure.core`, which still holds for `lib` itself.

## 2026-11-04 — the `int-*` samplers stop being algos; the `points->*` bridges stay

- `int-triangular`, `int-linear`, `int-arcsine`, `int-lo-emph`, `int-mean-emph`,
  `int-hi-emph`, `int-rising`, `int-falling` and `int-range` were each a shape plus
  a floor, as pitch sources with a 60-72 default. Each shape already reaches
  integer pitches as `pitch/<shape>` (the shape, then the `numbers->pitches`
  bridge), so nine `pitch/` words did what nine others did. They are plain
  functions now (other algos call `int-range`); `ilo` and `ihi` went from `spec`.
  Cost: the 60-72 default range; `pitch/triangular` sets its range with
  `pitch-lo` and `pitch-hi` (48-84 by default). The float shapes keep `lo` and
  `hi`: the range is part of what each shape is (a mode, a slope across it).
- `points->durations`, `points->volumes`, `points->instruments` are
  `numbers->…` after picking a coordinate, which `axis` also does, so on paper
  the `axis` param repeats the `axis` algo. They stay: a derived word such as
  `pitch/lorenz` is one source and one bridge (`half-products`), and the chain
  `axis` then `numbers->X` would need that machinery to take two-step bridges,
  a larger change than three three-line functions, and the coordinate is a
  necessary choice of a derived word. `points->pitches` has no
  `numbers->…` twin at all (it maps onto the steps of a key), so it stays whole.
  Revisit if a bridge chain is built for another reason.

## 2026-11-04 — step 4: duplicates and hidden params, not selectors; `reverse` joins `rotate`

Read against the rule (a parameter stays if the algo needs it, goes if another
function does it), most of the algos that pick behaviour by name keep their
selector: `emi` (four mutations are steps of one procedure), `text-rhythm :mode`
(three counting rules), `djembe :technique` (a choice among stroke patterns) and
`oblique :strategy` (the strategies are its content). Splitting `oblique` would
add about eight tiny algos and as many derived `duration/` words.

- `oblique` lost `only_essentials`: on a 0/1 pattern it is `disconnect` exactly
  (`(if (and (= v 1) (even? i)) 1 0)` against `(if (even? i) v 0)`).
- `stochastic` took its distribution-specific values out of a `:params` map, where
  no registry spec, range or setting could reach them, into real params: `mean`,
  `std`, `rate` (nil: the old defaults from `length` and `density`) and `decay`.
- `reverse` is a tree tool beside `rotate`: the "order" tools `algo-space.md`
  found missing. It lives in `musics.algo.tree.tools`, which excludes it from
  `clojure.core` with the rest.

## 2026-11-04 — step 5: the `density` params stay

Four algos have a `density` param, and none is another function's job:
`weights->pulses` keeps the strongest fraction of a weighted bar (it calls
`density-grid`, so the two are one implementation, not two); `random-onsets` is
a coin per tick; `stochastic` scales its distribution's onset profile (an exact
count for "uniform"); `drums` thins only the hi-hats and ghost notes. The name
is shared, the meaning is not, and no existing function does any of the four.
Nothing changed.

## 2026-11-04 — step 6: `drums` loses `:swing`; the padding in `bits`, `lsys-rhythm`, `cfrac` stays

- `drums :swing` moved every off-beat 16th hit late by a share of a 32nd, written
  into the pattern. The music's `!swing` with `!swingUnit:16` does that as it
  plays, for any notes and drums too (`events_test`, "drums swing too"), so the
  param repeated another layer, and its delays made odd written durations.
  `drums` takes `style bars density seed` now; swing is the context's.
- `bits`, `lsys-rhythm` and `cfrac` pad with zeros (and cut) to `length`. No
  other function pads: `take` only cuts. And a generator that says `length`
  gives exactly that many pulses, as `euclid` does with `n`, so a grid of a fixed
  size stays one. Kept.

## 2026-11-04 — step 7: one L-system expansion, no `markov-rhythm`, no Poisson mode in `stochastic`

- `lsys-rhythm` and `lsys-melody` carried the same rewriting code. It is
  `musics.algo.numeric.lsystem/expand` now, a plain function both call; they keep
  their own mapping (A is 1, the rest 0, for pulses; `note-map` for pitches).
  `grammar` is not an L-system (one random production per symbol), so it stays.
- `markov-rhythm` is gone: a first-order walk, the order-1 case of `chain-rhythm`
  (states `[0]` and `[1]`, output the first element), whose only extras were string
  states and a `states` lookup. `chain-rhythm` keeps its tests for it (including
  weights that do not sum to 1, which the old regression test covered). `chain`
  (a lazy walk over numeric states) and `markov-train`/`markov-gen` (they learn
  the table from a melody) do other jobs and stay.
- `stochastic` lost its "poisson" mode and `rate` param: it was the `poisson`
  algo's process squeezed onto a grid with an ad-hoc scale, and `poisson` already
  reaches rhythms as `duration/poisson`. `random-onsets`, `cloud` and `poisson`
  are different processes (a coin per tick, a jittered grid, exponential gaps) and stay.

## 2026-11-04 — mu words with a keyword tail

A function loaded by mu's `require` with `[k n & {:keys [rotation]}]` showed one
arglist of four items, so `3 8 r/euclid` asked for four. The word runner
(`musics.mu.eval/run-var`) now takes the arguments before the `&`, then the
`:key value` pairs on top of the stack whose key the tail reads (pairs, so a
fixed argument that happens to be a keyword stays put: a pair counts only while
the arguments below it are enough), and `see` shows the tail as `[:rotation v]`.
A symbol tail (`& more`) is not handled: its length is open, so mu cannot tell
where it ends.

## 2026-11-04 — algo header comments describe the file; provenance and history are here

File headers in `musics/algo/` told how a file was ported, fixed and moved; they say
what the file holds now. What they recorded:

- **Provenance.** From the Python reference (`pymusics`): `rhythm.py` gave
  `rhythmic/pattern` (Euclid, Fibonacci, primes, L-system, Markov; modular, binary,
  continued fraction); `advanced_rhythm.py` sections 1-2 gave `sieve` (phases,
  sieve), 3-4 `meter`, 7-9 and 16 `process` (stochastic, genetic, Markov/RNN,
  constraints), 10 and 12 `nature`, 13-14 `feel` (EMI and Oblique Strategies, then
  swing and pocket), 15 `data`, 17-18 the fractal and geometric rhythms in
  `pattern`, 19-20 `world`; `rule_based_melodic_algorithms.py` gave `melody`;
  `polyphony_generator.py` (`CounterpointEngine`) gave `counterpoint/imitation`.
  From the Kotlin/Julia references: `bifurcation.jl` and `verhulst.jl` (one logistic
  map under two names) gave `chaos/logistic`, `Farey.kt` `farey` (after John D.
  Cook's C++), `Scaling.kt`/`scaling.jl` `scaling`, `trig.jl` `trig`. `chaos/henon`
  came from a 2026-04-28 design discussion ("MusicalGesture") and `zfilter` from
  one on 2026-03-11. `resumable_bifurcation.jl` was left out: it destructures three
  return values from a generator that yields one.
- **Moves.** `reshape`'s six filters became `gate` (2026-09-03). `rotate`, `integer`
  and `scaling` are one shared copy of code that was duplicated in
  `necklace`/`sieve`, `isorhythm`/`meter` and `henon`/`lorenz` (found by the reuse
  audit, 2026-09-03/05). `pitch`'s helpers left `melody` (2026-09-05) because
  melody's scales were pitch-class name strings, unlike every other pitch function.
  `transform` was split in two, pattern variation (`emi`, `oblique`) and timing feel
  (`swing`, `pocket`), 2026-09-05; both are `feel` now. `l-system-rhythm` was dropped
  (2026-09-10) as a duplicate of `lsys-rhythm`. `rand-int` took `[lo hi]` instead of
  `[n]` (2026-09-15) to match the `int-*` functions.
- **Randomness.** `melody` drew from `clojure.core` until 2026-09-05, the one melodic
  or rhythmic namespace whose output a seed did not repeat; all algos draw from
  `numeric.random` now.
- **Corrections.** The first `lorenz` was a 1D map that converged to a fixed point
  or diverged to infinity in 6-7 calls; the RK4 system replaced it. The `psi` and
  `psi-fractions` indispensability port combined each level's digit directly and
  skipped Barlow's substitution table for factors 5 and 7, so it differed from the
  verified `[4 0 1 3 2]` for `[5]`; it was removed, and the implementation is now
  `rhythmic/indispensability`.
- **The `imitation` port.** It did not reproduce the reference's dead state (an
  unread `motif-end-beat`, a `current-pitch` reassignment, an unused `prev-new`).
  Its rules filter and do not guarantee: when no candidate fits, it falls back to the
  nearest allowed pitch, as the reference does (checked against the Python). The
  reference's own demo functions with 3 and 4 voices throw, because their density
  envelopes sum differently; the engine requires equal sub-note counts.

## 2026-11-04 — opaque argument names in algo functions

`see` and a word's stack effect come from the function's own argument names, and
the registry takes the settings names from them too, so a clear name is a clear
word everywhere at once. The opaque ones were renamed; names that are the letters
of their formula or a standard quantity stay (`r`, `x`, `a`, `b`, `rho`, `mu`, `std`,
`phi`, `dof`, `dt`, `x0` `y0` `z0`, `lo`, `hi`, `len`).

- `euclid` and `necklaces`: `k` and `n` are `onsets` and `pulses`
  (`@^{ onsets:5 pulses:8 }`, `5 8 r/euclid`, `see` shows `( onsets pulses -- … )`).
- `noise`: `n` is `points`. `choose-n`: `n` is `how-many`. `row-form`: `n` is
  `transposition`. `sputter`: `max` is `max-length` (it also shadowed `clojure.core/max`).
- The settings text, tests, docs and cookbooks use the new names; the cookbook's
  clashing-key recipe now clashes on `:onsets` (a `first-onsets` algo).

## 2026-11-05 — @ and ! read and store a reference

First step of replacing the algo settings (tctx) by a live voice's inputs
(the `$` locals of the word it plays). A reference, `musics.mu.value/Ref`
(`label`, a `get` and a `set` fn), is a place holding a value, written by
its label (`bass/onsets` once voices expose their inputs). `r @` gives the
value, `7 r !` stores one, as Forth's `@` and `!` do; with no reference on
top they stay `nth` (`x n @`) and `put` (`x n y !`), told apart by `:arity` in
the word's `:mu` metadata. `!` is a stack word in the kernel because a
store leaves nothing and `put` leaves its line. Nothing yet produces a
reference outside tests: voices come next (see the 2026-11-04 bare-params
notes, and the locals plan below it in the conversation: inputs are the
word's `$` locals, addressed `voice/input`, started with `5 8 42 'riff :bass
>>`).

## 2026-11-05 — :voice/input names a live voice's input

A voice's inputs are addressed `:bass/onsets`, not `bass/onsets`: the colon
already says "an id" in mu (`:bass stop`, `:bass playing`), so the name can
never be read as `ns/word` and no voice has to be refused for sharing a
namespace's name (`duration`, `raw`, …). `IdName` in `mu.ebnf` takes an
optional `/input`; evaluating it gives a `musics.mu.value/Ref`
(`musics.mu.inputs/ref-of`) that `@` reads and `!` stores into, and says
which inputs or voices there are when one is missing. An unknown word
`bass/onsets` for a voice that has inputs is answered with the colon form.
`musics.mu.inputs` holds the registry (voice id -> names in the word's
order, values); the voices that fill it, started from a word with `$`
inputs, come next, and Tab completion of `:bass/` after that.

## 2026-11-05 — a defined word with $ inputs plays as a live voice

`: riff ( $onsets $pulses -- notes ) … ;` then `5 8 'riff :bass ->` starts
the voice `:bass`: the numbers under the quoted name are its inputs, in the
order of the stack effect, and each note the voice reaches is the next of the
line the word gives with the inputs it holds now (`musics.mu.live/play-word!`;
`->>` waits for a boundary as before). The tick keeps the word from running
at the prompt: the voice stores the name and runs it again on every change.
Only `$` inputs are allowed — a plain input would need music passed in, which
a quotation recipe still does (`x '( … ) :up ->`) — and the voice needs a
name. `musics.mu.inputs` keeps each voice's inputs in an atom shaped like a
tctx (`{:params-atom a}`), so the existing live machinery
(`musics.algo.tree.live/bind-run!`) already re-registers the voice when
`7 :bass/onsets !` changes it, and the voice goes on at its own position;
that is a stepping stone, the watch moves into `inputs` when the tree and
tctx are removed. A local is written with its `$` in the body (`$onsets`).
Not yet: `:bass settings` and `gui` for such a voice, inputs cleared when the
voice ends, restarting it with `:bass ->`, Tab completion of `:bass/`.

## 2026-11-05 — settings, restart and lifetime of a word voice's inputs

A word voice's tctx (`musics.mu.inputs`) carries a spec per input on its
atom's metadata, in the shape `musics.algo.tree/specs` has, so `settings`,
`set` and the GUI's params window work on it unchanged while the tree and
tctx still exist. The spec of an input is that of the algo params called
the same (`onsets` → 0..32, `beats to place`); where several algos read a
name with different ranges, the most common type and the widest range, so
no value one of them takes is refused; an input no algo reads gets a spec
from its value (a slider needs a range, so it is a text field). That lookup
is the only part still reading the registry; when the registry goes it reads
the `:algo :params` of the functions' own metadata instead. `:bass ->`
starts such a voice again with the inputs as they are now (`live/replay`
puts them and the quoted name back on the stack). Inputs are not kept
beyond the voice: `:bass/onsets` of a voice that no longer plays says so and
forgets them (`inputs/alive!`, set by `musics.mu.live`, since inputs does not
know the engine).

## 2026-11-05 — the algorithms called bare: `pull`, full arity, callable quotations

The raw cookbook was written first with the `raw/` words and their `@^{ }`
settings; the form that belongs to the bare-params plan is the Clojure
function itself, `3 8 pattern/euclid`, its arguments from the stack. Three
things were missing for that. (1) `pull` (`( f n -- l )`, `musics.tool`) calls
a function n times: a quotation that leaves one value, a function of nothing
that keeps its state (a walk, the logistic map) or a generator with a
`:value` function (lorenz) -- the `len` the settings form hid. (2) A function
with several arities (`([] [iterations length])`) was called with its shortest,
so `2 9 pattern/cantor` took nothing; an algorithm now names its full call in
`:algo :arity` and mu takes that many arguments when the stack has them
(`arity-for`), so no per-function `:optional` list is needed. (3) A mu
quotation is a Clojure function (`Quotation` implements `IFn`), so it can be a
fitness function (`'( sum 5 - abs negate ) process/genetic`); and a `:pre`
condition that fails is a refusal naming the function, not an Error that ended
the REPL. Still out of reach from mu text: parameters that are maps
(`markov/chain` transitions, L-system rules) and constraint lists. A
parameter of two levels is written `'[ '[0 1] '[2] ]`, since a bare inner
`[ ]` is musics text. `rng/seed` (the trailing `!` left off) seeds the random
words after it, in place of `seed:N`.

A `( … )` group whose first value is a quotation gathers quotations into a
list (`( '( swap last = not ) '( swap last - abs 3 < ) )`), so the constraints
of `melody/constrained` and `melody/modulating` can be written in mu: a
constraint is a function of the melody so far and a candidate note, which a
quotation is. `walk/smooth-noise` takes `lo` and `hi` as optional (`:mu
:optional`), as the other multi-arity functions that are not algorithms need.

`about pitch` no longer also answers with the grammar's `Pitch` rule: a rule
is matched as the grammar writes it (`about Leaf`, `about TempoMark`), so a
lower-case name keeps to the parameter, mark, word and the like.

## 2026-11-05 — `algorequire`, and a quoted name may hold dots

Twenty `"musics.algo.x.y" require` lines made the raw cookbook's setup long,
and a package that loads a directory of namespaces at once was tried and put
back (it loaded helpers nobody asked for, and one line then hid what it
loaded). `algorequire` is `require` with `musics.algo.` in front, still one
namespace a line, with the same optional alias: `'numeric.rng 'r algorequire`.
For that a quoted name takes dots (`DottedName` in `mu.ebnf`; `'a.b` was a
parse error, so nothing changed meaning), and `require` takes a quoted name as
well as a string. A word `as` that renamed the namespace required last
(`"numeric.rng" algorequire 'r as`) was written and dropped: the alias in the
same line does the same with one mechanism less. The prefix reaches only
`musics.algo`; another library is still a full name.

## 2026-11-05 — the tree, tctx and registry are gone; the algorithms are called bare

On the `raw-algos` branch (everything old is on `develop`), the machinery that
composed and set algorithms is removed: `musics.algo.tree` and its lib,
registry, half products, builder, live and tools; `musics.algo.logic.tree`
(the type search); `musics.recipe` and `@( )`; `@^{ }` settings and the
`:TCONTEXT` node; the algo words of `musics.mu.algos` (`raw/`, `pitch/lorenz`
…); `set`, `unset`, `run` and `compose`; the composer window. About 8,970
lines, with their tests and the algo cookbook, tree tutorial, bridge table,
algo-space and algorithms documents. What remains is the raw system: the
algorithm functions with their `:algo` metadata, the bridges of
`musics.algo.bridge`, mu's `require`/`algorequire` and `pull`, and live voices
on one standalone follower (`musics.mu.voice`: a wall fn that plays the next
leaf of what a function of the voice's inputs gives, cursors kept, replaced
when an input changes; `musics.mu.inputs`: each voice's inputs, their specs and
checked stores). A quotation under a play word and a word with `$` inputs both
use it. A control's range is that of the algo parameter of the same name among
the loaded `musics.algo.*` namespaces (a scan of the functions' `:algo
:params`, so a namespace must be required first), the widest when several
algos read the name. Ideas that were weighed and are not built: the composer as
an authoring tool that writes mu text, qualified input names
(`$euclid-onsets`) and a static pass that binds an input to the function it
feeds; the cost of the removed design was the size of the machinery, its
benefit was parameters that were always the algo's own.

## 2026-11-07 — one way to change a setting: `with`

A tempo (or any setting) used to have several spellings in a line, a leading
context, `:bass/tempo !` and a key-and-value `with`. They are one now: a `!`
instruction is a value in mu (alone at the top level it pushes the context
`^{ !tempo:89 }`), and `with` takes an instruction, a context or a key. On a
voice's id, `with` changes the voice from the end of its pass and leaves
nothing on the stack (the word answers `:mu/nothing`). The key-and-value form
(`x :Tempo 140 with`) was removed. A trailing `->>` after it cancels the staged
change, so it is left off.

## 2026-11-07 — `value`, `variable`, `to` as Forth has them

A pair of coupled variables (change one, the other follows, guarded against
oscillation) was weighed and dropped for Forth's own words: `5 value five`,
`7 to five`, `3 variable v` with `@` and `!`. Different names for one place
are a plain definition (`: w v ;`), so halves can never differ. They are saved
in a session as mu text. Replacing `:=` and `\name` by `value` was weighed and
left: `\name` is a separate namespace that would be lost, and more names
would collide. Note-like names (`a`, `p1`) are refused for words.

## 2026-11-07 — three-letter names, `pul>stp`, `loop`

Material kinds have three-letter names (`pul pit pnt dur deg vol art wei num
ons str cnt lea ins`), the readers' plurals add an `s`, and a bridge is
`from>to`. `pul>stp` is the bridge that keeps rests for the 0s. `limit start
'q loop` is Forth's `do … loop` with a quotation body and `i` `j` `k` for the
three innermost loops; Factor's `times`, `each` and `while`/`until` are not
added for now. A user word named `loop` clashes with the built-in.

## 2026-11-12 — the leaves: Pitched, Rest, Drum under Leaf

`:LEAF` was both the pitched type and, in prose and in the walker, any terminal
element. The pitched type is now `:PITCHED` (`d/pitched`, `d/pitched?`), and
`:LEAF` is the parent of `:PITCHED`, `:REST` and `:DRUM` (`d/leaf-types`, `d/leaf?`),
the skeleton a time-based generator will make: a duration and a tie, nothing yet
pitched. A note and a chord stay one type, told apart by `note?` and `chord?`: the
code treats a vector of pitches alike, and `zip` turns a pitch or a list into it.
Rejected: separate Note and Chord types (every consumer would branch, and
transpose, `zip`, `par` and chord symbols move between them); `Tone` and `Note` as
the name (one for a single pitch, one for the commonest case only). Saved data with
`:LEAF` is not migrated: none of any importance exists.

## 2026-11-12 — `T!` takes a quotation; `T@` fetches, `T@@` fetches and runs; keyword arguments stay implicit

A computed setting is a quotation given to `T!` (`'( :steps 2 * ) :twice T!`), so one word
stores into the tctx and `tctx-derive` is gone as a word (the Clojure `context/tctx-derive`
stays; `T!` calls it). `T@` gives what was stored: the quotation, not run; `T@@` the value, a
computed key run at the beat of the leaf asking. A plain value is the same under both.

The implicit rule stays: under a running voice a Clojure-function word takes the value of a
keyword argument the tctx holds (`:pass :reps /`). An explicit marker was built and dropped
(`:steps@` for the value, `:twice'` for the stored quotation, no substitution): it removed the
hazard that a keyword means something else once the tctx holds a key spelled like it
(`:hoketus R@`), and it worked the same in words, quotations and at the prompt, but the
pieces read worse for it and the implicit form is what the author prefers. The cost is
accepted and written down where it is used (`CLAUDE.md`, the tutorials, the header of
`mus/hoketus2.mus`): the rule holds only while a voice or a computed key runs, only for
Clojure-function words, and a setting must not be named like a stored id or a zip part.
Rejected: `T@@` for nothing but the quotation, a quotation stored as a plain value (a voice
would have to run it itself).

## 2026-11-12 — a shuffle and a choose as they play are counter-based

`shuffle [ ]` (`[?]`) and `choose [ ]` draw their order and pick from `numeric.counter`, not
from the shared rng atom: pass n of a part under a voice's seed is a pure function of
(seed, voice path, part id, n). `compose/voice-seed` is the shared rng's seed (`N rng/seed`
sets it) mixed with the voice's path. Entries are now counted for these parts too (they were
counted only for `rotate` and `alternate`), since the pass number is the draw. A seed still
repeats a piece, and now a restart plays it again, two voices do not move each other's draws,
and a look-ahead that asks twice gets one answer. `display-timed` has no voice path, so its
preview of a shuffle is the order a voice with no path would play, not the order voice `:TA`
plays. The one-off `shuffle` word and the distributions of `numeric.random` stay on the atom;
converting them changes what every seed produces and is not done.

## 2026-11-12 — the shared rng is the counter stream

`numeric.rng` steps through `numeric.counter`'s stream (draw i of a seed, the position `:i` its state)
instead of xorshift32, so `numeric.random` and everything built on it draw counter-based numbers, and
`step!` is one atomic swap (two threads never take the same draw). The `[value rng']` interface is
unchanged, so nothing above it was edited. What a given seed produces is different from before;
no test depended on the old numbers. Drawing from the shared atom is still order-dependent (a call
gets the next place in the stream); independence of one voice from another comes from giving that voice
an rng of its own (`counter/subseed`), as a shuffle and a choose do (previous entry).

## 2026-11-12 — every access is by time or by next

Material -- finished seqs, half products, algorithm output, the voice itself -- is
read by next (a lazy seq is the model: its cursor is a value, so a pure
step and several readers) or by time (a context, a tctx value, an envelope: a
function of the beat). The duration stream, made of skeletons, is the clock: its
durations sum to the beat, and every other stream is read one position per skeleton.
Positions are counted alike for every stream, rests and tied holds included, so a
pitch list is indexed by pulse (`zip` and `hoketus2` already do). Access by index
is not a third kind: a pure function of the index (`sine-fn`, `polation-fn`) can be
read by next or sought, but a consumer needs only next, because a voice moves
forward.

What a function needs of its input is declared (`:works`): value, shape (a bounded
look-ahead) or whole (a finite input). A `shuffle` is lazy per pass over a finite
pool (the permutation of pass k a hash of seed and k) and per window on a stream; a
whole-stream shuffle of an endless input is refused. Random is counter-based (draw i
a hash of seed and i), so a random stream is pure, seekable and the same on a
restart; the shared rng atom stays for one-off use. A function used as a voice or
an index function must be pure, and an effectful one is flagged (`doc/md/algo-access.md`
lists them). Rejected: index access as a third kind (a voice never needs a jump);
whole-seq shuffle on streams (meaningless on an endless one).

## 2026-11-12 — `Pulse` is the skeleton leaf

`:PULSE` is gone: a cell of time with no pitch is `:LEAF` itself (`d/skeleton`),
the root of the leaf types, with `:duration`, an optional `:value` and a `:tied`.
`zip` fills it from the other columns (a pitch makes a `Pitched`, a drum key a
`Drum`, none a `Rest`) and copies the tie, so time-based generators and value
generators meet only in `zip`. A `Rest` takes a tie too, written `r16~`, because
`zip` builds its result as text and reads it back.

## 2026-11-12 — `pul>stp` is `pul>evnt`; a tie is the engine's, pitch is not

`pul>stp` is `pul>evnt` (`pulses->events`): a 1 is a note, a 0 a rest, one pulse
each, a function of the index alone. `pul>dur` stays the bridge where a 0 lengthens
the note before it; for a voice asked one pulse at a time that is a tie, and the
tie belongs to the engine: it keeps one open note per voice, a leaf after a tied
one is a continuation (its pitch ignored), and the leaf that is not tied ends
it with a note-off for the remembered pitches. Rejected: matching the pitch of
each leaf of a tied run (every leaf repeats the onset's pitch, a look-back
to the onset in the voice); a pitch 0 for a continuation (it is a real pitch, and
transposition and rekey would move it).

## 2026-11-07 — a seq, not a line

A piece of musics text in `[ ]` is called a seq everywhere in prose and
messages, as its type `:SEQ` and grammar rule `Sequence` already did. "Line"
stays for a bar line and a line of text (parse errors, `readLine`). Older
entries here keep the word they were written with, including the removed word
`line`.

## 2026-11-07 — `algorequire` is `reqalgo`

The word that requires a `musics.algo.` namespace is now `reqalgo`, a
shorter name that still reads as "require" first (`"numeric.rng" reqalgo`).
Earlier entries keep the old name as written.

## 2026-11-07 — `->>` and `->>+` are `-|>` and `-|>+`

The words that play at the next boundary are written `-|>` and `-|>+`: the
bar line `|` in the arrow, since `x | -|>` is how a bar line is waited for.
`play-next` and `play-next+` are unchanged. Earlier entries keep the old
spelling as written.

## 2026-11-09 — the raw algos replace the tree on `develop`; `tree-approach` marks the last tree version

`develop` was fast-forwarded to the `hoketus` branch (58 commits, 231 files):
the tree, tctx, registry, recipes, composer and algo words are gone, and an
algorithm is a plain function called by name (`3 8 pattern/euclid`), its
results turned into notes by the bridges and `zip`. The first piece, `hoketus.mus`,
is composed with nothing else. The local tag `tree-approach` (`90b4f4d`) marks
the last `develop` that had the tree; reviving it means merging from there.

Why: the tree put a registry and a settings object between an algorithm and
its caller, so every feature was written twice, once for the function and once
for the tree. Plain functions with clear argument names are the thing any caller
needs, mu text today and Clojure tomorrow.

Not built, but the reason to keep the functions plain: a Clojure facade for
people who do not want to think in a stack. Each mu word would be wrapped as a
function (arguments pushed, word run, top of the stack returned), generated from
the word table, so `->` threading works with music as the first argument. The
words that read the stack's shape (`zip`, `par`, `chord`, the play words) would
need hand-made signatures. Decided against, for now: a second, pure-data music
representation in Clojure; it would bring back two vocabularies, which the
2026-10-23 entry removed.

## 2026-11-09 — `call` is gone, `execute` runs a quotation

`execute` already ran a quotation as `call` did, and it takes a quoted word name
as well (`2 60 90 0 8 'tr/sine execute`), as Forth's `' word execute` does. Two
words for one job was one too many. Nothing in the tests, docs or `.mus` files
used `call` beyond three tests, now written with `execute`.

## 2026-11-09 — notes in a data list: relative, absolute or a class

In `'[ ]` a lowercase note is relative to the pitch before it (`'[c d e]` is
60 62 64), a capital with an octave is absolute (`C4` is 60), and a capital
alone is a pitch class, 0 to 11 (`'[C D E]` is 0 2 4), an `:int` list, so a list
cannot mix classes and pitches. A bare letter takes the key's implied
accidental as any note does; a written accidental always wins.

## 2026-11-10 — a tctx of keyword keys, derived entries, and a voice that is a function of beat

**Keys.** A context key is a string (`"volume"`), a tctx key is a keyword (`:density`).
There is no `(name key)` normalization: `ctx-append` refuses a keyword, `T!`
refuses a string, and a keyword asked of a chain reaches only the contexts that hold
keywords. `"density"` (ROOT's) and `:density` (a tctx's) are two keys.

**The tctx** is an ordinary Context whose keys are keywords, put in front of a chain
by whoever builds it; the chain, the beads and ROOT are as they were. Its values are
bare values, functions of structural time (`T!`), or entries computed from other
keys (`tctx-derive`, `(f time get)`): a lookup is recursive over the whole chain at one
time, a cycle throws naming it, and `context/getter` makes one memoized pull for a
chain and a beat.

**One beat per leaf.** Every lookup made for a leaf, producing or resolving it, is made
at that leaf's beat. A voice that is a function of beat (`compose/source`, a word with
`$beat` in its stack effect) is asked by `musics.events` for one leaf at the beat it is
at, with a getter bound (`eval/with-lookup`) so that a keyword argument of a word the
tctx holds is its value (`:onsets 8 euclid`); `resolve` then reads the contexts at the
same beat. No skeleton, wall function or cursor is involved for such a voice.

Decided against: a pass as the unit of production (it read the tctx at a beat that is
not the leaf's, and a change was heard only a pass later); a `:tctx` field on the root
context (a special case in every lookup, and the root stopped being plain); a `!`
prefix on every context key (about 200 call sites for no gain over the type split); a
Clojure facade that hides the stack (not built, see `pull-voice.md`).
`doc/md/hoketus-dynamic.md` and `doc/md/pull-voice.md` have the diagrams; `hoketus2.mus`
is the piece written this way.

## 2026-11-10 -- the tctx is stored in the repo

The session's tctx is one `Context` (`musics.registries/tctx`) and the repo's
`:CONTEXT` node `:tctx`, so `write` and `save-session` keep it. A derived entry keeps
the printed text of its quotation (`Derived` has a `:text`) and is rebuilt from it
when first asked, after mu's words are restored; a generator made from a Clojure
function is not saved (mu only makes values and quotations). Loading copies the
saved values into the one object, because a voice's snapshot holds that object and
a replacement would leave it reading the old one. Rejected: a node holding a copy,
refreshed per leaf (a copy per leaf for no gain), and saving the tctx as mu text
apart from the repo (a second place to look).

## 2026-11-11 -- comments are `//` and `/* */`, not `%`

`.mus` text and mu input take `//` to the end of the line and `/* … */` for a block
(`Comment` in `musics.ebnf`); every `.mus` file, the fixtures, the examples in the
docs and the GUI's own message were migrated. Why: `%` (LilyPond's, MATLAB's, TeX's)
is not the comment most readers expect, and the C-family spelling is the most widespread
and collides with nothing in the notation: `/` is a ratio, a duration, a word or a
name's separator, never two in a row. Rejected: `;` (ends `: word … ;`, and is why
`;` was left once before), `--` (the stack-effect separator), `\` (`\name` is a
variable), `( … )` (a group and the stack effect), `#` (the sharp: `c#`, `F#.dorian`,
so a comment would need a token boundary and sit confusingly next to notes). The
importers drop the comments of LilyPond, ABC and GUIDO text, so none is carried over.

## 2026-11-17 -- `beat` is `onset`

The position a voice that is a function of beat is asked at (`$beat`, `:beat` in the
tctx lookup, the `:beat` of an event and of a voice's state) is `onset`: where the leaf
being asked for starts, in whole notes from the voice's own start. Why: `beat` reads as
a quarter note, and this is a whole-note fraction (`1/16` for the second sixteenth);
`:t` is already seconds, and `now`/`time`/`elapsed` suggest a clock, while the value is
musical time, a little ahead of what is heard (the lookahead), unmoved by tempo or pause.
Rejected: `position` (a place in a score, not a time), `at` (`:at` is a signal's due
time in the conductor, and `@t` in the grammar). `beat` stays where it means a beat of
the meter (`musics.algo`, walking bass, `swing`, `groove`). Renamed: the `$beat` input
(`$onset`), `:onset` in events, voices and the lookup, `musics.mu.live/play-onset-word!`
`onset-source` `onset-word?`.

## 2026-11-18 -- `later`: one voice word, started late

A hocket's second voice is the first one's word started `:lag` later, not a word with a
late branch of its own. `<length> later` (whole notes, `Later` in `musics.mu.value`) is taken
by `->`/`->+` beside the context (`'hoke $ctx 1/8 later :B ->+`) and gives the voice an
origin that far ahead (`engine/play-at!`'s `origin`, which the conductor's staged starts
already used); the voice's onset counts from its own start, so B asks for onset 0 then.
The delay is turned into seconds at the tempo the voice plays under, the context's at its
start. The voices one input starts share a start moment (`eval/*start-moment*`, the first
voice's start), so the lag is exactly the delay: measured from "now" at each start it
included the time starting the voice before took (about 18 ms). So far only for a word with
`$onset`; music and recipes are refused. Rejected: `-|>`-style staging (a boundary is too
coarse for 1/8, and onset words refuse staging); a `:delay` context key (a setting read once,
at the start, among keys that vary over time).

## 2026-11-21 -- `( )` inside a seq groups notes, inline and without an id

`[a: c4 ( d e ) f ]`: a seq holds a group as one element. Wanted for fragments (organum) that
words move as units (`rotate`, `take`, `[R]` count a group as one element) without each fragment
being a named part. A group has no `Id` and is not stored: it is a `:GROUP` container map held
inline in its parent's `:children`, as leaves are (the engine, `d/duration`, `d/children`,
`persist` and `read-literals` already handled a container map as a child). It may hold
instructions, applying to it alone, a real scope like a seq's; the engine signals nothing for
it (no id to signal). Rejected: a registered `:GROUP` node with an auto id (spends an id slot
nobody can use, and shows in `ids`); leaking its instructions to the parent, as a tuplet's
`replay-context!` does (a tuplet is spliced and gone; a group is an element that stays).
The rule is `Grouping`: `mu.ebnf`'s `Group` would replace a same-named rule once the two
files are joined, which made an empty `( )` read inside a seq and hid the new rule. A group
is not a mu value of its own: standing alone `( … )` is mu's group, so `read-text` reads group
text as the one element of a seq.
Order against pitch: words that move elements (`[R]`, `retrograde ( )`, `rotate`, `shuffle`) treat a group
as one element and leave its inner order, so `[R]` of `[c4 ( d e ) f]` is `[f ( d e ) c4]`; words that
change pitch (transpose, `[I]`, `[M]`, `+`) reach in, as inversion and mirror need every note of the
seq. A nested `[ ]` seq is turned round inside by `[R]`; a group is not, which is the difference
between them. Open: whether the row forms should offer a way to turn a group round too.

## 2026-11-21 -- `perms`: every order of a seq's elements, at most 6

`[b c d] perms` is a seq of the six groups ( b c d ) ( b d c ) ... , the written order first; it is
built as text and read, so every note is baked in its new place (a note's context chain holds its
offset in the seq it was written in, wrong once it moves). Capped at 6 elements (720 groups, about
12 s): the walker recomputes the running length of every enclosing container for each leaf
(`builder/current-context-chain`, `d/written-duration`), so a long flat seq costs the square of its
leaves, and 7 elements (5040 groups, 35000 notes) would take minutes. Open: a running length kept on
the container being built would make that linear, and lift the cap (and speed up any long seq).


## 2026-11-21 -- `^{n}`: the top n contexts in one

`^{2}` `^{3}` … join the top n contexts into one `^{ }`, beside `[n]` (a seq) and `{n}` (a
parallel); a grammar rule `Contexts` in `mu.ebnf`, the word `^{n}` in `musics.mu.tools`. It joins by
text: each context's instructions as written (their own `@time` kept, an id dropped), in the order
they lay, read back as one context. Joining two points of one setting at the same time is left to
the context's own rules; nothing is merged or resolved here.

## 2026-11-23 -- `doc/md/why/`: the technical files about choices in one directory

`decisions.md`, the design notes (`core-logic.md`, `assist-with-logic.md`, `algo-audit.md`,
`other-libs.md`, `ideas.md`) and `audits/` moved into `doc/md/why/`; what a reader uses (tutorials,
references, the cheat sheet) stays in `doc/md/`. Every path that named them (CLAUDE.md, the skill,
source comments, the other docs) was rewritten. `scripts/docs.sh` renders the pages of `why/` into
the same flat `doc/html/` and rebuilds its output whole, so a page whose source is gone goes too.
The user's pieces in `mus/` are private: no document points at one. A code span in a page stays
whole (never broken at a hyphen, `nowrap`) unless it is longer than 36 characters.

## 2026-11-23 -- the algo cookbook: the tctx is the default pattern after ten direct recipes

Recipes 1-10 write every number into the line, so a reader sees each word with its arguments. From
recipe 11 (a group of four introducing it) a recipe keeps its numbers in the tctx and its line as a
computed key: `3 :onsets T!`, `'( :onsets :pulses pattern/euclid … ) :euclid T!`, run with
`:euclid T@@`. Reasons: a change is one `T!` and nothing is retyped; the same line serves a live
voice, which reads the keys at its next note; one place holds the numbers. A key is named for the
function's argument. Edges the recipes show: a key is letters, digits and underscores (mu reads
`:name` that way; a hyphen is no key); `zip` reads keywords itself as part names, so a setting right
before it is fetched with `T@` and no key is named `:pitches` or `:duration`; a quotation given to
`T!` is a computed key, so a quotation that is an argument (a fitness function, a constraint, a
`pull` body) is written inside the computed key; a computed key gives one value, so two results
are gathered with `( … )`. The substitution happens only while a computed key or a voice runs, which
is why the recipes run at the prompt with `T@@`. Rejected: converting all 58 (the first ten, the
`see` recipes, the error recipes and the `$`-input recipes teach something the table would hide).

## 2026-11-23 -- `@{ :key value … }`: a tctx written out, stored with `:tctx R!`

A tctx could only be built key by key (`T!`), and `:tctx R@` gave `^{ tctx:  }`, the entries lost.
`@{ … }` is a mu literal (`Settings` in `mu.ebnf`, like `( )` run now, its stack read as pairs); its
own brackets because a `^{ }` has string keys and `!` instructions and the two must not be mixed
(the user's suggestion). A value of its own (`v/Settings`, a vector of `[key value]`), not a Material:
a tctx is session state, not music. `:tctx R!` replaces all the entries at once (a key left out is
gone; one `reset!`, so a voice never sees half a table); `:tctx R@` gives the session's back, keys in
order, a computed key as its quotation text, an entry made in Clojure with no text left out. `R!` of
anything else onto `:tctx`, or of an `@{ }` onto another name, is refused. Rejected: a `^{ :key value }`
(the same bracket for two kinds of key), and a special `tctx!` word (`R!` and `R@` already mean store
and fetch). `@{ }` was once an algo's settings sign (2026-10-28, then `@^{ }`); that was removed with the recipe
tree, so the sign is free and means this. The editor's TextMate grammar colours its `@{` and `^{`.

## 2026-11-24 -- a chord symbol's tones are spelled by their degree

`C4/1:7` printed `<C4 E4 G4 A#4>1` and `C4/1:m7` `<C4 D#4 G4 A#4>1`: the walker kept the MIDI
numbers only, and the printer wrote flats only for a root written with a flat (`B&3:7`). Each tone
now carries the letter its degree calls for (`tone-spellings` in the walker, kept as the leaf's
`:spelling`): the root's letter moved up `step - 1` letters, the accidental whatever reaches the
pitch, so a C7 has B&, a Cm7 E& and B&, a diminished seventh B&&. The printer uses it as a note's
written token (`spelling-token`), after any token the text itself wrote; a tone it no longer names
(the chord was transposed) is spelled as before. A bass note and a tone needing more than two
accidentals fall back. The sound is unchanged. Rejected: spelling by the quality alone (a table of
flat qualities misses `.9-`, `.5-` and the added steps).

## 2026-11-24 -- a setting is written with its bang: `M:3/4` alone is no more

mu once read a setting written without the bang, `M:3/4`, `T:8=200`, `vol:mf`, as the context holding
it (`KeyLit` and `AssignLit` in `mu.ebnf`, rewritten to a `^{ }` in `musics.mu.grammar`), so `x M:3/4 with`
worked beside `x !M:3/4 with` and `x ^{ !M:3/4 } with`. Three spellings of one thing; the bang-less
one also needed an ordered choice (a leaf first, so `c:m7` stayed a chord) and sat next to the
`name:` of an id. Removed: a setting is an instruction, `!M:3/4`, alone it is a context, and the rest
is as it was. The error for the old spelling says so (`a setting is written with a bang: !M:3/4`).
Nothing in the docs, the corpus or the `mus/` files used it; three test assertions did.

## 2026-11-24 -- `value` and `to` are no more: a name for the session is bound with `:=`

`5 value five` and `7 to five` (Forth's value) kept a number under a bare name and changed it, beside
`'five 5 :=` and `\five`, which does the same: writing `:=` again rebinds the name, and a word
defined earlier reads the new value (`: addn ( x -- y ) \n + ;`, 10 addn is 15, then `'n 7 :=`,
and it is 17). `\name` also works inside a literal, which a `value` word cannot. Two ways to hold one
thing, with two names that can differ (`'five 9 :=` left the word `five` at 7 and made a separate
`\five`). Removed; `variable` stays, being a place that a second name can share and what a live
voice's input is read through. The unknown-word message for the old names says what to write
(`musics.mu.suggest/renamed`). A saved session writes a variable as `3 variable v` and a binding as
`'five 7 :=` as before; nothing in the docs, the corpus or `mus/` used `value`, one test did.

## 2026-11-25 -- `[: … :]` and `[:]` are no more: a repeat is written `repeat 2 [ … ]`

`[: c d :]` was `repeat 2 [c d]` in repeat signs: the same Iterator, marked `:bars` so the printers
wrote it back that way, and the word `[:]` (`repeats`) made one from a seq. Two spellings of one
thing, a rule (`RepeatBars`), a walker branch, a mark carried through `repeat-parts`, `repetition`,
`with-endings` and three printers, and a word whose only job was the mark. Removed; a repeat is
`repeat 2 [ … ]`, or `2 times` on the stack, and prints as `repeat 2 [ … ]`. A repeat with endings
is `repeat 2 [ … ] volta [ … ]`, as before. Nothing in the docs' examples, the corpus or `mus/` wrote
repeat signs; tests converted.

## 2026-11-25 -- a floating point value is printed with two decimals, for reading only

`.`, `.s` and the cookbook's lines showed `65.43337461170353`, where `65.43` says what a person
needs. `show` is also how a value is written to be read again (a saved session, a rebuilt list, `edit`,
`par` and the other words that print and re-read), so it keeps every digit; `show-display`
(`musics.mu.print`, `*decimals*` bound to 2) is the reading version, used by `.`, `.s` and
`scripts/algo-cookbook.clj`. Only a float is rounded: a ratio, an integer and a pitch are as they were.
Rejected: rounding in `show` itself (a saved `'x 0.123456 :=` would come back changed, and a rebuilt
data list would drift each time it was rebuilt).

## 2026-11-25 -- the helicopter view: structure is a literal, an operation is a word; `transpose` and the row forms take `[ ]`

Checked against the aim of one way to do each thing, the `$( )` escape added a way: a bracket with an
escape cannot hold an instruction, a jump mark or a `( )` group, the internal reader cannot read it
(`read-text` of `[c4 $([d e] 2 times) f]` fails, so every reader would need the evaluator), `$` gets a
fifth meaning, and the commonest structure of a score (repeat with volta) would read as code. It was
built as a first slice (commit 3814d91) and reverted; `postfix-notation.md`, 7c and 7d keep the reasoning.

The prefix commands are of two kinds. Stored structure (`repeat`/`volta`, `shuffle [ ]`, `rotate n [ ]`,
`choose`, `alternate`, `grace`, the tuplet) is a literal for a container, as `[ ]` and `{ }` are; the
postfix words build the same containers from values. An operation that acts on a part of a line
(`transpose`, the row forms) is not a duplicate of the mu word: the word works on a value on the stack,
the notation form on a region while the line is still being written, which a word cannot do inside a
bracket, and LilyPond's `\transpose`, `\retrograde`, `\inversion` come in the middle of a line, so the
importer needs it. They stay, with the body bracket the other commands already use: `transpose c d [ … ]`,
`retrograde [ … ]` (the result spliced into the line, as before). `( )` is left to the tuplet's body and
to the group.

Removed: the one-time `shuffle ( )` and `rotate n ( )` (mu's `shuffle` and `rotate` do it on a value; the
stored `shuffle [ ]`, `rotate n [ ]` remain) and the letters `R`, `I`, `RI`, `M` (`R [ … ]` is a rest followed by a seq, and one letter
not allowed made the others odd): write `retrograde`, `inversion`, `retrograde-inversion`, `mirror`.

## 2026-11-25 -- the tuplet is written `3:2[ c8 d e ]`

With `transpose` and the row forms on `[ ]`, the tuplet was the one command left with a `( )` body (`Scope`).
It takes the same `OpBody` now, so every command that changes a part of a line has a `[ ]` body, `Scope` is
gone, and `( )` in the notation is the group `[a ( d e ) f]`, the slur glued onto a note, and `!name:( … )`.
Printing writes it back the same way: `[3:2[C4/8 D4 E4]]`. The LilyPond importer emits `n:m[ … ]`.

## 2026-11-26 -- a voice's scope in the tctx: `:bass/steps`

A voice fed by a function of onset can have settings of its own: a key written with the voice before the
slash, `5 :bass/steps T!`, a qualified keyword in the one table of the session's tctx. The voice reads
`[scope tctx]` (`context/tctx-scope`, a view over the entries of that voice under their own name), so its
value comes before the shared one and a computed key written once for everyone is worked out from each
asking voice's own values. Chosen over a Context per voice (a second table to save, to show in the GUI and
to keep in step) and over a prefixed key written by hand into each word. Checked first on two voices read in
step: scopes do not leak, a change of the shared table reaches the voice with none of its own, and the
memoized lookup is per leaf and per voice (`doc/md/why/scoped-tctx.md`, sections 2 and 8). `:voice/name`
reads as the `Ref` of an input when the voice has one by that name, else as the qualified keyword; the
inputs and their `@` and `!` go in the next step. Seeding of random keys (section 10 of the note) is not
built.

## 2026-11-26 -- the `$` inputs of a live word are entries of the voice's scope

`5 8 'riff :bass ->` writes `:bass/onsets` 5 and `:bass/pulses` 8 into the tctx; the word reads
`$onsets` through the voice's chain, so a voice with no entry of its own reads the shared one and an
input can be a function of time or a computed key. `T@` and `T!` are the words to read and store one (a
store is checked against the input's spec as before). `musics.mu.inputs` keeps the order of the names and
the specs, and watches the tctx to run a plain word voice again when an input changes; its own atom of
values, `ref-of` and the `Ref` it made are gone, and `:bass/onsets` always reads as the qualified keyword.
`Ref` and `@`/`!` on it stay for Forth's `variable`, a different thing. The values now stay when the voice
stops, by name, so `:bass ->` starts it as it was tuned and a value can be written before the voice
starts; a saved session keeps them with the rest of the tctx. Lost: the error that named the inputs a voice
has when one was mistyped (`:bass/pulse` is a key of the scope now).

## 2026-11-27 -- a voice's keys written once: `:bass @{ … }` and `@{ … } :bass T!`

Writing `5 :bass/steps T!`, `3 :bass/density T!` … for each key of each voice made the multi-voice
tctx long to write and to read. In an `@{ }` a voice now nests, `:bass @{ :steps 5 :density 3 }`, read
as the flat keys `:bass/steps`, `:bass/density` (the flat spelling still reads, the two are one thing)
and printed back grouped, shared keys first, then each voice; a group nests with dots, `:drums @{ :kick
@{ :steps 8 } }` is `:drums.kick/steps` (a Clojure keyword with dots in its namespace, which round-trips;
more than one slash would not, and the grammar takes one). `T!` with an `@{ }` and a voice writes the block
(value first, as everywhere in mu), refusing the whole of it when one input is out of its range; `T@` on a
voice gives its block, `T_` takes it all out. A shared key called like a voice stays the key. The ranges
themselves are not written in the tctx: they come from what reads a key, see `scoped-tctx.md`.

## 2026-11-27 -- an input's range comes from the algos its word calls, and may be tied to another input

The range of a `$` input was the widest of every loaded algo that reads a parameter of that name, so
`onsets` was 0..32 from `euclid` and 0..16 from `necklaces`, and `lo` the widest of sixteen
different things. `live/called-algos` finds the functions of `musics.algo` a word runs, following the
words it defines; an input is read as those read it, and only when none of them reads the name does the
old rule apply. The knowledge stays where the algo is, in its `:algo :params`; nothing is written in the
tctx. A param may name another it must not pass (`:max-key`, `onsets` at most `pulses`) or fall below
(`:min-key`): a write that breaks the tie is refused, a block of writes is checked as it will be, and the
window's slider follows the other input. Chosen over a central registry keyed by name (the overlap of
names is real, 24 of 63 shared names differ in range, and which meaning a name has depends on what reads
it), and over namespaces for quantity domains (`pitch/lo`: the slash already means a voice or a library).

## 2026-11-27 -- the alias of a namespace may have dots: `'rhythmic.pattern 'r.p reqalgo`

An alias is a plain name, so a short alias had to be invented for each library and `pattern/` could clash.
Now it may be several parts joined by dots, `r.p/euclid`, with the one slash a Clojure symbol allows (a
dotted namespace and a single slash read and print back as written). The check in `require`/`reqalgo`
(`short-name?`), the lookup of `ns/word` (`eval/lookup`) and `WordName` in `mu.ebnf` take dotted parts; the
words are registered under the alias as before, and a saved session writes it as it is spelled. A quoted
name of several parts alone, `'numeric.rng reqalgo`, used to be known as the namespace because a dot was
not a short name; with dots allowed the choice between one and two arguments is made by `alias-arity`
(an alias with dots only when a name is below it). An alias is just a string: nothing makes `r` exist for
`r.p`. Aliasing a whole branch, `'rhythmic 'r reqalgo` for `r.pattern/euclid`, is left for later.

## 2026-11-27 -- voices in groups: `:drums.kick` reads `:drums`, then the shared keys

A voice's name may have dots, `:drums.kick`: it is in the group `:drums`, and its chain is
`[drums.kick drums tctx …]`, so a key written once for `:drums` reaches every voice of the group, and one
for the kick overrides it. The namespace of the key is the path (a Clojure keyword with dots in the
namespace and one slash, which round-trips); `IdName` takes the dotted id, `tctx-scopes` makes a view for
each level, `T@`, the inputs of a word voice and their watch fall back through the groups, and the
settings window has a section for the group and one for each of its voices. Writing a group nested in an
`@{ }` was already stored this way. Nothing about a voice's id changes for the engine: `:drums.kick` is a
keyword like `:bass`.

## 2026-11-26 -- one settings window for the shared tctx and every voice's scope

`:tctx gui` and a word voice's `:bass gui` were two windows over what is now one table. They are one
window: the shared keys first, then a section for each voice that has keys of its own (its inputs in
the order of the word, then the rest by name), a key shown without the voice's name. An input is a slider
in the range of its spec (a store is checked, a refusal shown); another key a free slider with the zoom
buttons; a `reset` button on a key that is not an input takes it out of the scope (`T_`), so the voice
reads the shared one again (an input has none: the word needs a value). `:bass gui` opens the window
scrolled to that voice's section. `musics.gui.params` and its algo grouping are gone; the algo is no
longer named in the window.

## 2026-11-27 -- seeds for random keys: `:seed`, `:bass/seed`, `:none`, and the session's

The random words drew from one global stream, so a voice's values depended on how many draws another
voice had made and on the order the sender thread read them: a seed did not repeat a piece with two voices
(`scoped-tctx.md`, section 8). A computed key now draws from an RNG of its own, seeded from the seed in
force, the key it is stored under and the beat (`musics.mu.seeding`, bound as `rng/*rng*` around the
function of the key), so a draw is a function of those and nothing else. A key written at the shared level
is the same draw for every voice at a beat (the key has no voice in it); one written in a voice's scope
(`:bass/r`) has the voice in its name, so it is the voice's own. The seed is a tctx key: `:seed`,
`:bass/seed`, `:drums/seed` for a group, nearest first; a number, or `:none` for the clock. With none
written the session's seed is used, the shared RNG's, drawn from the clock at start and shown in the
banner; `N rng/seed` sets it. Chosen over modes (`:piece`, `:voice`, `:key`, `:voice-key`): once a draw is a
function of the beat there is no stream to share, and who shares a key is where it is written. Left as
they were: the random words outside a key (the shared stream), and the notation's shuffle, choose and
alternate, which use the session seed and not `:seed`. `N rng/seed` and `:seed` are two ways to set a
seed (the session's and the keys'), not one: `rng/seed` is a word of the algo namespace and cannot reach
the tctx; `:seed` wins for the keys.

**2026-11-28 — A setting that changes while a voice plays is written `:steps 3 5@4`, stored as a step envelope in the tctx.**
Decided against: (1) a separate word to write a curve (`>tctx`, as `>ctx` makes a `^{ }`); (2) `:steps 3 :steps 5@4` or `:steps [3 5@4]`; (3) ramps in the first slice; (4) the time counted from the piece.
Why: the tctx is a `Context` and a voice reads it through `lookup` at the onset of the leaf asking, so an `Envelope` in a key was already read at that time (tried first, in a playing source, before any syntax); only writing one was missing. `@` already counts whole notes in a context (`^{ !vol:90@2 }`), so `@4` is four whole notes, `@1/4` a quarter, `@30` thirty, and a bare `4` after `@` is not a quarter note (the grammar's At fixes it). The user chose `:steps 3 5@4`: after a key and its value, points follow without repeating the key; a first value with no `@` stands at 0, the points must follow each other in time (out of order is refused, not sorted), each write replaces the whole curve. Steps by default; a ramp is the next entry. The time counts from the start of the voice that reads it, which is the onset a voice gets; a curve on the piece's clock would need the voice's start offset and is left out. A curve of a word voice's input is checked at every time either input has a point and at 0, so `onsets` at most `pulses` is kept at each beat, and a block of two curves is checked as a whole. `T@` and `:tctx R@` print a curve back as `3 5@4`; a saved session already keeps envelopes, so it round-trips; the settings window shows the value at the moment it is opened and does not edit a curve.

**2026-11-28 — A ramp in a tctx curve is `<` or `>` after a number, `:steps 3< 9@4`; a whole-number input is read rounded while it glides.**
Decided against: (1) a curve word or a `:curve` key beside the values; (2) ramping every point to the next by default; (3) rounding where the value is stored or in the lookup; (4) the other shapes (`smooth`, `ease`) in the first version.
Why: a context already writes a ramp as a mark after the value (`!vol:50< !vol:90@2`), so a value with `<` or `>` glides to the next point and means the same everywhere; `PointValue` in `mu.ebnf` takes a number, an optional mark and an optional `@time` (`3<`, `5@4`, `3@1<`; the mark's rule is `PointRamp`, as `RampMark` is the text grammar's). The point is stored with `:lin-up` or `:lin-down`, which `env-get` already interpolates exactly (the in-between of ratios is a ratio, 3/2, not 1.5). The tie between two inputs needs no new check: a linear ramp between two points keeps `a <= b` everywhere when it holds at every point of either, and the check already runs at those times; a rounding of both sides keeps it too. A ramp must glide to something, so the last point may not carry a mark, and a later point needs its time (`3< 9@4`, not `3< 9<`). Rounding is where the voice reads: `onset-source` rounds a number that is not whole for an input whose spec is `:int` (3/8 of the way from 0 to 4 reads as 2); a computed key and `T@@` get the value as it is. A word voice that is not a function of the onset reads a curve once, at its start: it is re-run on a change, not at each leaf.

**2026-11-28 — One order for the time and the ramp in a context instruction: `!vol:50@1<`, and a value with its timed ramp is `!vol:45@2<14/4:90`.**
Decided against: (1) keeping `!vol:50<@1` beside the new order; (2) `@t` at the end of the combined form, `!vol:45<14/4:90@2`; (3) a start value that is a tempo mark or a ratio.
Why: the user asked for one order, time then mark, since `!vol:45<@2` followed by a duration (`<@214/4:90`) cannot be read and `@2` after the target reads as "90 at two". `Assignment` in `musics.ebnf` is `Value At? RampMark` and `Value At? CombinedRamp` (a `Direction`, an optional curve letter, the duration, `:` and a `Target`), so a value, where it stands and the ramp from it read left to right; `!vol:50<@1` is no longer a form (it was written nowhere but the docs and tests; the importers write `!vol:mf<`). It holds for every key written `!key:value` (not `!key:`, which has its own rule, and not a bare `!mf`); the start is a number or a dynamic mark, so `!tempo:4=120<4:90` is refused, since its note value and the target's plain BPM would be two units in one instruction. The walker appends the value with the ramp's interpolation at its time and the target at that time plus the duration, held; the instruction prints back in the written order, the duration reduced (`14/4` as `7/2`). The tctx takes the same shape, `:steps 3@2<4:9`, stored as the two points and printed as them (`3@2< 9@6`).

**2026-11-28 — Edge cases of a value with its ramp: no length, a divide by 0, a name that is no dynamic mark; before its first point a curve says nothing.**
Found by trying them: `!vol:45<0:90` put the target on the start (the 45 was lost) and is refused ("a ramp needs a length above 0"); `1/0` as a duration (`!vol:45<1/0:90`, `@1/0`) threw a bare `ArithmeticException` and now says "nothing divides by 0" (`leaf-parser/parse-duration-atom`, so every duration); `!instrument:violin<4:90` parsed as a ramp of program numbers and is refused, the start being a number or a dynamic mark; the tctx's refusals name the points in the order they are written (`3@0< 9@0`). Left as it is: a curve whose first point is later says nothing before it (an `Envelope` with no point yet is skipped by the lookup), which is what a context does too and fits the chain: a voice's own curve falls back to the shared key until it starts, a shared one is missing until then. Forcing a point at 0 was rejected: it would print a value the user did not write. A ramp on a meter or an instrument number still passes where the start is a number (`!instrument:40<4:90`): not harmful, not used.

**2026-11-30 — The rows of the root and context windows are read-only; a click on one opens a small editor window for that key.**
Decided against: (1) a disabled slider for the bar (greyed, and a disabled node takes no click, so the row would not see one); (2) one editor window shared by every row; (3) keeping the click on a label as "back to the default".
Why: the windows held thirty sliders each with two zoom buttons and two bounds, which made reading the values harder than editing them. A row is now the label, the value and a marker on a bar (`ui/value-row`: a slider that is `mouse-transparent` and not focus traversable, so a click reaches the row, which opens the editor); the editor (`popup-view`) is what a row was before: the slider with its bounds and `z`/`Z`, the window's HOT/cold arm (the one flag of that window, so arming it in the root panel arms it in every editor), a `default` button (the label's old click) and Close, Esc too. There is one window per key (`:popups` of `musics.gui.state`, a renderer mounted for each in `sync-popup-windows!`, as the context windows are), opened where the click was, left where it is by a second click, closed with the window it belongs to. Dropdowns and switches stay in the row. The Settings window (the tctx) is unchanged for now; a drawn envelope, read-only in the row and draggable in the editor, is the next step.

**2026-11-30 — The L button of a window is a compact view: pressed, each row is its label and its current value, read-only; not pressed (the default), all of it.**
It hid the labels and left the bare sliders (`show-labels?`, default true), which with read-only rows meant a bar with no name. The flag is now `compact?` (default false) and `toggle-compact!`: a compact row has no bar (`ui/value-row` with `:compact? true`) and a dropdown or switch is shown as its label and its current name (`choice-control`); a click on a compact slider row still opens the editor, which is always the full slider. U, S and HOT are unchanged.

**2026-11-30 — No L button: every row of the root and context windows is read-only, dropdowns included; a click opens the window that edits it.**
Replaces the compact view of the entry above (it was one way to read the window, and the default one was now already read-only). A slider is `Label  value  ----*----`, a dropdown or a switch its label and its current name (`read-row`), and a row of several, Key's tonic and scale or Instrument and Kit, one row that opens one window for all of them (`:popups` keeps the row's keys, `popup-view` shows the slider with `z`/`Z` or the dropdown or toggle of each, with HOT, `default` for a slider and Close). The window holds nothing that can be edited in place, so it is as wide as its slider row (label 90, value 60, bar 180) and no wider. `compact?`, `toggle-compact!` and the `L` button are gone; `U`, `S` and HOT stay.

**2026-11-30 — The bar of a read-only row is 180 wide, the editor's slider stays 360.**
A bar only shows where a value stands, and with half the width the root and context windows are about 340 px plus padding and the scroll bar; the slider of the editor window is what a value is set with, so it keeps its 360 for precision.

**2026-11-30 — An editor window is showing only while `:popups` has it; the Close button hides it through the state, not only by unmounting its renderer.**
Close removed the entry from `:popups`, and `sync-popup-windows!`, a watch on the state, unmounted the window's renderer, which hides the stage. But the renderer of the window is a watch on the same state too, and the watches of an atom run in no particular order: one that ran after the unmount rendered the window again, a new stage that showed itself, so the window seemed not to close. Now the description is `:showing (contains? popups [id key])`, so a render after the close hides it whatever the order. The same ordering can happen for a context window on `unwatch`; it is not changed here.

**2026-11-30 — The root panel has no HOT/cold button: the root is always hot.**
HOT came from the original GUI's record-arm button: cold, a drag moved the preview only, hot it was written to the real Context, so values could be rehearsed before they were heard. For the root panel (the session's defaults) that is not wanted: what is moved there is heard. `hot?` in `musics.gui.state` is true for `:ROOT`, and the button is not drawn in the root window or in the editor window of one of its keys; a watched part keeps it. `U` is unchanged: it gangs a write onto every other window that is also unified (`set-param!`'s fan-out, each peer still gated by its own HOT), as the original GUI's U ganged the sliders of its voices; a test covers it. A write in a unified part's window also goes to the root's defaults when the root is unified, which can surprise.

**2026-11-30 — HOT is back on the root panel, cold at first; the HOT of an editor window overrides the window's for the keys it edits.**
Replaces the entry above that made the root always hot: HOT was how changes were collected and applied in one go (cold, a drag moves the preview; arming writes every previewed value at once), and the root lost that. The root is cold again, as every watched part is. An editor window has its own HOT (`toggle-popup-hot!`, the override kept in `:popups` and gone with the window): it shows the window's state until pressed, and then decides for the keys the window edits, so a volume can be heard at once while the rest of a cold root waits, or held back while a hot root is heard. Pressing it to hot writes the previewed values of its keys. `hot?` takes the key (`apply-param!`, `apply-combo!` ask it, and so do the peers of a unified write); the window's own flag is what `toggle-hot!` flips.

**2026-11-30 — The editor windows have no HOT/cold button; they follow the window they belong to.**
Replaces the override of the entry above (`toggle-popup-hot!` and the per-window `:hot?` in `:popups` are gone, `hot?` is the window's flag again). A second arm on every small window made the state of a key depend on two buttons, and the one that mattered was the window's, where the user collects and applies changes. What is moved in an editor window is written when its window is hot and kept as a preview while it is cold, as before the editor windows existed; arming the window writes it with the rest.

**2026-12-01 — The editor windows are utility stages that cannot be resized: no hide and no resize buttons.**
A small window that holds one row's controls has nothing to hide or enlarge; it is closed with `Close`, Esc or its close button. `:style :utility` (JavaFX's utility decoration: a close button only) and `:resizable false` on its stage. The style is fixed when the stage is created, which is when the window opens; how a window manager draws a utility window is its own business (some still draw a minimize button), the code asks for the least.

**2026-12-01 — An editor window has one zoom button: Z goes in three times, the fourth click is the whole range.**
It had `z` (in, up to four steps, stopping at the floor) and `Z` (one step back). With two buttons, reaching the whole range again took as many clicks as were made, and a fifth `z` did nothing. `zoom-cycle!` (`musics.gui.state`) calls `zoom!` for the first three clicks and clears the zoom on the fourth; a range already at `zoom!`'s floor is cleared at once, so a click always does something. `zoom-out!` and the `:zoom`/`:zoom-out` events are gone from the windows (the Settings window has its own buttons, unchanged).

**2026-12-01 — Z is a cycle of four fixed views (whole, a half, a quarter, an eighth), not repeated halving that stops at a floor.**
The first version called `zoom!` three times and cleared on the fourth. `zoom!` halved around the value by the nearer end and stopped under a floor (a sixteenth of the range), and the cycle took a stop as "back to the whole": so on a key where the second halving was under the floor (humanization) Z went in, out, in, out, and on a value at an end of its range (swing at 0.5..0.75) or past it (tempo 20 of 30..300) it never zoomed at all. `zoom-cycle!` now keeps a level 0..3 per key and window and sets the view to the range divided by 2^level, around the value and slid back inside the range, so every click changes the view and the fourth is the whole range, whatever the value is. `zoom!`, `:zoom-steps` and the use of `:zoom-floor` are gone from the windows (the floor stays in the specs).

**2026-12-01 — A value that changes over time is drawn in its row, read-only: a line from point to point with a dot on each.**
Step one of showing envelopes (editing by dragging the points is the next). `musics.gui.envelope` turns the points of an `Envelope` into data, no JavaFX: the line is what the engine reads (a step flat to the next point then a jump, a linear ramp straight, the eases sampled with `context/easing` itself, the last value held), the bounds are the key's range or the points' with a tenth to spare, and `layout` gives pixels with a higher value higher; `ui/envelope-view` draws it as a pane of one polyline and a circle for each point, 180 wide as the bar, mouse-transparent so a click still reaches the row and opens the editor. A watched part reads, when it is watched, the keys whose own envelope has two or more numeric points (`:envelopes` in its entry; the root's values are bare, so it has none); the row of such a key is the label, `first→last` and the drawing instead of the bar. The Settings window draws a tctx curve beside its text. Not yet: the editor window is still the slider, which writes the one value at the last point of the envelope (as it always did), and a part's drawing is read when it is watched, not refreshed when its music is edited.

**2026-12-01 — A curve of a watched part is edited by dragging its points in the editor window.**
The editor window of a key that changes over time shows `ui/envelope-editor` (600 by 240, a grid with a line for each whole note and each quarter of the range, the line, a dot for each point, the selected one filled) in place of the slider; the maths is pure data in `musics.gui.envelope` (`unlayout`, `move-point`, `insert-point`, `remove-point`, `set-shape`) and the state functions `env-move!`, `env-add!`, `env-remove!`, `env-shape!` write the preview `[:watched id :envelopes key]` and, while the window is hot, a new `Envelope` of the points into the Context (an edit while cold is written by arming). Choices: a time span fixed when the window opens (the points doubled, four whole notes at least), or the picture would move under the pointer as the last point is dragged; times snap to 1/16, whole numbers where the key's range is, two decimals otherwise, and a point stays a grid away from its neighbours, so the points stay in time order; the first point at 0 stays at 0; a new point takes the shape of the one before it; a curve is never cut to one point (`delete point` stops at two); a pointer's place is found with the dot's parent's coordinates, since a drag belongs to the dot it began on. Found on the way: arming a window wrote every watched value as one value at its last point, which for a key with a curve overwrote the end of it with the value at time 0; a curve is now written as itself. Not yet: the Settings window's tctx curves (they go through the checks of the tie between inputs, the next step), exact values by typing, ganging a curve with `U`, a curve whose edit is saved back into the part's text (an edit is to the Context, as a slider's is), and a longer span than the one the window opened with.

**2026-12-01 — A tctx curve is edited in the Settings window, under its row, with the checks of a write.**
`ui/envelope-panel` (the label, the drawing to drag, the shape buttons and `delete point`) is shared with the part windows. In the Settings window a click on the drawing of a curve opens the editor under its row (`::edit-curve`; the same click closes it, one editor at a time); the points are moved, added, removed and given a shape with the pure functions of `musics.gui.envelope` and every change is written with `store!`: through the spec of an input (`inputs/put!`), so a point out of its range or one that breaks the tie between two inputs is refused, the window shows why (`:message`) and the curve stays as it was, and for a shared key through `tctx!`. The editor's range is the input's spec, else the values' with half their spread to spare (`free-range`); its span is fixed while it is open, as the part windows' is. Only the shapes the text can write are offered, `step` and a ramp (`tctx-shapes`): a smooth or an ease curve would be stored and played but printed back as a step by `T@` and `:tctx R@`, which would lose it. Whole numbers when the input is `:int` or every value is. The handler takes an optional `:at [x y]` in an event in place of the mouse, which is how it is tested without a window.

**2026-12-01 — The editor of a tctx curve is a small window of its own, not a panel under the row.**
Replaces the placement of the entry above (the editor, its checks and its shapes are as they were). The Settings window has a second renderer on its state, `popup-view`: a utility stage that cannot be resized, showing while `:editing` is in the state, at the screen position of the click (`:pos`), with the editor, the message of a refused write and Close (Esc too). Closing is a change of the state (`::edit-close`), so the window hides itself whatever the order of the state's watches, as the part windows' editors do; a click on the drawing of another curve changes the key being edited, and a click on the same one leaves it. `close!` unmounts both renderers.

**2026-12-01 — The windows' contents are built in `musics.gui.views`, which does not load cljfx.api; `musics.gui.core` only puts them on the screen.**
CI failed on the GUI merge with "Unable to open DISPLAY": two new test namespaces required `musics.gui.core`, and loading cljfx.api opens the JavaFX toolkit, which needs a display (the machine the tests were written on has one, the CI has none; the Settings window's namespace had already been written around this, loading cljfx when its window opens). The rows of the root and context windows, the editor window of a row (`popup-stage`), the editor of a curve and the group buttons moved to `musics.gui.views`, which requires only `musics.gui.components`, `state`, `envelope` and `theme`; `core` wraps `popup-stage` in `show-on-top` and mounts the renderers. The tests read the views as data; the whole suite is run with `DISPLAY` unset before a push now, which is what the CI does.

**2026-12-01 — Drum patterns are data in `musics.pattern`: a pattern holds tracks, a track is a drum and a string of cells.**
Decided against: (1) a track holding patterns (the DAW way): a track here is one drum, and the grid of tracks is the pattern, as on a drum machine or in a tracker, so several patterns one after another would be a song, later; (2) a bit array for the cells: five states (`.` off, `x` hit, `>` accent, `^` marcato, `-` ghost) do not fit one bit, and an accent belongs to the stroke, so a track holds a string with one character for each cell, which is both the array and the grid as it is written; (3) one layered seq for the whole pattern (`x16\kick,hhc`), in which a column cannot have an accented kick and a plain hat. Cells are sixteenth notes, `16 * num/den` to a measure (16 in 4/4, 14 in 7/8; a meter that does not fall on a sixteenth is refused), 4 measures by default. A track is `{:kind :drum :program 36 :values "x..."}`, only drums so far; a drum is given by key or name (`resolve-drum`). A grid is shown from the top by family (cymbals, hi-hats, percussion, toms, snares, kicks) and the higher key first. The bit planes are a view of a track, not what it is: `plane`/`hits-plane` give one bit for each cell, the first cell the highest bit, as a `BigInteger` (Clojure's bit operations do not take a `BigInt`, so any width goes through the Java methods), so a measure of 4/4 reads as four hex digits (`8888` for four on the floor). Everything is a value: a function returns the pattern changed. Not yet: the text of a pattern for the notation and its reading back, the levels of the rows, words in mu, the window.

**2026-12-01 — A pattern is a part of the repo, a `:PATTERN` node the engine reads cell by cell, and it plays once.**
`d/pattern-node` keeps the grid as it is (the pattern map of `musics.pattern` plus `:id`, `:context`, `:duration` of one pass; the meter as plain `{:num :den}`), so a pattern is stored, named, saved (`persist`) and changed like any part, and nothing is expanded or read back from notation. `events` walks it through `pattern/->part`: a `:PAR` with the pattern's meter in its own context, one voice per track, each an Iterator of a sequence of sixteenths (a hit a Drum with the dynamic of its cell, a run of off cells one Rest), so the context chain, the swing and the accents of the drum code apply unchanged and the rows are layers that each keep their own dynamic. Decided against: expanding a pattern to notation (`{ [kick: x16\kick-> …] }`) on storing, which loses the grid and needs a check on reading back that a part is on the grid; and a second store beside the repo. A text form is still wanted for `.mus` files, as a convenience, not as the way a pattern plays. A pattern plays once, as any part does, and a repeat around it (`repeat`, `[~]`) is the only way to repeat it, so it nests like any repeat; it has no repeat count of its own (a `:times` was built and dropped 2026-12-02 at the user's word). (First built to repeat for ever, from a "yes" to an either/or question; the user corrected it 2026-12-02: that went against the plan to loop with `[~]`.)

**2026-12-02 — `musics.matrix`: the matrix of rows in use for editing, a `byte[][]` with time first for playing.**
The matrix is a sorted map from a row's number (a drum's MIDI key) to a `byte[length]` of cell codes, only the rows in use; `set-cell` copies the one row it changes, `same?` compares by content (an array is not `=`). A cell is a code whose volume offset is in a table passed to `realise` (`drum-dynamics`: 1 hit +0, 2 accent +5, 3 marcato +10, 4 ghost -20), so a cell may be any number. `realise` turns it over: a `byte[][]` of one entry per step, each `[sound dynamic …]` for what sounds there (the row's number and the offset, so the engine decodes nothing), every empty step the one shared `silence` array; two passes (count, fill). Chosen over a full matrix of every drum (`byte[47][T]`): the realised form is the same, the full one needs a fixed key range and 16 times the cells for a few drums. Chosen over a flat CSR of offsets and packed pairs (a tenth of the bytes): the nested arrays are plainer, need no packing and no range, and 5 KB for 1024 steps is no cost; the flat form can replace it behind `sounds`/`sound-at`/`dynamic-at`. Not yet wired into `events`, which still reads a `:PATTERN` through `pattern/->part`.

**2026-12-02 — `events` plays a `:PATTERN` from its realised matrix, a step at a time, not as one voice for each track.**
`walk-pattern` realises the pattern (`matrix/from-pattern`, `matrix/realise`) and walks the `byte[][]`: the sounds of a step are fired together (`fire-together`: all but the last as events at the moment, the last as `fire`, which moves the voice on by a sixteenth), a run of empty steps is one Rest, and it plays once, a repeat around it going round again. The pattern's meter is put in the chain, so bars and accents work as for any part. This replaces `pattern/->part` (a `:PAR` of an Iterator for each track), removed: it made a voice, a stream and a merge for each drum, and the per-step read of the realised form needs none of that. The voice's algorithm (`apply-wall`) is applied to the sounds of a step as one list. Layers are still the rows: each sound keeps its own dynamic.

**2026-12-02 — `musics.matrix` is only the realised form; the matrix type is removed.**
The matrix of rows in use (a map of `byte[]` rows, `set-cell`, `same?`, `trim`, `from-pattern`) held what a pattern's tracks already hold: a drum's key and one symbol for each step (a character against a code), so it was a second copy of the authoring form, converted on every play, and its numeric cells were used by nothing. Removed at the user's question. `musics.matrix/realise` now reads a pattern's tracks directly into the `byte[][]` with time first (`[key dynamic …]` for each step, the dynamic offset from `pattern/cell-dynamic`, empty steps the one shared `silence`); `sounds`, `sound-at`, `dynamic-at`, `step` and `steps` read it. A cell that is a number, for something other than drums, would be a new need to design for then, not a thing to keep ready.

**2026-12-02 — The cells of a pattern are a ladder of four levels, written relative to the default volume.**
The offsets of the articulations (`>` +5, `^` +10, `-` -20) were small and nearly equal steps on whatever volume the context had (default 50, a velocity is the volume times 1.27), so what a cell sounded at depended on a number the pattern does not hold, and an accent was hardly an accent. A drum-pattern book fixes four levels (100, 75, 50, 25 %). `pattern/cell-level` now is `- 30, x 50, > 70, ^ 90` (MIDI velocities 38, 64, 89, 114 at the default volume, steps of about 25), and `cell-dynamic`, what a cell adds, is each level less the default volume (-20, 0, +20, +40), read from the quantity's default, not a literal 50. Chosen over: fixed velocities (the drums would ignore the part's volume, a fade or `!vol` on the part would not touch them), and percentages of the volume (the drum resolver adds, it does not scale). The shape stays an offset, so the part's volume and a crescendo still move the pattern, and with an unchanged context a cell is exactly its level. The articulations of the notation are unchanged (`articulations` is not touched). Tune the four numbers by ear.

**2026-12-02 — The pattern words (`musics.grid`): `grid`, `track`, `cell`, `untrack`, `hex`; a pattern is a Material of one `:PATTERN` node.**
A pattern on mu's stack is a `Material` whose repo holds its one node, so `R!`, `R@`, `->` and `times` work on it as on any part; the words change that node (the id stays, so storing again replaces it) and return the Material. Ids are `:pat1 …` (`builder/id-prefixes` has `:PATTERN "pat"`, counted as the other auto ids). `track` takes cells for one measure, or for any length that goes into the pattern evenly, and goes round (`x...` over 4 measures); spaces and `|` in the string are for reading. Words that read a seq's elements (`length`, `nth`, …) do not know a pattern yet. A pattern has no text form, so a repeat of one is built natively (`mt/repeat-pattern`, the Iterator holding the node inline) and stored as the Iterator itself, not wrapped in a seq as a bare repeat otherwise is (a seq goes through text and back); a pattern inside a seq literal is not possible until the text form is: that is the next piece, with `adopt` taught not to give a childless node a `:children`.

**2026-12-02 — A pattern is written `X{ … }` and a track `X[ … ]`: a container of tracks, as `{ }` is of parts.**
Replaces the pattern words as the way to write one (the words stay for building step by step), and the `:tracks` map of the pattern node. The pattern node is a `:PATTERN` container: `:children` are tracks (`{:type :TRACK :program :values}` written out, or the id of a stored `:TRACK`), `:meter` {:num :den} only when written, `:length` in cells. `X[ kick x... ]` is a registered `:TRACK` (a container with no children and its `:program` and `:values`), so a track is stored, named, used as `:id` in a pattern and played alone (as a pattern of one), as the rest are; ids in `:children` also give `reachable`, `usages` and `forget` for free. Grammar (`musics.ebnf`): `Pattern`, `Track`, `PatternMeter`, `PatternMeasures`, `DrumRef` (a name or a key), `Cells` (`[.x>^|-]+`); the walker builds them with `push-container`/`pop-container` like any container and checks the lengths at the close (`finish-pattern`). User's choices: the number of measures is optional (a track of one measure goes round it when written), the meter is not needed and the lengths of the tracks must all agree (checked), the id is optional, a drum may be a number. With no meter the cells of a measure are 16 (4/4), and a length that is not a whole number of them is an error telling to write the meter (a length does not say the meter: 12 cells are 3/4 or 6/8). Cells: `|` between measures is for the eye and dropped. `show` prints the literal, so a pattern now reads back from its own text: it can sit in a seq, be repeated through the text route, and be saved; the special repeat for patterns (`repeat-pattern`) and the grid picture of `pattern/text` are removed. Drums are shown by their short names (`bd1`, `sna`), which read back.

**2026-12-02 — Auto ids of patterns and tracks are `pat1 …` and `tr1 …`, from the one table of prefixes.**
`builder/id-prefixes` (`:SEQ "s" :PAR "p" :CONTEXT "c" :DATA "d"`) gained `:PATTERN "pat"` and `:TRACK "tr"`; the ids the walker gives an unnamed `X{ }` and `X[ ]`, the counters kept in the session (`spend-auto-ids!` reads the prefix back to a type) and the pattern word `grid` all use it. Two other places kept their own copy of the table and are now built from it: `print/auto-id?` (an auto id is not shown as a name) and `complete/auto-id?` (not offered as one of the user's names; it would have taken `:pattern1` for the prefix of a type it did not know). A name written (`beat:`) stays a name.

## 2026-12-02: drum short names read the official name backwards

A short name is the official name read from the most significant word to the least, as French puts the
noun first: "Acoustic Bass Drum" is drum, bass, acoustic, `dba`; "Closed Hi-Hat" is `hhc`; "Low Floor
Tom" is `tfl`. The head noun is one or two letters (`d` drum, `t` tom, `hh` hi-hat, `cy` cymbal), each
qualifier one letter that has only to be unique within its instrument, a digit last (`db1`, `cyc1`).
So the names sort by instrument (`cyc1 cyc2 cych cyr1 cyr2 cys`), and the pattern window (changed 2026-12-03)
lists its drums, and its rows, in the order of their MIDI keys, named in full. The old short names (`bd1`, `ttfl`, `cr1`, `chn`…) are not kept as
aliases: one name for each drum. The aliases of the kit (`kick`, `snare`, `crash`, `hihat`…) stay.
`cyc` is a start of three names (`cyc1`, `cyc2`, `cych`), refused as ambiguous.
Decided against: the earlier lists (`bd1`, `hhc`… by the usual sampler habit) as not sorting by
instrument, and a family-and-pitch order of the rows, and then an alphabetical one, both replaced by MIDI order.

## 2026-12-03: the pattern window's playhead follows the engine, not a clock of its own

A pattern's walk puts a `:cell` event before each step (an empty step is a rest of its own sixteenth),
and the engine reports it as it comes due (`musics.engine/on-cell`, the moment in `:at`). The window
shows each reported cell once the audio latency has passed.
Decided against: computing the cell from the start time and the tempo, which shifted the beginning when
the tempo changed while playing (the engine's events change at their own boundaries, and a run of empty
steps was one long rest that no change could reach).

## 2026-12-03: a pattern played from the window joins on the bar

Play in the pattern window starts at once when the window plays nothing, else on the next bar line of
its earliest playing pattern, counted from the last cell the engine reached (`patterns/next-bar`), so
patterns added one at a time stay in step (they share the window's tempo). Patterns played from mu
are not looked at.
Decided against (for now): a "Play all" button over ticked patterns, which starts them together but
makes adding one restart them all.

## 2026-12-09: `r1*4` is `R1*4`

A duration's factor took only a ratio (`c8*2/3`), so `r1*4` was refused while `R1*4` worked, and mu printed
`R1*4` as `r1*4/1`. `DurationRatio` now also takes a whole number (`*4` is `*4/1`; `c4*2` is a half note).
On a rest a whole factor reads as `R` does: the length is `value * n`, and the next note keeps the duration
it had before the rest (`walker/whole-factor?`), where `c8*2/3 d e` goes on as a triplet. A ratio factor
on a rest still carries on, as on a note.
Left out: `r*4` (a bar of the meter times n), which stays `R*4`'s; a lowercase rest has no meter to read.

## 2026-12-10: joining is a `+` in front: `+>` and `+|>`

The play signs now pair up: `-` replaces what plays, `+` joins it, a `|` in the middle waits for the
boundary, so `->` `-|>` `+>` `+|>`. `->+` and `-|>+` stay as the same words under their older names, and
`>+` / `>>+` / `.>+` / `.>>+` (not words, they say what replaced them) now point at `+>` and `+|>`.
Decided against: `=>` for playing (`=` is already the equality word and says nothing of playing), and a bare
`>` / `>>` (`>` is greater-than, `>>` and `>+` are old signs that explain themselves). `->>` for joining,
after the shell's `>>` that appends, would also have worked; `+` says "add" without that background.

## 2026-12-12: `( )` is a list inside data

`'[(/8 /4)(/8 /8 /8)(/4 /8)]` reads as `'[ '[/8 /4] '[/8 /8 /8] '[/4 /8] ]`, with no space needed between
groups. Not added: a name inside the brackets (`'[durations: …]`), since `'durations '[…] :=` already names
data, and a literal that binds a name would be the one literal doing what `:=` is for.

## 2026-12-13: microtones are `%` after a note, and a fractional number is a note

The notation chosen for pitches between the keys (plan: `doc/md/why/microtones.md`): `c%25`, a percent
of a semitone (so the 25 is the cents, and 60.25 the MIDI number), and a fractional number as a note,
`60.25/4`, for what the algorithms give. Decided against: `c+25` / `d-14` (a `-` after a note is an
articulation, and a digit after the pitch would run into the duration) and quarter-tone accidental signs
(`#` and `&` are taken; cents say every tuning). A bare *whole* number is not a note in a seq
(`[1 2 3]` keeps its "numbers in a list are data" refusal, and `[3/2 ( … )]` its tuplet check), so the
decimal point is what makes a number a note. A `%n` offset belongs to its note: the relative chain goes on
from the letter. Played, the notes of one bend share a channel, each other bend takes one (a pitch bend is
per channel), and the bend range is sent (RPN 0, ±2) before the first bend on a channel, live and in files.

## 2026-12-13: degrees are numbers in `S[ … ]`, given a pitch by the scale in force

A degree is a step of a scale, not a pitch: `S[1 3 5]` takes its pitches from the key in force where it
plays. The note keeps its degrees and the key it was read under, and `rekey` moves it to the playing key,
as it does a letter's implied accidental. Decided against: `$1` among note names (a second spelling, and
`$` already means the segno, a local and a pitch-class set); `$[ … ]` (taken by pitch-class sets); a wall
function for the scale (a voice has one wall slot, which live voices use); counting from 0; and an
`S[ ]` beside notes in one `[ ]` (a seq is one or the other). A `[ ]` of `S[ ]` seqs is read: words
that gather, repeat or wrap music write one, and refusing `S[ ]` inside any `[ ]` broke them.

## 2026-12-13: a tuning is a table of twelve keys, applied to the MIDI number as it plays

`!tuning:` gives the twelve keys their pitches; notes, words and printing stay in 12-note numbers,
and everything that sounds goes through one lookup. The table starts on the key's tonic (realistic
instruments fix it; `!tuning:just.C` does too). Decided against: a chain tuning <- scale <- key in
the domain, with each note keeping its spelling so that `c#` and `d&` could differ (every word and
importer would carry it); a tuned key stored in the context (a tuning and a key are set in different
places and inherit apart). The cost: `c#` is `d&`. A scale of fewer than twelve pitches is laid on
the keys (a key left out plays the one below, rather than falling silent or failing); of more than
twelve, only a choice of twelve, as more keys to the octave would leave note names meaningless.

## 2026-12-13: `!a4:` sets the frequency of A over the tuning's own

440 unless a tuning fixes another (a `.kbm`), and a written `!a4:` over both. For a `.kbm` tuning
its A then sounds at exactly that; for the others the equal grid moves, as their tonic stands on it
(making their A exact would move the tonic with the key). Decided against: `!a4:` as a ratio to a
`.kbm`'s own frequency (`!a4:432` would not give 432).

## 2026-12-13: reverb is controller 91, sent only when it is not the synth's own

The default of `Reverb` is 40/127, what Gervill applies unasked (measured), and nothing is sent at
that value, so music that says nothing sounds as before and MIDI files gain no messages. A channel
remembers what it was given away from its default (reverb, bend) and gets the default back when it
next carries a timbre without it: a freed channel kept its bend before this.

## 2026-12-14: a tuning retunes its channel (MTS octave tuning), bend only for the rest

A bend is one per channel, so every distinct offset of a tuning took a channel, and four
instruments in just intonation ran out. The octave tuning message holds the twelve offsets of a
channel, up to 100 cents each; pitch bend stays for cents on a note and for what does not fit. The
non-real-time form (7E), measured: it leaves sounding notes alone, the real-time one retunes them.
Every channel is set back to equal temperament on connect, for a synth that stays running.
Decided against, for now: a switch to send tunings as bend for synths without the message.

## 2026-12-14: a shared key is released by its last holder

Voices of one timbre share a channel, and a note-off there releases every note of its key, so a
unison was cut off by the shorter part. The engine counts held notes and sends the note-off when
none is left; render drops the earlier note-offs of overlapping notes. The shorter note therefore
sounds as long as the longer one. Decided against: a channel for the second note of a unison.
The same change releases a tied note live, which was skipped for being marked tied.

## 2026-12-14: one channel per part

A part has a MIDI channel of its own while one is free and keeps it until its voice ends; parts
share only when none is. Sharing equal timbres made every new per-channel setting one more way to
split them, and a swell or a pedal would have needed rules of their own. Channel 0 is the
keyboard's. Decided against: see `channel-assignment.md`.

## 2026-12-14: chorus, as reverb is

`!Chorus:` 0 to 1, controller 93, per note like `!Reverb:`, the drum channel included. Default 0:
measured, unsent and 0 render the same on Gervill and FluidSynth, so nothing is sent unless asked.

## 2026-12-14: vibrato yes, brightness and envelope controllers no

`!Vibrato:` is controller 1, which both synths answer to. Controllers 71 to 75 (resonance,
release, attack, brightness, decay) and 77 change the sound on Gervill and not at all on
FluidSynth with the same soundfont, measured from rendered files: not added.

## 2026-12-14: swells: `!Expression:` and `\swell`

`cresc` and `!vol<` set each note's velocity, so a held note could not grow. Both of: a ramp on
`!Expression:` (controller 11) followed while notes sound, and a `\swell` mark that shapes one note
(half to full and back) on top of it. Needs the part's own channel. A mark anywhere on a tie
shapes the whole of it (a tie is one note to the ear). The walk finds the run among a sequence's
children (`events/swell-ties`), since a note resolved by itself cannot know how long it is held;
so nothing is stored on the material, and a tie across containers or from a live word voice, which
gives a leaf at a time, is not followed.

## 2026-12-14: a tuning may be one fifth; spelling decides the pitch

`pythagorean`, `meantone` and `Nedo` are a fifth, not a table: a note sounds `k` fifths from the
tonic, `k` from its spelling. A 12-key table (what these two were) is right for a keyboard of the
period and wrong for the written music, which was chosen: an A& written sounds as an A&, and the
keyboard's "wolf" is still there by writing G#. One formula gives every equal division, so no
notation for scales or step sizes was needed. Weighed and left: scales as named gaps (small,
large ...) resolved by each tuning; needed only for more than twelve pitches chosen from a table.

The spelling comes from the note's written text, else the key (as printing spells). Each note's
channel takes the twelve-key table with its own spellings in it; two spellings of a key at once
differ by bend, on a second channel. `just` and `.scl` stay tables.

## 2026-12-15: steps of a division are `^` and `_`

Names for the notes of a division that the chain of fifths cannot reach (24edo's quarter tones)
needed a sign. Weighed: more `#` and `&` meaning one step (rejected: they already mean the
chromatic semitone, seven fifths, and in 31edo or 24edo a semitone is not one step); `+` and `-`
(`-` opens the articulations `--`, `-.`, `->`, so `c--` would be tenuto or two steps; the
articulations were kept); `-d` before the letter (works, set aside); `v` (volume); arrows and
HEJI or sagittal signs (not ASCII). `^` and `_` are free after a note: an articulation takes them
only behind its `-`. A step is `1200 / n` cents, counted from the spelled note, so a note takes an
accidental or steps, never both, and a tuning that has no steps (meantone, pythagorean, just, a
table) refuses them. `8edo` stays refused: its letters would need a rule of their own.

## 2026-12-15: a Scala file is a scale of a key

A `.scl` file is a list of pitches above a 1/1: as a tuning it is laid on the twelve keys, as a
scale it is what a key walks. So `D.slendro` finds `slendro.scl` when the name is none of the
semitone scales of `scale-steps`, and the key holds the cents (`:scale :cents`), its pitches the
exact ratios of semitones, so degrees, `S[ ]`, `scale` and `degrees` work unchanged. The scale has
no letters (an implied accidental is 0, no diatonic step), whatever its number of pitches; a scale
of seven pitches is not read as a diatonic one. A tuning still takes 1 to 12 pitches, a scale as
many as the file has. Added with it: `salinas`, `zarlino`, `silbermann` (meantones by a fraction of
the syntonic comma, one fifth each) and the 43-tone `partch` (checked: its ratios are in order and
each has its octave complement). Left out: Nedo as a scale (a mode must start with a letter),
a 22-shruti list (the lists in use differ and none could be checked), Bohlen-Pierce (its period is
not the octave).

## 2026-12-16: pedal, bend, echo

The three settings a musician would expect to hear. `!Pedal:` is controller 64 read where a note or
rest starts. A pedal held over a change of chord is useless without a way to lift and press at
once, so a `!Pedal:1` **written** at a note (a point of the context at exactly its time) lifts it
and presses it 50 ms later, when the new keys are down. Weighed: a note mark of its own (a grammar
change), `!Pedal:0` then `!Pedal:1` on the next note (the chord at the change is not caught).

`!bend:` is the pitch wheel, not an addition to the pitch, so that a ramp glides a sounding note;
it adds to the bend a pitch between the keys needs, within the range of 2 semitones.

`!echo:` is done by the program, General MIDI having none (it is not called delay, which reads as a shift
in time: that is `!micro:`): the repeats strike the keys the
note took, on its channels, without claiming one, so a voice may end before its echo does. The
number of repeats and their decay are fixed until a piece wants them set. Seconds, not note
values, as the setting was declared.

## 2026-12-16: settings nothing read are gone

Removed: `!Algorithm:`, `!Form:`, `!Orchestration:`, `!QuantMode:`, `!Scale:`, `!Voice:`,
`!Width:`, `!Chord:`, `!conformity:`, `!density:`, `!quantStrength:`, `!rate:`, `!window:`, with the style
marks `!jazz`, `!latin`, `!rock`, `!classical` and `!swingFeel`, which only set `!Algorithm:`.
Playback read none. An algorithm takes density, window and rate as arguments or from the tctx
(`:density`); the key carries the scale; panning is the stereo setting. A name that is no
setting is refused (`!name:value`, `\name:value`, `!/name`), where it was kept in the context and
never read: a typo (`!Padel:1`) said nothing. Weighed: a warning, keeping values of the writer's
own; an algorithm's own values are tctx keys (`:density`), so the text needs none.

## 2026-12-16: `timing`, `humanize`, `augment`

Settings are named as musicians speak. `!micro:` (short for micro-timing) is `!timing:`,
`!humanization:` is `!humanize:`, `!durScale:` is `!augment:`; the short forms `!m:` and `!u:` are
gone, `!h:` stays. Not `!delay:` for timing: in a studio a delay is an echo.

## 2026-12-16: `!cresc`, `!dim`, `!near`, `!far` do what they say

`!cresc` and `!dim` set a fixed volume (80, 30) at once; they are now the open ramps `!vol<` and
`!vol>`. An open ramp leaves from the level in force in its own seq, where it took the outer
context's and so jumped back (`!vol:40 c !vol< d` played `d` at the outer level). With no level
after it a ramp stays flat: weighed, a default step, rejected as a level nobody wrote. `!near` and
`!far` only centred the panning; they set reverb and expression, which leave the dynamics alone.

## 2026-12-16: `\gliss` and `\port`

A glissando is heard in steps, so it is expanded into notes as an ornament is; a portamento is a
continuous slide, so it is the pitch bend. Both take their length from the note they are on and
need the next note, which `musics.events` hands them (`:slide-to`). The bend range went from 2 to
24 semitones for it (a step of the 14 bits is under a third of a cent); `!bend:` keeps its own
limit of 2. Weighed: MIDI's portamento controllers (5, 65, 84), not measured on either synth; a
channel for each note of a chord whose notes move unalike, not built. `\gliss:key` and `\port:1`
parse as modifiers, not by a rule of their own: keeping `Modifier` from reading them shifted the
grammar's choice between `D4` as an octave and as a quarter note before a modifier.

## 2026-12-16: a digit after a capital is its octave

`D4` is D in octave 4, as long as the note before it, never a quarter-note D. The grammar allowed
both readings and the parser's choice decided, which a change elsewhere could flip. `Pitch` now
takes a capital without an octave only where no lone 1-8 follows. The same way `type` of a data
list is no single note letter, so `'[C D E]` is three pitches. A quarter-note C without an octave
is not written `C4`: give the octave (`C4/4`).

## 2026-12-16: the other pedals and the sound controls

`!Sostenuto:` (66), `!Soft:` (67) and `!Brightness:`, `!Resonance:`, `!Attack:`, `!Decay:`,
`!Release:` (74, 71, 73, 75, 72). Sostenuto holds what is down when it goes down, so like a pedal
change it is pressed 50 ms after the note it is written on. All but sostenuto do nothing on
Fluidsynth (measured from rendered files); they were left out for that before, and are in now:
Gervill is the synth designed for, and a difference between the two is accepted.

The run of a glissando takes the last quarter of the note, as a portamento does (`\gliss:1` all of
it): spread over the whole note, the steps of a long one were too slow to hear as a slide. A fixed
speed for each step was the other way; it would not fit a wide slide on a short note.

A portamento's target is held, not struck: a new attack after the slide was heard as a break,
on a violin above all. The note slid from is tied into it and the bend stays where it arrived.

## 2026-12-17: the loop word is `~`

`[~]` became `~`, the sign the text already uses for endless (`repeat ~ [ … ]`), and one
bracket sign fewer. A tie stays glued to its note (`c4~`); a `~` standing apart is read only
outside brackets, where it is the loop, and in `repeat ~`, so it can't slip into a seq. The one
catch: `c4 ~` at the top level loops the note. The older entries keep the old spelling.

## 2026-12-17: `pivot`, and `!` for settings

A piece written as sections of parts can only be addressed by section. `pivot` turns it, so `@`
picks a line, and `!` writes settings into each named part of what it is given. The named parts are
the cells: settings live in them, so nothing has to move when the grid is turned, and there is no
matrix type, no row or column context and no new text. The price is that one setting can't span a
line (a crescendo over three sections is written part by part), and the last write wins rather than
a line over a section. `with` stays as the default that a part's own setting beats.

## 2026-12-17: why parsing a large file is slow, and the heap limit

Parsing the Josquin mass (44,000 characters) allocates 12.6 GB, about 0.7 MB for every note, and
under ZGC's 8 GB limit the collector falls behind: 18-24 s, against 6-7 s with G1 or the parallel
collector (which allocate 8 GB, ZGC having no compressed pointers). The top-level rule (`MuItem`, 30
alternatives) is not the cause: each alternative costs the same, and all together about a quarter
more. The heap may now grow to half the memory; a whole load is steadier (38 s at best, 49-53 s
before) but not faster at best. G1 loads in about half the time but pauses, which a sender thread
a lookahead ahead of the clock can't take, so ZGC stays. The lasting fix is a grammar that
allocates less for a note; the rules responsible are not yet found.

## 2026-12-18: the rules responsible for the parse's memory, and parsing a file in parts

Instaparse allocates about 15 KB for every rule it attempts, and for every `?` and `*`, whether the
attempt fails or not; a bare rule costs about 19 KB a token against our 690 KB a note. A note went
through some 45 attempts: `Element` tried all of its container, leaf, instruction, command and jump
rules where the first character allows one, `NoteSuffix*` tried eight alternatives after every note,
and `Note`, `Chord`, `Rest`, `Drum` were written twice, with and without a duration. First-character
lookaheads (`&#"..."`, no node in the tree), `Duration?` and an unambiguous `Sep` cut allocation by
44% (Josquin: 12.6 GB to 7.1 GB, 13.8 s to 9.9 s) and give the same tree (every repo `.mus` file
and the mass). `:optimize :memory` changes nothing. Comments in `ws` cost another 6%, but removing
the `Comment` nodes would change the tree. A new alternative needs its own first characters in its
guard.

`musics.mu.structure` reads brackets, strings and comments only (55 ms on the mass) and gives the
groups with kinds, ids and lines, and what looks wrong: brackets never closed or wrong, a string
or comment left open (errors), a movement with other parts than its neighbours (a warning). mu's
`structure` prints it. `musics.mu.grammar/parse` uses it for a text of 12,000 characters or more:
every `[ ]` group of 800 characters or more holding no other such group is parsed on its own
thread, with the rest of the text blanked (newlines kept, so every position is the one in the file),
and put into the skeleton, parsed with each group replaced by a same-length `[c   ]`. The tree is
the whole parse's, spans included (tested on every repo file); a text whose brackets don't balance,
a group that is not a Sequence where it stands (the body of `transpose`), or any failure parses
whole, so an error still reads as before. Duplicate ids are not a problem to report: a name written
again beside `\name` is how a part is named where it is used. Not done, deliberately: operating on
the structure before it is filled in (pivot's padding and `!` need the parts' lengths and first
instructions, and a placeholder node every reader would have to know), and a background `load`.
Josquin load: 38 s, then 23 s with the guards, now 18 s including 12.5 s of startup.

## 2026-12-19: locals are written with Forth's `to`

A word could name only its inputs, so a value made inside it (a pivoted piece
used several times) needed a helper word taking it as an input, or was made
again each time. `to $name` follows Forth: the value first, then the word, then
the name. A local is writable and shared with the word's quotations, so a loop
can accumulate. The `to` removed on 2026-11-24 wrote a session value under a
bare name, a second way of doing `:=`; this one takes a `$` name and writes
only a word's local.

Rejected: `'$name value :=` (the name far from where the value is made, and a
binding that looks like the global one); a new sign such as `>$name`; constant
locals only (a loop could not keep a total).

## 2026-12-19: `arrange` is a word

Giving each voice of a pivoted piece its own settings took a user definition
with a counted loop. `arrange` does it in one word. It is written in Clojure
because a `^{ }` inside `[ ]` is an instruction, not an element, so no mu word
can index it; a quotation is taken too. A bare `!` instruction counts as a
`^{ }` of its own in both, so one setting a voice needs no braces.

`^^{ … | … }` writes all the voices in one, the bars showing which settings go
together. It is a rule of `mu.ebnf`, not of the musics text: in a `.mus` file's
`^{ }` a bar has no meaning. Its own sign keeps it apart from a `[ ]` holding
a `^{ }`, which is musics text. It is held as a quotation that leaves one
`^{ }` a group.

## 2026-12-19: a rest takes a fermata

A fermata doubles a note, so a resting voice had to have its rest written twice
to stay with the others, and removing a fermata then put the voices out of
step. A rest now carries the mark itself and is held by the same factor, so a
fermata can be added or removed in every voice alike. Other marks (trills,
articulations, slurs) mean nothing on a silence and stay refused.

## 2026-12-19: `tolilypond` writes what is heard

A LilyPond file is made from the same event stream as playback and `render`,
so repeats, shuffles and algorithms are in the score as they sound. Printing
the stored music instead would keep the repeat signs, but says nothing about
material made while playing.

A note on paper needs what a sounding event has lost: the length as written,
and the marks. The stream therefore carries the leaf as written beside the
event when asked (`:written?`), and counts apart the time a fermata adds, so
the notes after it keep their place in the bar. LilyPond splits notes over bar
lines itself (`Completion_heads_engraver`), so the writer keeps no bars.

The word does not sound anything: listening is what `->` is for, and a file
should not take as long to write as the piece takes to play.

## 2026-12-20: live counterpoint is its own entry, one bar at a time

`live-bar` and `live-leaf` sit beside `counterpoint` and share its rules and
search; `counterpoint` is unchanged, because with the whole cantus it can go
back, and keeps every rule. Live, a sounded bar is fixed, so the search looks
one bar ahead over guessed cantus notes and, when nothing keeps every rule,
breaks as few as it can rather than stopping: a silent voice is worse than a
dissonance. Waiting a bar (writing bar n when n+1 is known) would break fewer,
but then the accompaniment trails the cantus.
