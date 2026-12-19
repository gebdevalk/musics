# Implementation: the Clojure beyond the basics

This is a tour of the parts of the code that use Clojure beyond what an
introductory course covers: protocols and records, multimethods, lazy
sequences threaded with continuations, threads and locks, dynamic
bindings, a stack interpreter, grammar-driven parsing, logic programming,
and the Java interop on the edges. It names the construct, shows the real
code that uses it, and says why it is used there.

It assumes you know the basics: immutable maps and vectors, `let`,
`loop`/`recur`, `reduce`, `atom`, `swap!`, destructuring, namespaces and
`require`. It is not the architecture overview (that is
[CLAUDE.md](../../CLAUDE.md) and [namespace.md](namespace.md)) and not the
reasoning behind each decision ([decisions.md](why/decisions.md)); it is
the *how it is written*. Code is given as file and function, not line
number, because lines move.

The project is Clojure 1.12 on JDK 25, built with Leiningen. Its
libraries are `instaparse` (parsing), `core.logic` (the assistant and
counterpoint), `core.async` (MIDI input), `cljfx` (the GUI), `overtone/midi-clj`
(MIDI) and JLine (the prompt).

## Contents

1. [Global state held in dynamic vars](#1-global-state-held-in-dynamic-vars)
2. [Records, protocols and the `nil` extension](#2-records-protocols-and-the-nil-extension)
3. [Records that are functions, and cycles broken at run time](#3-records-that-are-functions-and-cycles-broken-at-run-time)
4. [A view that is a `reify`, with a cache](#4-a-view-that-is-a-reify-with-a-cache)
5. [Multimethods](#5-multimethods)
6. [Lazy streams in continuation-passing style](#6-lazy-streams-in-continuation-passing-style)
7. [The sender thread](#7-the-sender-thread)
8. [Dynamic bindings, atoms and reproducible randomness](#8-dynamic-bindings-atoms-and-reproducible-randomness)
9. [A Forth in Clojure: the mu interpreter](#9-a-forth-in-clojure-the-mu-interpreter)
10. [Words found by reflection](#10-words-found-by-reflection)
11. [Grammar-driven parsing with instaparse](#11-grammar-driven-parsing-with-instaparse)
12. [Logic programming with core.logic](#12-logic-programming-with-corelogic)
13. [Watches](#13-watches)
14. [The GUI: cljfx and delayed loading](#14-the-gui-cljfx-and-delayed-loading)
15. [Java interop](#15-java-interop)
16. [Small idioms worth knowing](#16-small-idioms-worth-knowing)

---

## 1. Global state held in dynamic vars

`musics.registries` is the one file that declares the system's mutable
state. Each piece is an atom held in a **dynamic var**, declared with
`defonce` so a reload at the REPL does not throw the contents away:

```clojure
(defonce ^:dynamic *repo-registry* (atom {}))   ; id -> node: where committed music lives
```

(The real declaration carries a `:doc` map as well; `^:dynamic` is the
part that matters.)

The `^:dynamic` is not there for the program. It is there so that a test
can replace the whole store for the extent of one test, and have it come
back after, even if the test throws:

```clojure
(binding [musics.registries/*repo-registry* (atom {})] ...)
```

Two consequences show up in the code.

- **Readers are functions, not aliases.** `musics.repo/registry` is a
  function that returns the var's current value. A plain
  `(def registry reg/*repo-registry*)` would copy whatever the *root*
  binding was when the namespace loaded, and a test's `binding` would be
  silently ignored. The function dereferences the var each time it is
  called.
- **Namespaces stay at the bottom of the dependency order.**
  `musics.registries` requires nothing in the project, so `musics.repo`,
  `musics.wall` and `musics.conductor` can all require it without
  creating a cycle.

Two further forms of global state, used for different reasons:

- `defonce` on its own, as above, for state that must survive a reload.
  The mu interpreter's `state` atom is `defonce` too, so reloading
  `musics.mu.eval` does not empty the stack.
- `alter-var-root` for state that is set once at start and then read
  everywhere. `musics.engine/set-engine!` swaps the root value of
  `*engine*`: `(alter-var-root #'*engine* (constantly eng))`. Tests
  rebind it with `binding` instead.

## 2. Records, protocols and the `nil` extension

A **protocol** gives polymorphism over a *type*, where a multimethod
(section 5) gives it over any function of the arguments. The project has
one protocol, in `musics.domain.context`:

```clojure
(defprotocol ValueSource
  (sample-at [this time] "The value active at time, or nil ...")
  (shift     [this offset] "A version of this source re-based by offset ..."))
```

A *context* (a bundle of settings) maps each key to something that can
answer "what is your value at this time?". That something can be a full
`Envelope` (points in time with ramps and curves), a bare number, a
function of time, or a value computed from other keys. `extend-protocol`
covers the first, the bare values and the empty case in one place:

```clojure
(extend-protocol ValueSource
  Envelope (sample-at [env time] ...) (shift [env offset] (env-shift env offset))
  Object   (sample-at [v _time] v)    (shift [v _offset] v)
  nil      (sample-at [_ _time] nil)  (shift [_ _offset] nil))
```

Two things are worth noticing.

- **`Object` and `nil` are extended.** Anything that is not an `Envelope`
  is its own constant value, so a number or keyword stored in a context
  needs no wrapper. Extending `nil` makes "no entry" a valid source that
  answers nil, so the caller never has to test for it. The calling code
  (`ctx-value-chain`, `sample-many`) handles every shape through the same
  call.
- **Records implement the protocol inline.** `Derived` (a value computed
  from other keys) and `Generator` (a function of time) are `defrecord`s
  whose bodies list their `ValueSource` methods. Both are stored in a
  context exactly like a number, which is how a setting can be *a rule*
  rather than a value, with no special case in the code that reads it:

```clojure
(defrecord Generator [f]
  ValueSource
  (sample-at [_ time] (f time))
  (shift [_ offset] (if (zero? offset) (->Generator f) (->Generator (fn [t] (f (- t offset)))))))
```

`shift` re-bases time, so it returns a new source whose function
subtracts the offset: the function composition is how "this setting,
seen from a part that starts later" is expressed. Records are used
throughout for values the interpreter passes around (`Material`,
`Quotation`, `Mark`, `Settings`, `Curve`, `PcSet`, `Ref`...): a record
is a map with a type, so it is printable, comparable, destructurable and
dispatchable, and `instance?` tests it.

## 3. Records that are functions, and cycles broken at run time

mu's `'( 5 + )` is a **quotation**: a piece of program kept for later. In
`musics.mu.value` it is a record that also implements `clojure.lang.IFn`:

```clojure
(defrecord Quotation [body source]
  clojure.lang.IFn
  (invoke [this a]   (peek ((requiring-resolve 'musics.mu.eval/call) [a] this)))
  (invoke [this a b] (peek ((requiring-resolve 'musics.mu.eval/call) [a b] this)))
  ...
  (applyTo [this args] (peek ((requiring-resolve 'musics.mu.eval/call) (vec args) this))))
```

The point is that **a quotation can be handed to a Clojure function that
expects a function**. The algorithms in `musics.algo` are plain Clojure
functions that take a fitness function or a list of constraints; given a
quotation, they call it like any `fn`, and it runs on a small stack of
its own and returns the top.

`requiring-resolve` is there to break a dependency cycle. `musics.mu.eval`
requires `musics.mu.value` (it builds values), so `value` cannot require
`eval` at load time. `requiring-resolve` looks the function up *when it
is first called*, loading the namespace if needed. This is the standard
way to refer forward without a cycle; it costs a var lookup per call.

## 4. A view that is a `reify`, with a cache

A voice's settings live in the session's table under qualified keys
(`:bass/steps`). Reading one voice's settings means filtering that table.
`tctx-scope` in `musics.domain.context` presents the filtered result *as
if* it were a context's own atom, so the rest of the code (which
dereferences `:envelopes-atom`) does not change:

```clojure
{:envelopes-atom
 (reify clojure.lang.IDeref
   (deref [_]
     (let [m @(:envelopes-atom tctx) c @cache]
       (if (and c (identical? m (first c)))
         (second c)
         (let [view (persistent! (reduce-kv ... (transient {}) m))]
           (vreset! cache [m view])
           view)))))}
```

The pieces, in the order they matter:

- **`reify` of `clojure.lang.IDeref`** makes an object that answers `@`.
  It is a *view, not a copy*: every dereference reads the live table, so
  a setting written later is seen.
- **A cache keyed by identity.** The cache holds `[source-map view]`. The
  source map is an immutable value, so if `identical?` says it is the
  same map as last time, the table has not changed and the filtered view
  is reused. `identical?` is a pointer comparison, far cheaper than `=`
  on a big map, and exactly right here: immutability makes "same object"
  imply "same contents".
- **`volatile!`** for the cache. It needs mutation but not atomicity or
  retries: the cached pair is immutable and replaced in one write, so two
  readers racing can at worst both rebuild the view, never see a torn one.
  `volatile!` is the cheapest mutable cell. (`atom` is for state that
  several threads update and need to agree on.)
- **A transient** for building the view. `transient`, `assoc!`,
  `persistent!` build a map faster by mutating a private copy, valid
  because the transient never escapes the function.

## 5. Multimethods

Two multimethods choose by a computed value, where a protocol would not
fit because there is no single receiver type.

**Arithmetic** (`musics.arith`) dispatches on the *kinds* of both
arguments, so `+` works on number and number, list and number, music and
number, and list and list:

```clojure
(defmulti ^:private arith (fn [_op x y] [(kind x) (kind y)]))
(defmethod arith [:number :number] [op x y] (calc (:num op) x y))
(defmethod arith [:data :number]   [op x y] (through x #(calc (:num op) % y)))
(defmethod arith [:music :number]  [op x y] ((:music op) x y))
(defmethod arith :default [_ x y] (fail "needs two numbers, ..." ))
```

The dispatch value is a *vector*, which is a good fit: the table of
cases reads like a table of the combinations, a new combination is one
more `defmethod`, and `:default` is where the error message lives.

**Gathering** (`musics.mu.tools/gathered`) decides what a `( ... )` group
makes from its first element: music becomes a seq, numbers a data list,
quotations a vector of them. Its dispatch function is a `cond` and its
methods are small.

Multimethods are used sparingly. Most dispatch in this code is a `case`
on a keyword, or a `cond` on a predicate, and the line between them is
simply that a multimethod is open to extension from other files and a
`case` is not.

## 6. Lazy streams in continuation-passing style

This is the central piece of the sound side: `musics.events`. A piece of
music (a seq, a parallel, a repeat, a pattern) is performed as **a lazy,
time-ordered sequence of events**: notes, bar crossings, marks, the start
and end of voices. The consumer takes as many as it needs; nothing is
walked ahead of what is read. That is what lets an endless repeat or a
live voice be an ordinary value you can `take` from.

Walking a tree lazily has a catch: after a container's children, the walk
must continue *where the last child left off* (the time, the bar, the
position in the bar). A recursive walk that returns a plain seq loses
that state at the end of each branch. The code solves it by passing the
state forward with a **continuation** `k`:

```clojure
;; Every walk fn takes the state plus a continuation k (state -> seq of what
;; comes after) and returns a lazy seq, so a long piece never grows the
;; stack and an endless one is never walked past what is read.
(defn- branch [walk st]
  (cons (voice-event st :start)
        (lazy-seq (walk st (fn [st'] (list (voice-event st' :end)
                                           {:kind ::end :t (:t st') :state st'}))))))
```

- A function returns `(cons event (lazy-seq (...)))`: the first event
  immediately, the rest only when asked.
- `k` is "what to do with the state when I am done". A sequence calls its
  first child with a continuation that walks the second, and so on. The
  stack depth does not grow with the length of the piece because each
  step is a `lazy-seq` thunk, not a nested call.
- The state is **one plain map** threaded through (`:t`, `:onset`,
  `:bar`, `:bar-pos`, `:marks`, ...). It is immutable, so a branch cannot
  disturb its sibling, and it can be put in an event (`::end` above) and
  handed on.
- `::end` is an auto-resolved keyword (`:musics.events/end`): a sentinel
  that cannot collide with a `:kind` another namespace invents.

**Parallel parts** run as separate lazy streams that must be *merged by
time*, then continue from the stream that finishes last. `merge-branches`
does it with `letfn` for the recursive local function and `lazy-seq` so
the merge is also lazy:

```clojure
(letfn [(step [ss last-out]
          (lazy-seq
            (let [ss (mapv seq ss)
                  i  (reduce (fn [best i] (if (and (ss i) (or (nil? best) 
                                (< (:t (first (ss i))) (:t (first (ss best)))))) i best))
                             nil (range (count ss)))]
              (cond
                (nil? i) (k (merge st (select-keys last-out [:t :onset :bar :bar-pos ...])))
                (= ::end (:kind (first (ss i)))) ...
                :else (cons (first (ss i)) (step (update ss i rest) last-out))))))]
  (step (vec streams) nil))
```

Each step takes the stream whose next event is earliest (`reduce` picks
the index; ties go to the earlier branch because the comparison is
strict), emits it and recurses on the remainder. When all are exhausted,
it calls `k` with the state of the branch that ran longest. A `reduce`
over indexes with a `nil` accumulator is the idiom for "arg-min with
possible empties".

The same module computes swing (`swing-warp`) and groove as pure
functions on a note's position in its bar, folded into a `:timing` time
offset: microtiming is data on the event, not a change to the schedule.

## 7. The sender thread

`musics.engine` turns the streams into sound in real time, from one
dedicated thread. The design is small enough to read in full:

```clojure
(defn- sender-loop [eng]
  (loop []
    (let [park (locking (:lock eng)
                 (case @(:state eng)
                   :playing (let [now (System/nanoTime)]
                              (pull! eng now)         ; read each stream up to 100 ms ahead
                              (fire-due! eng now)     ; perform what is due
                              ...)
                   :paused  max-park-ns
                   (idle)))]
      (when park
        (LockSupport/parkNanos (long park))
        (recur)))))
```

- **One lock.** Every public function of the engine, and the sender,
  take `(locking (:lock eng))`, where the lock is a plain `(Object.)`
  held in the engine map. The REPL thread and the sender thread therefore
  never see each other half-way. The lock is released while the thread
  sleeps: the `locking` form computes how long to park and *returns* it,
  and the park happens outside.
- **A `PriorityQueue` with a `reify`'d `Comparator`.** Events are queued
  by time. At the same instant a note-off must come before a note-on (so
  a repeated pitch is released before it sounds again), then signals, then
  note-ons, then in scheduling order. `reify Comparator` expresses that
  ordering as three `Long/compare`s, with the type hint `^Comparator` where
  the queue is constructed so no reflection happens.
- **`LockSupport/parkNanos`** sleeps without a monitor, for at most 5 ms
  or until the next event, so the thread is both cheap when idle and
  precise when busy.
- **`compare-and-set!` to start exactly one thread.** `ensure-running!`
  flips the `:running?` atom from false to true; only the caller that wins
  starts the thread. It is a daemon thread, so it never holds the JVM
  open.
- **`bound-fn`.** `(Thread. ^Runnable (bound-fn [] (sender-loop eng)) ...)`
  carries the *calling thread's* dynamic bindings onto the new thread.
  Without `bound-fn`, a `binding`-ed `*engine*` (in a test, say) would
  revert to its root value in the sender.
- **Errors are contained.** `fire-due!` wraps each action in
  `(try ... (catch Throwable t (println ...)))`: a failing action reports
  and the loop goes on. One voice's error cannot stop the others.

State inside an engine is a map of atoms (`:streams`, `:voices`,
`:channels`, `:hushed`, ...), each written under the lock, so a plain
`atom` suffices: the lock gives the consistency, the atom gives cheap
reads for the GUI. The MIDI channel pool is an immutable map and
`swap!` is used with a function that also records its extra result in a
`volatile!` (the way to return a second value out of a `swap!`).

## 8. Dynamic bindings, atoms and reproducible randomness

Random choices (random walks, shuffles, Markov chains) must be
*repeatable* when a seed is set, and *independent between voices*: the
order in which two voices happen to be read must not change what either
draws. The code has three layers for this in `musics.algo.numeric.rng`.

1. A default generator: `default-rng`, a plain **atom** of a pure
   generator state. It is an atom rather than a dynamic var on purpose,
   so its state is visible from any thread, including the sender thread
   and core.async threads, not just the one that set it.
2. `step!`: one draw, *atomically*. The draw function is pure
   (`[rng args] -> [value rng']`); `step!` swaps the atom to the new state
   and returns just the value, so two threads never get the same draw.
3. `*rng*`, a dynamic var, **overrides** the default while it is bound.
   When a computed setting is read, mu binds `*rng*` to a generator seeded
   from the setting's key, the voice and the beat, so what that setting
   draws does not depend on which voice asks first:

```clojure
(binding [rng/*rng* r] (run))     ; in musics.mu.eval
```

The test-facing macro shows macro hygiene and `finally`:

```clojure
(defmacro with-seed [seed & body]
  `(let [old# (deref default-rng)]
     (seed! default-rng ~seed)
     (try ~@body
          (finally (reset! default-rng old#)))))
```

The `old#` is a generated symbol, so it cannot capture or shadow a name
in `body`; `~seed` and `~@body` splice the caller's forms in; the
`finally` restores the generator whatever happens, so `with-seed` nests.

The tctx's computed keys use the same trick with `*derived-key*`: while a
computed value's function runs, the var names which key is being computed,
and the evaluator keeps a stack of active keys in an atom so a key that
needs itself, however far round, throws an `ex-info` naming the cycle.

## 9. A Forth in Clojure: the mu interpreter

mu is a stack language, and its core is a short loop in `musics.mu.eval`:

```clojure
(defn run-items [stack nodes env]
  (loop [s stack nodes (seq nodes)]
    (if-let [[node & more] nodes]
      (if-let [asked (name-asked-for s node (first more))]
        (recur (run-located (conj s (symbol asked)) node env) (next more))
        (recur (run-located s node env) more))
      s)))
```

- The **stack is an immutable vector**; every word is a function from a
  stack to a stack. `conj` pushes, `peek` and `pop` read and drop the top.
  There is no mutation to undo when an input fails: an error leaves the
  *previous* stack in the session's atom, because the new one was never
  stored.
- `(if-let [[node & more] nodes] ...)` destructures the head and tail of
  the remaining program in the test itself; `nodes` is `nil` at the end,
  which stops the loop. `recur` on `(next more)` is the lookahead case:
  some words ask for the next item (a name that follows `'`).
- **Segmenting a program.** `run-input` splits the parse tree into
  segments at each `:=` and reads the musical literals of a segment
  *together* before running it. That is why `[c d e] [f g]` on one line
  shares its relative-pitch chain, and why a binding is visible to the
  literals after it but not before.
- **Metadata carries the source.** `annotate` walks the parse tree and
  attaches `{:source "..." :at {:line :col}}` to each node with
  `vary-meta`, using `insta/span` for the offsets and
  `java.util.Arrays/binarySearch` over an `int-array` of line starts to
  turn an offset into a line and column. An error is then reported
  "in `word` (file:line:col)", innermost first, by wrapping each run in a
  `try` that rethrows with a frame added to the `ex-info` (`with-frame`).
- **`tree-seq`** finds the names a literal refers to (`\name`) by walking
  the whole parse tree: `(tree-seq vector? seq l)` is the idiom for
  "every node of a nested-vector tree".
- **`defrecord`** for values: `Quotation`, `Ref` (a place with a getter
  and a setter closure, used for `variable` and for `T@`/`T!` places),
  `Mark`, `Later`.
- **The user's own words** (`: name ( $a -- b ) ... ;`) are compiled to a
  closure over their body; its locals (`$name` inputs, and what `to`
  writes) are one atom a call in the `env` passed down `run-items`, shared
  with the quotations made in it, so a definition is a function of
  `(stack, env)` like any word.

## 10. Words found by reflection

mu has several hundred words and almost none is registered by hand. Each
is a normal Clojure function in a normal namespace (`musics.music`,
`musics.tool`, `musics.play`, `musics.arith`...), and
`musics.mu.library` turns the **public vars** into words:

```clojure
(doseq [[_ v] (sort-by key (ns-publics ns-sym)) ...] ...)
```

- **`ns-publics`** lists a namespace's public vars; `(meta v)` gives the
  function's name, docstring and `:arglists`.
- A function can add its own metadata under `:mu`:
  `{:mu {:out "flag" :hint "to play, write ->" :optional {:q v/quotation?}}}`
  declares extra names, a namespace, a result kind, a hint for the error
  message, and which trailing arguments are optional. Metadata on the
  var, not a registry, so the declaration sits next to the function.
- **The stack effect is derived** from `:arglists` and a table of
  exceptions (`stack-effects`), then checked by a test against each
  function's arities. Words that give back their first argument changed
  get a prime in the effect (`x'`); the table `changes-x` is what says so.
- The **docstring is the help**: `"x" see` prints it, and `"name" help`
  searches docstrings.
- The algorithm namespaces are *opt in*: `"rhythmic.pattern" reqalgo`
  does `require` at run time and registers the namespace's functions under
  an alias (`pattern/euclid`). The argument lists then drive a check on
  the call (`pattern/euclid: needs 2 items on the stack, has 1`), and a
  `:pre` condition on the function becomes a readable refusal
  (`it needs <= onsets pulses`).

This is how a new function becomes a word with no other change: write it
in the right namespace, give it a docstring and, if its shape is unusual,
a `:mu` map.

## 11. Grammar-driven parsing with instaparse

The notation is defined by a grammar, not by a hand-written reader.
`musics.mu.grammar` concatenates two EBNF files, the musical notation and
mu's own top level, and builds one parser:

```clojure
(def parser (insta/parser (str (slurp (io/resource "musics/input/musics.ebnf")) "\n"
                               (slurp (io/resource "musics/mu.ebnf")))
                          :start :MuInput :string-ci false))
```

so a literal means the same in mu as in a `.mus` file. Notable points:

- **The parse tree is nested vectors** (`[:Note [:Pitch ...] ...]`), the
  shape `walker` consumes. `insta/transform` rewrites nodes after parsing
  (an empty line becomes an empty sequence).
- **Hidden rules** (`<Name> = ...`) are spliced into their parent, so the
  tree has the structure a reader wants rather than the one the grammar
  needs.
- **Negative lookahead** (`!'p' Pitch`) rejects a letter as a chord pitch
  without having to restructure the rules; **regex terminals**
  (`#'[1-9][0-9]{0,2}\.*'`) keep tokens such as durations as one string.
- **Ordered alternatives are not ordered.** instaparse explores *all*
  parses, so a grammar that is ambiguous is not an error, it is a choice
  made by the library. The grammar is therefore written with care where
  two readings are possible (`r1*4` against `r1*4/1`, `c4*2` against `c4`
  followed by a word): the rule for a whole-number factor ends in a
  negative lookahead `!'/'` so that `*2/3` stays a ratio.
- **An unfinished input is told from a wrong one by the failure index.**
  `incomplete?` parses and asks whether the failure is at the very end of
  the text (an open bracket, a definition without `;`): `(>= (:index r)
  (count (str/trimr text)))`. The prompt then asks for another line
  instead of reporting an error, which is how multi-line input works with
  no special lexer.
- **Errors report where.** instaparse's failure carries line, column and
  the expected tokens; mu prints the source line with a caret.

The walker turns the tree into a flat map of nodes (`{id -> node}`, no
parent pointers) using a push/pop container stack in a state map; an id is
only spent when a container is popped *and* the source gave no name, so
auto-ids are assigned lazily and in reading order.

## 12. Logic programming with core.logic

Two places use relational programming, where it is a natural fit.

**The assistant** (`musics.assist`) answers "what should I do next?" from
facts about the session (`:connected`, `:parsed`, `:playing`) and actions
that need some facts and give others. A plan is a *search*, written once:

```clojure
(defn- achieveo [have depth f plan]
  (conde
    [(membero f have) (emptyo plan)]
    [(nafc membero f have)
     (if (pos? depth)
       (fresh [a needs gives sub]
         (actiono a needs gives)
         (membero f gives)
         (all-achieveo have (dec depth) needs sub)
         (conso a sub plan))
       fail)]))
```

Read it as: *a plan makes fact `f` hold if `f` already holds (empty plan),
or if `f` does not hold and some action gives it, whose needs can
themselves be planned within one less depth.* The same relations are run
different ways:

- `(run 20 [p] ...)` asks for up to twenty plans;
- `(run* [n] (missingo have k n))` asks for *every* unmet need of an action
  (this is what a button's "needs: ..." tooltip is);
- `nafc` is negation as failure ("not already true"), valid here because
  the argument is ground when it is reached.

`(:refer-clojure :exclude [==])` in the namespace form is needed because
`clojure.core.logic`'s unification operator is also named `==`. The depth
bound is what keeps a relational search over a recursive definition
finite.

**Counterpoint** (`musics.algo.counterpoint.jeppesen`) uses core.logic
as a search engine for notes that satisfy Jeppesen's rules, and it also
shows where the library has to be bent. The usual `(fresh [x] (membero x
cs) (project [x] ...))` keeps one stream per alternative and a long
search ran out of stack, so `firsto` is a hand-written goal: a function
of a substitution that tries each candidate depth first and keeps the
first that succeeds, using `take*` from `clojure.core.logic.protocols`.
The same named rules *check* hand-written music, so each rule is written
once and used in both directions.

## 13. Watches

`add-watch` is the mechanism for "tell me when this atom changes", and it
is used in two disciplined ways.

- **Per-voice input watchers** (`musics.mu.inputs/watch!`). A voice that
  is a word with inputs wants to know when *its own* inputs change in the
  session's table, not any key. The watch function computes the voice's
  raw input values from the old and new maps and calls the callback only
  `(when (not= o n))`. The watch key is the vector `[::watch voice key]`, so
  a voice can have several and `remove-watch` can take them off one by
  one when the voice's inputs are cleared.
- **The GUI** is kept in step with the repo and the conductor through
  watches on their atoms. Where a watch would not survive (an engine that
  is replaced on reconnect), the GUI polls on a timer instead, which the
  code says outright in a comment.

A watch function runs on the thread that did the `swap!`, inside it: keep
it short and do not write to the same atom from it.

## 14. The GUI: cljfx and delayed loading

The GUI is declarative: a view is a *function from state to a map*
describing the JavaFX tree (`{:fx/type :button :text "Play" :on-action
{:event/type :play}}`), and cljfx diffs successive descriptions and
applies the changes. Several design points follow from that.

- **State in one atom, events as data.** A click does not run code in the
  view; it produces the *map* `{:event/type :play}`, which cljfx passes to
  a handler function (`:fx.opt/map-event-handler`) that `case`s on
  `:event/type`. All behaviour is in handlers; views are pure.
- **`wrap-map-desc`** turns the root description function into a
  middleware that is re-evaluated whenever the state atom changes.
- **A custom lifecycle.** For a control that must be *recreated* rather
  than updated (a slider whose skin does not redraw when its range
  changes), `musics.gui.components` implements cljfx's `Lifecycle`
  protocol with `reify`: `create`, `advance` and `delete`. `advance`
  compares a `:key` and, if it changed, deletes and creates the child
  instead of patching it.
- **Delayed loading.** Pure view builders live in `musics.gui.views` and
  never touch JavaFX at load time; code that needs cljfx's API gets it
  through `(requiring-resolve (symbol "cljfx.api" ...))`, as in
  `(defn- fx [sym] ...)`. That is what lets the test suite, which runs on
  a CI machine with no display, require and test the view builders
  without ever loading JavaFX. The rule in the repository is: never
  require `musics.gui.core` in a test.

## 15. Java interop

The edges of the system are Java, and the interop is plain but there is
a fair amount of it.

- **`proxy` and `proxy-super`** extend a concrete class (JLine's
  `DefaultParser`) so the prompt knows when an input is unfinished and
  should continue on the next line instead of being run:

  ```clojure
  (doto (proxy [DefaultParser] []
          (parse [line cursor ctx] ... (proxy-super parse line cursor ctx)))
    ...)
  ```

  `proxy` is the right tool when a class (not an interface) must be
  subclassed; `reify` is used where an interface is enough (JLine's
  `Completer` and `Widget`, `Comparator`, `Lifecycle`, `IDeref`).
- **`gen-class` and AOT.** `musics.mu` has `(:gen-class)` and a `-main`, so
  `scripts/build.sh` can build an uberjar that runs with `java -jar`. AOT
  classes are written to `target/uberjar-classes`, off the dev classpath, so
  a stale compiled class never shadows source in development. This is also
  why the entry namespace has a dotted name: a namespace with no dot would
  compile into the default Java package.
- **Type hints** (`^PriorityQueue`, `^Runnable`, `^Comparator`) appear
  only where a Java method is called in a loop on the hot path, so the
  compiler need not use reflection; elsewhere the code leaves the hints off.
- **Primitive arrays** where they are the natural structure: an `int-array`
  of line starts with `aget` and `Arrays/binarySearch` for offsets to
  lines; `byte[][]` in the drum matrix that the engine reads a step at a
  time.
- **MIDI.** Output is `javax.sound.midi` receivers (Gervill, the JVM's own
  synthesizer, or a virtual ALSA port for Fluidsynth) wrapped in
  `musics.midi.live`; files are written with `musics.midi.file`'s small
  records (`MidiTEvent`, `MidiTrack`, ...). Input uses `overtone/midi-clj`
  and a **`core.async` channel with a sliding buffer**
  (`(a/chan (a/sliding-buffer 256))`): a producer that must never block
  (the MIDI callback) feeds a consumer that may lag, and the buffer drops
  the oldest events when it does.
- **JVM options** in `project.clj` matter to behaviour: generational ZGC
  (so a collection never holds up the sender thread), compact object
  headers (JDK 25 only), and `--add-exports java.desktop/com.sun.media.sound`
  so Gervill's latency can be set to 30 ms.

## 16. Small idioms worth knowing

| Idiom | Where and why |
|---|---|
| `memoize` | the bridge from a key name to its value, the note-name tables in `music_elements`, and the settings lookup `getter` for one chain at one onset; each is pure and called per note, so a hit costs one map lookup |
| `agent` and `send-off` | `echo` prints each note as it sounds from the sender thread, which must not block on a terminal: the print is `send-off`ed to an agent (`echo-agent`), which runs the prints one at a time, in order, on another thread. The rating prompt does the same; both agents are created with `:error-mode :continue`, so a failed print does not stop later ones |
| `reduced` | stops a `reduce` early when a note is found (`note-at` in `musics.music`) |
| `vary-meta` / `with-meta` | carries a source position on parse-tree nodes, `:stored-key` on a derived setting, `:parallel?` on a seq so play and display know whether it is a `{ }` |
| `declare` | forward references inside a namespace (`walk-node` and `walk-form` refer to each other); a cycle *between* namespaces is `requiring-resolve`'s job |
| `letfn` | local recursive helpers, as in the stream merge |
| `some->`, `cond->` | threading that stops on `nil`, and conditional `assoc` chains for building a node with optional fields |
| `case` on a keyword | the engine's state machine (`:playing`, `:paused`, else idle) and the GUI's event handlers |
| `^:private` | every helper that is not a word: the *public* vars of a word namespace are exactly the words, because the library registers `ns-publics` |
| `defonce` | the evaluator's `state` and similar, so a reload does not drop a session |
| `volatile!` / `vreset!` | a cache or a second return value inside a `swap!`, never shared between threads |
| ``` `(let [x# ...]) ``` | syntax-quote with auto-gensyms in the one macro, `with-seed` |
| `ex-info` with a data map | errors carry `{:mu/bye true}` or a cycle path, and a handler picks by `(ex-data e)` rather than parsing a message |

### What is deliberately not here

- **No `ref`/STM.** Shared state is an atom, written under one lock where
  several fields must agree (the engine), or alone where one field is the
  whole truth (the registries). (Agents appear once, for a different job:
  see `send-off` in the table above.)
- **Almost no macros.** One, `with-seed`. Words, rules and tests are
  functions and data, which keeps stack traces readable and lets the same
  definition drive help, completion and checking.
- **No hidden global in a library namespace.** Every piece of mutable state
  is declared in `musics.registries` or held on an engine instance, so
  "what can change?" has a short answer and tests can isolate it.
