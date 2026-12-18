(ns musics.input.reader.builder
  "Hybrid flat tree builder:
   - Containers live in a top-level :repo map (id -> container).
   - Leaves (notes, rests, ints, etc.) stored inline in :children vectors.
   - Child containers referenced by :id keyword in :children.
   - :stack holds actual container maps (not IDs) during building.
   - No atoms inside nodes -- just plain data.

   Container types:
     Musical containers  -- :SEQ :PAR :DATA :ROOT
     Context definitions -- :CONTEXT  (^{ } in grammar)
     Transient           -- :TRANSPOSE :REVERSE :DECORATED :TUPLET

   Context definitions (:CONTEXT) are registered in :repo like regular
   containers but are NOT appended to their parent's :children -- they
   are definition forms, not musical content. The walker resolves a
   Reference (:my-context) by looking up :type in repo and dispatching
   accordingly: :CONTEXT -> apply envelopes, anything else -> insert child.

   push-container/pop-container never wire a parent context: a context
   holds only what was authored in its own container."
  (:require [clojure.string :as str]
            [musics.domain.context :as c]
            [musics.domain :as d]
            [musics.common.context-keys :as ck]))

;; ============================================================
;; Constants
;; ============================================================

(def ^:private transient-types
  "Container types inlined on pop: children spliced into parent,
   container itself not registered in :repo."
  #{:TRANSPOSE :DECORATED :REVERSE :TUPLET})

(def ^:private inline-types
  "Container types that stay inline: no id, not registered in :repo, the
   finished container itself is the parent's child. :GROUP ( ... )."
  #{:GROUP})

(def ^:private definition-types
  "Container types that register in :repo on pop but are NOT appended
   to their parent's :children. They are definition forms, not content.
   :CONTEXT (^{ })."
  #{:CONTEXT})

;; ============================================================
;; State initialization
;; ============================================================

(defn empty-session
  "A pristine session: just the :ROOT container, context built from
   musics.common.context-keys/root-defaults, no other content.

   This is the one true root context -- constructed once, here, at
   session-start (or reset), so the rest of the code (resolve/root-seed,
   the engine, musics.mu.store) can rely on repo always having a real :ROOT
   context instead of separately constructing or being handed one."
  []
  (let [root-ctx (c/context-root (ck/root-defaults))]
    {:repo     {:ROOT {:type :ROOT :id :ROOT :context root-ctx :children []}}
     :auto-ids {}
     :var-map  {}}))

(defn initial-state
  "Create a builder state. With no session (or nil), starts from a fresh
   empty-session. With an existing session ({:repo :auto-ids :var-map}
   already containing :ROOT), continues it instead: the stack is seeded
   with the session's own :ROOT (so new top-level elements append to the
   same root), :auto-ids continues from the session's counts (so ids
   never collide with what's already in the repo), and :var-map holds
   the variables a \\name can splice (musics.mu.value/var-map, from
   mu's bindings)."
  ([input] (initial-state input nil))
  ([input session]
   (let [session (or session (empty-session))
         root    (get-in session [:repo :ROOT])]
     {:repo       (:repo session)
      :stack      [root]
      :wd         (java.util.IdentityHashMap.)   ; see written-duration
      :dc         (java.util.IdentityHashMap.)
      :auto-ids   (atom (:auto-ids session))
      :var-map    (atom (or (:var-map session) {}))
      :last-pitch (atom nil)
      :last-dur   (atom 1/4)
      :last-ratio (atom 1)
      :last-drum  (atom nil)   ; the key a bare x plays
      :tuplet     (atom 1)     ; the factor of the tuplets around, 3/2 ( … ) -> 2/3
      :in-slur?   (atom false)
      :input      input})))

;; ============================================================
;; ID generation
;; ============================================================

(def id-prefixes
  "Short lowercase prefix per container type for auto-generated ids
   (:SEQ -> :s1, :PAR -> :p1, :CONTEXT -> :c1, etc.) instead of the
   verbose :SEQ.1/:CONTEXT.1 style."
  {:SEQ     "s"
   :PAR     "p"
   :CONTEXT "c"
   :DATA    "d"
   :PATTERN "pat"
   :TRACK   "tr"})

(defn next-auto-id
  "Generate a unique container ID like :s1, :c1, etc."
  [state type]
  (let [auto-ids @(:auto-ids state)
        n (get auto-ids type 0)
        prefix (get id-prefixes type (str/lower-case (name type)))]
    (swap! (:auto-ids state) assoc type (inc n))
    (keyword (str prefix (inc n)))))

;; ============================================================
;; Core stack operations
;; ============================================================

(defn current-context
  "The context an instruction authored right now mutates: the nearest
   container on the stack that has one."
  [state]
  (some :context (rseq (:stack state))))

(defn- child-duration
  "The duration of a child as written; a part referenced by id is remembered
   by the stored node itself (a node is never changed once stored)."
  [state child]
  (let [repo (:repo state) m ^java.util.IdentityHashMap (:dc state)]
    (if (keyword? child)
      (let [node (get repo child)]
        (cond (nil? node) 0
              (nil? m) (d/duration repo node)
              :else (or (.get m node) (let [v (d/duration repo node)] (.put m node v) v))))
      (d/duration repo child))))

(defn- resolved? [state child]
  (or (not (keyword? child)) (contains? (:repo state) child)))

(defn written-duration
  "d/written-duration of a container being built, kept as a running sum: it
   is asked for every ancestor of every leaf, and summing a long seq's
   children again at each note made a walk quadratic. The sum is held under
   the children vector itself (an identity map: any other change to the
   children is simply a vector with no sum yet), and append-child carries it
   on. A child referenced by an id not stored yet is never counted in."
  [state container]
  (let [m ^java.util.IdentityHashMap (:wd state)]
    (if (and m (d/container? container) (not= :PAR (:type container)))
      (let [cs (:children container)]
        (or (.get m cs)
            (let [s (reduce (fn [a c] (+ a (child-duration state c))) 0 cs)]
              (when (every? #(resolved? state %) cs) (.put m cs s))
              s)))
      (d/written-duration (:repo state) container))))

(defn invalidate-durations!
  "Forget every remembered duration: a stored node was replaced."
  [state]
  (when-let [m (:wd state)] (.clear ^java.util.IdentityHashMap m))
  (when-let [m (:dc state)] (.clear ^java.util.IdentityHashMap m))
  state)

(defn current-context-chain
  "The full nearest-first ancestor [context relative-offset] stack,
   right now -- every container on the stack that has a context,
   each paired with how far into THAT ancestor's own local timeline this
   exact point in the walk has reached (d/duration of that container as
   constructed so far -- the same quantity duration/ctx-append already
   use as their own time coordinate, just computed at every stack level
   instead of only the innermost).
   This is what a leaf's own baked :ctx-chain field is snapshotted from
   at walk time (see walker's walk-note et al) -- unlike a
   container's own :context, which stays purely path-built/dynamic (see
   musics.domain.context's own docstring on why), a leaf is never
   independently re-referenced by id the way a container can be, so
   baking its whole ancestry in once, here, is safe and lets it resolve
   correctly even once extracted from its container entirely (sq/times/
   cycle/etc.).
   The relative-offset is what makes this actually correct rather than
   just convenient: a container's envelope is authored locally-authored/
   zero-based, and needs re-basing by ITS OWN entry point at play time
   (musics.domain.context/ctx-shift) -- but once a leaf is extracted from
   its container, there's no 'entry point' left to read off a live
   traversal, only the leaf's own current structural-time. Naively
   shifting every ancestor's context by that SAME current time (as a
   first attempt at this did) is wrong -- it makes a ramp spanning
   several extracted leaves re-flatten to its start value on every one
   of them instead of interpolating, since 'shift to now' erases their
   relative spacing entirely. Shifting each ancestor by
   (current-structural-time - its-own-relative-offset) instead
   reconstructs exactly the entry point that ancestor's own container
   would have had, so leaves that were originally contiguous stay
   correctly spaced relative to each other even after extraction --
   verified against the existing ramp-rebasing test suite, not just
   reasoned through."
  [state]
  (into [] (keep (fn [container]
                   (when-let [ctx (:context container)]
                     [ctx (written-duration state container)])))
        (rseq (:stack state))))

(defn replay-context!
  "Copy every envelope point from src-ctx onto target-ctx, each point re-
   appended at (+ t point's own original time), keeping its original
   interpolation type. Used both for a :CONTEXT reference (flat-tree-
   walker/apply-context-ref, replaying a ^{ } definition's envelope at
   the point it's referenced) and for a transient command's own context
   (pop-container, below, replaying \\times/\\tuplet/transpose/a grace
   decoration's instructions onto its parent when the wrapper container
   itself is spliced away) -- same mechanism, same reason: an instruction
   written against src-ctx must still take effect once src-ctx itself is
   discarded, not vanish along with it."
  [target-ctx src-ctx t]
  (doseq [[k env] @(:envelopes-atom src-ctx)]
    (doseq [[pt-time [pt-value pt-ip]] @(:points-atom env)]
      (c/ctx-append target-ctx k (+ t pt-time) pt-value pt-ip))))

(defn push-container
  "Create a new container and push it onto the stack.
   Not yet registered in :repo -- that happens on pop. :id starts nil --
   an explicit Id (name:), if the source gives one, overwrites it via
   walk-bareword before pop; ensure-id (below) only spends an auto-id
   counter slot at pop time, and only if no explicit name ever arrived --
   so {verse: ...} never wastes a :s-prefixed slot it will never use, and
   an inlined transient (:TIMES/:TUPLET/...), which is spliced away and
   never registered under any id at all, never spends one either.
   Context holds only locally-authored envelope data (no parent wiring)."
  [state type]
  (let [is-trans  (boolean (transient-types type))
        container (cond-> {:type type :id nil :children [] :context (c/context)}
                    is-trans (assoc :transient true))]
    (update state :stack conj container)))

(defn ensure-id
  "container's own :id if the source already named it (Id, walked via
   walk-bareword); otherwise mint one now, at the last possible moment --
   see push-container for why this has to be lazy rather than assigned
   up front. Public: walk-repeat/walk-tremolo (walker) need
   this too -- they peek a nested source container straight off the
   stack for an Iterator's :source without ever calling pop-container
   (deliberately: it must not register under its own top-level id or
   link into its parent's :children), but it still needs a real id of
   its own for print-structure/inspection to show, so they can't skip
   this step just because they skip the rest of pop-container."
  [state container]
  (if (:id container)
    container
    (assoc container :id (next-auto-id state (:type container)))))

(defn append-child
  "Append a child to the current parent container on the stack.
   Child can be a leaf map or a container keyword ID."
  [state child]
  (let [idx    (dec (count (:stack state)))
        cs     (get-in state [:stack idx :children])
        state' (update-in state [:stack idx :children] conj child)
        m      ^java.util.IdentityHashMap (:wd state)]
    (when-let [sum (and m (.get m cs))]
      (.remove m cs)
      (when (resolved? state child)
        (.put m (get-in state' [:stack idx :children]) (+ sum (child-duration state child)))))
    state'))

(defn pop-container
  "Pop the current container from the stack.

   Dispatch on container type:
   - Transient      splice children directly into parent (inline, not
                    registered), and replay the transient container's own
                    context onto the parent (see replay-context!) -- an
                    instruction written inside \\times/\\tuplet/transpose/
                    a grace decoration must still take effect once the
                    wrapper itself is discarded, same as its children do.
   - Definition     register in :repo, do NOT append id to parent's children.
                    Currently: :CONTEXT -- a definition form, not musical content.
   - Regular        register in :repo, append id to parent's children.
   - Root           register in :repo, clear stack."
  [state]
  (let [container  (peek (:stack state))
        rest-stack (pop (:stack state))
        parent     (peek rest-stack)]
    (cond
      ;; ---- Transient: splice children into parent, replay context ----
      (:transient container)
      (let [child-ids  (:children container)
            target-ctx (current-context (assoc state :stack rest-stack))]
        (when (and target-ctx (:context container))
          (replay-context! target-ctx (:context container)
                            (written-duration state parent)))
        (-> state
            (assoc :stack rest-stack)
            (update-in [:stack (dec (count rest-stack)) :children] into child-ids)))

      ;; ---- Inline: the finished container is the child itself ----
      ;; Same stamps as a registered container, but no id is spent and
      ;; nothing lands in :repo.
      (inline-types (:type container))
      (let [dur       (d/duration (:repo state) container)
            container (d/set-container-duration container dur)
            container (d/set-container-pitch-stats container (d/pitch-stats (:repo state) container))]
        (-> state
            (assoc :stack rest-stack)
            (update-in [:stack (dec (count rest-stack)) :children] conj container)))

      ;; ---- Definition: register in repo, no child link to parent ----
      ;; :CONTEXT is a definition form -- it lives in repo so References
      ;; can look it up, but it is not inserted into the parent's musical
      ;; content. The walker's walk-reference distinguishes context vs
      ;; container by checking (:type (get repo id)).
      (definition-types (:type container))
      (let [container (ensure-id state container)
            id        (:id container)]
        (when (contains? (:repo state) id) (invalidate-durations! state))
        (-> state
            (assoc :stack rest-stack)
            (assoc-in [:repo id] container)))

      ;; ---- Regular container: register and link ----
      ;; set-container-duration stamps the container's final duration
      ;; (onto its Context) at pop time, when all children are known.
      ;; set-container-pitch-stats stamps its {:pitch-sum :pitch-n} the
      ;; same way, at the same time -- see musics.domain's own
      ;; docstrings on both.
      ;;
      ;; Only link id onto the parent's :children if it isn't already
      ;; there. A parent's :children can already contain id at this
      ;; point -- not just within one parse (the same explicit name
      ;; declared twice at the same nesting level in the same text), but
      ;; especially for :ROOT: initial-state seeds the builder's stack
      ;; with the *session's own* :ROOT, carrying its existing :children
      ;; forward, so re-parsing (or re-committing) a top-level {verse:
      ;; ...} a second time re-registers :verse's content (the versioned
      ;; :repo entry above already handles that correctly) but must NOT
      ;; append a second :verse onto :ROOT's own children -- confirmed
      ;; directly: without this check, repeatedly (play-file! "some.mus")
      ;; on an unchanged file left root-children with N copies of the
      ;; same id, and since play-file!'s own filtering doesn't dedupe
      ;; either, that id's content played N times over, back to back.
      parent
      (let [container (ensure-id state container)
            dur       (d/duration (:repo state) container)
            container (d/set-container-duration container dur)
            stats     (d/pitch-stats (:repo state) container)
            container (d/set-container-pitch-stats container stats)
            id        (:id container)
            state'    (assoc-in state [:repo id] container)]
        (when (contains? (:repo state) id) (invalidate-durations! state))
        (-> state'
            (assoc :stack rest-stack)
            (update-in [:stack (dec (count rest-stack)) :children]
                       (fn [children]
                         (if (some #{id} children) children (conj children id))))))

      ;; ---- Root: register, clear stack ----
      :else
      (let [container (ensure-id state container)
            id        (:id container)]
        (invalidate-durations! state)
        (-> state
            (assoc :stack [])
            (assoc-in [:repo id] container))))))

;; ============================================================
;; Batch mutations for transient commands
;; ============================================================

(defn- deep
  "[state' children']: children with leaf-f on every leaf at any depth --
   nested seqs and parallels, references, repeats' bodies and endings --
   and order-f on the children of everything but a parallel (whose parts
   keep their order). A container already in before (the repo when the
   command began: a reference, or a part written earlier) is copied under
   a fresh id, so its other uses keep it as written; one written inside
   the command is changed where it is."
  [state before leaf-f order-f children]
  (letfn [(kids [st type cs]
            (let [[st cs'] (reduce (fn [[st acc] c] (let [[st c'] (one st c)] [st (conj acc c')])) [st []] cs)]
              [st (if (= :PAR type) cs' (order-f cs'))]))
          (box [st c]
            ;; a group is one unit to the order: its notes change, keep their order
            (let [[st cs] (kids st (if (= :GROUP (:type c)) :PAR (:type c)) (:children c))
                  c'      (assoc c :children cs)]
              [st (d/set-container-pitch-stats c' (d/pitch-stats (:repo st) c'))]))
          (one [st c]
            (cond
              (keyword? c)
              (let [box-c (get-in st [:repo c])]
                (if (or (nil? box-c) (#{:CONTEXT :DATA} (:type box-c)))
                  [st c]
                  (let [[st box'] (box st box-c)
                        id        (if (contains? before c) (next-auto-id st (:type box-c)) c)]
                    [(assoc-in (invalidate-durations! st) [:repo id] (assoc box' :id id)) id])))

              (d/iterator? c)
              (let [alt      (get-in c [:params :alternative])
                    _        (when (and alt (not (identical? order-f identity)))
                               (throw (ex-info "reverse: a repeat with volta endings can't be played backwards -- write its passes out first" {})))
                    [st src] (box st (:source c))
                    [st alt] (if alt (box st alt) [st nil])]
                [st (cond-> (assoc c :source src) alt (assoc-in [:params :alternative] alt))])

              (and (map? c) (#{:PITCHED :REST :DRUM :LEAF} (:type c))) [st (leaf-f c)]

              ;; a group: inline, its notes changed where they are, in the order they are
              (and (map? c) (= :GROUP (:type c))) (box st c)
              :else [st c]))]
    (kids state :SEQ children)))

(defn deep-pitches
  "Every note's pitches below children, at any depth, in written order:
   nested seqs and references (read, not changed), repeats' bodies and
   endings."
  [state children]
  (letfn [(walk [cs] (mapcat one cs))
          (one [c]
            (cond
              (keyword? c) (let [b (get-in state [:repo c])]
                             (if (and b (not (#{:CONTEXT :DATA} (:type b)))) (walk (:children b)) []))
              (d/iterator? c) (concat (walk (:children (:source c)))
                                      (some-> c :params :alternative :children walk))
              (and (map? c) (= :PITCHED (:type c))) (:pitches c)
              (and (map? c) (= :GROUP (:type c))) (walk (:children c))
              :else []))]
    (vec (walk children))))

(defn deep-children!
  "The current container's children changed at any depth (see deep):
   leaf-f on every leaf, order-f on every seq's children -- what
   transpose and reverse do, reaching into nested seqs, references and
   repeats. before is the repo when the command began."
  [state before leaf-f order-f]
  (let [idx           (dec (count (:stack state)))
        [state' kids] (deep state before leaf-f order-f (get-in state [:stack idx :children]))]
    (assoc-in state' [:stack idx :children] kids)))

(defn decorate-children!
  "Apply a decorating function to every child of the current container."
  [state decorate-fn]
  (let [idx (dec (count (:stack state)))]
    (update-in state [:stack idx :children]
               (fn [children]
                 (mapv decorate-fn children)))))

(defn set-children!
  "Replace the children vector of the current container on the stack."
  [state new-children]
  (let [idx (dec (count (:stack state)))]
    (assoc-in state [:stack idx :children] new-children)))

(defn decorate-last-child!
  "Apply a decorating function to only the LAST child of the current
   container, leaving earlier children untouched."
  [state decorate-fn]
  (let [idx (dec (count (:stack state)))]
    (update-in state [:stack idx :children]
               (fn [children]
                 (if (seq children)
                   (conj (vec (butlast children)) (decorate-fn (last children)))
                   children)))))

;; ============================================================
;; Finalisation
;; ============================================================

(defn finish
  "Pop all remaining containers until only root remains, then register it.
   Returns {:tree map :root-id keyword :auto-ids map} where :tree is the
   id->container map and :auto-ids the final id-counter snapshot, to be
   threaded into the next walk so ids keep counting up."
  [state]
  (let [final-state (loop [s state]
                      (if (> (count (:stack s)) 1)
                        (recur (pop-container s))
                        s))
        registered  (pop-container final-state)]
    {:tree     (:repo registered)
     :root-id  (:id (get-in registered [:repo :ROOT]))
     :auto-ids @(:auto-ids registered)}))