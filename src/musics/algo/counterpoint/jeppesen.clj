(ns musics.algo.counterpoint.jeppesen
  "Species counterpoint after Knud Jeppesen's Kontrapunkt: two to four
   voices against a given cantus prius factus, in any of the five
   kinds, searched with core.logic (see doc/md/counterpoint.md).

     (counterpoint {:cantus [62 65 64 62 67 65 69 67 65 64 62]
                    :voices 2 :kind 1})
     ;; => {:voices [[[pitch dur] ...] ...] :mode :dorian :penalty 9 ...}

   Bars are filled left to right, each added voice's notes for the bar
   chosen from its candidates (and, in the 4th and 5th kinds, its
   rhythm from the kind's bar patterns) -- every choice a core.logic
   choice point, every hard rule (musics.algo.counterpoint.jeppesen.rules)
   pruning at once, so the search backtracks out of dead ends instead
   of breaking a rule. Several searches with differently shuffled
   candidates, run in parallel, give several solutions; the one with the
   fewest soft-rule penalties is kept."
  (:refer-clojure :exclude [==])
  (:require [clojure.core.logic :refer [== run fail]]
            [clojure.core.logic.protocols :refer [take*]]
            [clojure.string :as str]
            [musics.algo.counterpoint.jeppesen.intervals :as iv]
            [musics.algo.counterpoint.jeppesen.rules :as r]
            [musics.algo.numeric.random :as rand]
            [musics.algo.numeric.rng :as rcore]
            [musics.common.music-data :as data]
            [musics.domain :as d]
            [musics.input.reader.leaf-parser :as lp]))

;; ---------------------------------------------------------------------------
;; Voices
;; ---------------------------------------------------------------------------

(def ranges
  "Jeppesen's voice ranges, as MIDI (the clefs' compass)."
  {:soprano [60 79] :alto [53 74] :tenor [48 69] :bass [40 62]})

(def ^:private layouts
  {3 [:soprano :tenor :bass]
   4 [:soprano :alto :tenor :bass]})

(defn- fit-range
  "range moved by octaves until it holds the cantus best."
  [[lo hi] cantus]
  (let [clo (apply min cantus) chi (apply max cantus)
        off (fn [k] (+ (max 0 (- (+ lo k) clo)) (max 0 (- chi (+ hi k)))))
        ;; nearest shift first: min-key keeps the last of equal ones
        k   (apply min-key off (map #(* 12 %) [3 -3 2 -2 1 -1 0]))]
    [(+ lo k) (+ hi k)]))

(defn- layout
  "The parts top to bottom: [{:name :range :cantus?}], the cantus' part
   holding the cantus and the others placed around it; `rs` overrides
   ranges per part name."
  [cantus nv cantus-in rs]
  (let [clo (apply min cantus) chi (apply max cantus)
        ranges (merge ranges rs)]
    (if (= 2 nv)
      (if (contains? #{:soprano :alto} cantus-in)
        [{:name :cantus :cantus? true} {:name :lower :range (get rs :lower [(- clo 12) chi])}]
        [{:name :upper :range (get rs :upper [clo (+ chi 12)])} {:name :cantus :cantus? true}])
      (let [names (layouts nv)
            fits? (fn [nm] (let [[lo hi] (ranges nm)] (<= lo clo chi hi)))
            ;; by default the tenor, or else the first part whose range
            ;; holds the cantus
            ci    (or cantus-in
                      (first (filter #(and (some #{%} names) (fits? %)) [:tenor :alto :soprano :bass]))
                      :tenor)
            _     (when-not (some #{ci} names)
                    (throw (ex-info (str "counterpoint: :cantus-in " ci " is not one of " names) {})))
            shift (- (first (fit-range (ranges ci) cantus)) (first (ranges ci)))]
        (mapv (fn [nm] (if (= nm ci)
                         {:name nm :cantus? true}
                         {:name nm :range (mapv #(+ shift %) (ranges nm))}))
              names)))))

(defn- kinds-of
  "The kind of each added part, top to bottom: `kinds` when given, else
   `kind` for the top added part and 1 for the others."
  [parts kind kinds]
  (let [added (count (remove :cantus? parts))]
    (vec (or kinds (cons kind (repeat (dec added) 1))))))

;; ---------------------------------------------------------------------------
;; Rhythm: each kind's bar patterns, [len flag] in eighths
;; ---------------------------------------------------------------------------

(def ^:private florid-bars
  "5th-species bar rhythms (Jeppesen's florid counterpoint): eighths only
   in pairs on a weak quarter; a tie only from a half on the weak half."
  [[[4] [4]] [[4] [2] [2]] [[2] [2] [4]] [[2] [2] [2] [2]] [[6] [2]]
   [[2] [1 nil] [1 nil] [2] [2]] [[2] [2] [2] [1 nil] [1 nil]] [[4] [2] [1 nil] [1 nil]]
   [[4 :tied] [4]] [[4 :tied] [2] [2]]])

(defn- ties-ok?
  "A pattern opening with a tie needs a half struck on the previous
   bar's weak half."
  [st p b pat]
  (or (not= :tied (second (first pat)))
      (let [e (peek (get st p))]
        (and e (:n e) (= 4 (:len e)) (= (+ (* 8 (dec b)) 4) (:on e))))))

(defn- patterns
  "The bar patterns part p may take in bar b, in search order."
  [ctx st p b rng]
  (let [n (:n ctx) k (get-in ctx [:parts p :kind])
        last? (= b (dec n)) first? (zero? b)]
    (->> (cond
           last?    [[[8]]]
           (= k 1)  [[[8]]]
           (= k 2)  (if first? [[[4 :rest] [4]]] [[[4] [4]]])
           (= k 3)  [[[2] [2] [2] [2]]]
           (= k 4)  (if first? [[[4 :rest] [4]]] [[[4 :tied] [4]] [[4] [4]]])
           (= k 5)  (if first?
                      (rand/shuffle rng [[[4 :rest] [4]] [[4 :rest] [2] [2]]])
                      (rand/shuffle rng florid-bars)))
         (filter #(ties-ok? st p b %))
         ;; live, a note that has sounded can't be tied to the next bar any more
         (remove #(and (:live? ctx) (= :tied (second (first %))))))))

;; ---------------------------------------------------------------------------
;; Search
;; ---------------------------------------------------------------------------

(defn- final-notes
  "The notes part p may end on: the final (the bass, or both voices of
   two), else the final, its fifth or its major third."
  [ctx p]
  (let [fpc (mod (:m (:final ctx)) 12)
        ok  (if (or (= 2 (:nv ctx)) (= p (dec (:nv ctx))))
              #{fpc}
              #{fpc (mod (+ fpc 7) 12) (mod (+ fpc 4) 12)})]
    (filter #(ok (mod (:m %) 12)) (get-in ctx [:parts p :cands]))))

(defn- choices
  "The candidates for part p's note, in search order: an allowed
   melodic interval from the last note (steps first, then thirds, then
   larger leaps, shuffled within each), ficta only where it may stand;
   in the last bar only the notes it may end on, and as the last note
   of the bar before only a step from one of them -- the cadence, so
   the search doesn't find a dead end only at the end. (A bass of
   three or four voices may also leap a fourth or fifth to the final.)"
  [ctx st p b last-in-bar? rng]
  (let [cands (get-in ctx [:parts p :cands])
        n     (:n ctx)
        a1    (r/last-attack st p)
        fins  (final-notes ctx p)
        ok    (fn [c] (and (case (:ficta c)
                             :cadence (= b (- n 2))
                             :final   (= b (dec n))
                             true)
                           (cond (= b (dec n)) (some #(= (:m c) (:m %)) fins)
                                 (and (= b (- n 2)) last-in-bar? (= 2 (:nv ctx)))
                                 (some #(iv/step? c %) fins)
                                 ;; the bass of three or four voices: by step, or
                                 ;; the leap of a fourth or fifth (V-I)
                                 (and (= b (- n 2)) last-in-bar? (= p (dec (:nv ctx))))
                                 (some #(or (iv/step? c %)
                                            (and (zero? (:octaves (iv/interval c %)))
                                                 (contains? #{:P4 :P5} (iv/quality c %))))
                                       fins)
                                 :else true)))
        cs    (filter ok (if a1 (filter #(iv/melodic? (:n a1) %) cands) cands))
        size  (fn [c] (if a1 (min 3 (abs (long (iv/steps (:n a1) c)))) 0))]
    (->> (group-by size cs) (sort-by key) (mapcat #(rand/shuffle rng (val %))))))

(defn- place
  "st with e placed in part p, or nil when it breaks a hard rule (or the
   search's step budget is spent)."
  [ctx st p e]
  (when (<= (swap! (:steps ctx) inc) (:budget ctx))
    (let [[vs st'] (r/violations ctx st p e false)]
      (when (empty? vs) st'))))

(defn- firsto
  "A goal trying (f c) for each of cs in turn, depth first, keeping the
   first that succeeds. Like (fresh [x] (membero x cs) (project [x] (f
   x))) under run 1, but without core.logic's interleaving: that keeps
   a stream per alternative tried, and a long search runs out of
   stack."
  [cs f]
  (let [first-answer (fn [stream]
                       (let [t (take* stream)]
                         (if (instance? clojure.core.logic.Substitutions t) t (first t))))]
    (fn [a] (some (fn [c] (first-answer ((f c) a))) cs))))

(declare searcho)

(defn- eventso [ctx st b p pat i t tasks out]
  (if (= i (count pat))
    (searcho ctx st tasks out)
    (let [[len flag] (nth pat i)
          next-o (fn [st'] (eventso ctx st' b p pat (inc i) (+ t len) tasks out))]
      (case flag
        :rest (next-o (update st p (fnil conj []) {:n nil :on t :len len :bar b}))
        :tied (if-let [st' (place ctx st p {:n (:n (peek (get st p))) :on t :len len :bar b :tied? true})]
                (next-o st')
                fail)
        (firsto (choices ctx st p b (= i (dec (count pat))) (:rng ctx))
                (fn [n] (if-let [st' (place ctx st p {:n n :on t :len len :bar b})] (next-o st') fail)))))))

(defn- searcho [ctx st tasks out]
  (if (empty? tasks)
    ;; boxed: core.logic doesn't walk into a volatile, and it can't walk
    ;; the Clojure sets inside the score
    (== out (volatile! st))
    (let [[b p] (first tasks)]
      (firsto (patterns ctx st p b (:rng ctx))
              (fn [pat] (eventso ctx st b p pat 0 (* 8 b) (rest tasks) out))))))

(def ^:private stack-bytes
  "A search's thread stack: core.logic nests a few frames per note placed."
  (* 64 1024 1024))

(defn- spawn
  "(f) started on its own thread (with a big stack); a delay that waits
   for it and returns its value, or rethrows what it threw."
  [f]
  (let [p (promise)]
    (.start (Thread. nil #(deliver p (try {:ok (f)} (catch Throwable e {:err e})))
                     "counterpoint" stack-bytes))
    (delay (let [{:keys [ok err]} @p] (if err (throw err) ok)))))

(defn- complete!
  "st, a finished search's score, after a check that every part has all n
   bars placed (8 eighths each). A search either places every task or finds
   nothing, so a score with less is a bug, said with what is known."
  [ctx st i steps seed]
  (let [lens (mapv (fn [p] (reduce + 0 (map :len (get st p)))) (range (:nv ctx)))]
    (when-not (every? #(= (* 8 (:n ctx)) %) lens)
      (throw (ex-info (str "counterpoint: search " i " (seed " (+ seed i) ") returned an incomplete score: "
                           lens " eighths placed in its parts, " (* 8 (:n ctx)) " expected, after " steps " steps")
                      {:search i :seed (+ seed i) :steps steps :lens lens :n (:n ctx)})))
    st))

(defn- in-parallel
  "(f i) for every i in is, at most as many at a time as there are
   cores; the results in the order of is."
  [f is]
  (let [n (.availableProcessors (Runtime/getRuntime))]
    (vec (mapcat (fn [chunk] (mapv deref (mapv (fn [i] (spawn #(f i))) chunk)))
                 (partition-all n is)))))

(defn- order
  "Placing order within a bar: 1st-species parts bottom up, then the
   florid ones bottom up -- so a florid voice's dissonances are judged
   against everything else in its bar."
  [parts]
  (let [added (keep-indexed (fn [i pt] (when-not (:cantus? pt) i)) parts)
        {fl true pl false} (group-by #(not= 1 (:kind (nth parts %))) added)]
    (concat (sort > pl) (sort > fl))))

(defn- context
  [{:keys [cantus voices kind kinds cantus-in mode budget] rs :ranges
    :or {voices 2 kind 1 budget 10000}}]
  (when-not (<= 2 voices 4) (throw (ex-info "counterpoint: :voices must be 2, 3 or 4" {:voices voices})))
  (let [final (peek (vec cantus))
        mode  (or mode (iv/infer-mode cantus)
                  (throw (ex-info "counterpoint: the cantus fits no church mode on its final; give :mode" {})))
        parts (layout cantus voices cantus-in rs)
        ks    (iv/mode-key final mode)
        kinds (kinds-of parts kind kinds)
        parts (loop [ps parts i 0 out []]
                (if-let [pt (first ps)]
                  (if (:cantus? pt)
                    (recur (rest ps) i (conj out (assoc pt :kind :cantus)))
                    (recur (rest ps) (inc i)
                           (conj out (assoc pt :kind (nth kinds i)
                                               :cands (iv/candidates final mode (:range pt))))))
                  out))
        fnote (iv/note ks final)]
    {:parts parts :n (count cantus) :nv voices :mode mode :final fnote
     :lt (mod (dec final) 12) :ks ks :budget budget}))

(defn- cantus-state [ctx cantus]
  (let [ci (first (keep-indexed #(when (:cantus? %2) %1) (:parts ctx)))
        note (fn [m] (or (first (filter #(= m (:m %)) (iv/candidates (:m (:final ctx)) (:mode ctx) [m m])))
                         {:m m :d (:d (iv/note (:ks ctx) (dec m)))}))]
    {ci (vec (map-indexed (fn [b m] {:n (note m) :on (* 8 b) :len 8 :bar b}) cantus))}))

(defn- ->voices
  "The parts as [[pitch dur] ...], top to bottom: ties merged, durations
   as note values (1 = a whole note)."
  [ctx st]
  (vec (for [p (range (:nv ctx))]
         (reduce (fn [acc e]
                   (if (:tied? e)
                     (update-in acc [(dec (count acc)) 1] + (/ (:len e) 8))
                     (conj acc [(:m (:n e)) (/ (:len e) 8)])))
                 [] (get st p)))))

(defn counterpoint
  "Counterpoint against `cantus` (MIDI notes, one whole note each):
     :voices 2-4 (the cantus included)   :kind 1-5 for the florid voice
     :kinds  per added voice, top to bottom (overrides :kind; default:
             the top added voice in :kind, the others in 1st species)
     :cantus-in which part holds the cantus (2 voices: :soprano/:alto =
             above, else below; 3-4 voices: :soprano :alto :tenor :bass,
             default the tenor, or the first part whose range holds it)
     :mode   a church mode, :major or :minor (default: from the final)
     :ranges {part [lo hi]} (MIDI) replacing a default voice range: by
             part name, or :upper/:lower for the added voice of two
     :seed   for the shuffles (reproducible)   :tries searches (default 10)
     :budget notes tried per search (default 10000): many short searches
             find more, and better, than a few long ones
   Returns {:voices [[[pitch dur] ...] ...] (top to bottom) :mode
   :parts :penalty :penalties}, or nil when no search found a solution."
  [{:keys [cantus seed tries] :or {seed 1 tries 10} :as opts}]
  (let [ctx0  (context opts)
        tasks (for [b (range (:n ctx0)) p (order (:parts ctx0))] [b p])
        st0   (cantus-state ctx0 cantus)
        ;; the searches are independent (own seed, own step count), so
        ;; they run side by side; in seed order, so the best is the same
        ;; one a run in turn would keep
        search (fn [i]
                 (let [ctx (assoc ctx0 :steps (atom 0) :rng (doto (atom nil) (rcore/seed! (+ seed i))))]
                   (when-let [st (some-> (first (run 1 [q] (searcho ctx st0 tasks q))) deref)]
                     (complete! ctx0 st i @(:steps ctx) seed))))
        sols  (for [sol (in-parallel search (range tries)) :when sol]
                [(r/penalty ctx0 sol) sol])]
    (when-let [[pen st] (first (sort-by first sols))]
      {:voices    (->voices ctx0 st)
       :mode      (:mode ctx0)
       :parts     (mapv (juxt :name :kind) (:parts ctx0))
       :penalty   pen
       :penalties (r/penalties ctx0 st)})))

;; ---------------------------------------------------------------------------
;; Checking given music
;; ---------------------------------------------------------------------------

(defn- events-of
  "[[pitch dur] ...] as events in eighths, notes split at bar lines into
   a strike and tied continuations."
  [ctx pairs]
  (let [cands (:all-cands ctx)
        note  (fn [m] (or (first (filter #(= m (:m %)) cands))
                          (try (iv/note (:ks ctx) m) (catch Exception _ {:m m :d (:d (iv/note (:ks ctx) (dec m)))}))))]
    (loop [ps pairs t 0 out []]
      (if-let [[m dur] (first ps)]
        (let [len (long (* 8 dur))
              pieces (loop [t t len len first? true acc []]
                       (if (pos? len)
                         (let [room (- 8 (mod t 8)) l (min len room)]
                           (recur (+ t l) (- len l) false
                                  (conj acc (cond-> {:n (when m (note m)) :on t :len l :bar (quot t 8)}
                                              (and (not first?) m) (assoc :tied? true)))))
                         acc))]
          (recur (rest ps) (+ t len) (into out pieces)))
        out))))

(defn check
  "Every hard rule a finished score breaks. Takes a result of
   counterpoint, or the same shape by hand: {:voices [[[pitch dur] ...]
   ...] top to bottom, :parts [[name kind] ...] with the cantus' kind
   :cantus, :mode (default: from the cantus' final)}. Each violation
   names its :rule, :bar and :part."
  [{:keys [voices parts mode]}]
  (let [ci     (first (keep-indexed (fn [i [_ k]] (when (= :cantus k) i)) parts))
        cantus (mapv first (nth voices ci))
        kinds  (vec (keep (fn [[_ k]] (when (not= :cantus k) k)) parts))
        ctx    (context {:cantus cantus :voices (count voices) :kinds kinds :mode mode
                         :cantus-in (if (= 2 (count voices)) (if (zero? ci) :soprano :bass)
                                        (nth (layouts (count voices)) ci))})
        ctx    (assoc ctx :steps (atom 0) :budget Long/MAX_VALUE
                      :all-cands (iv/candidates (:m (:final ctx)) (:mode ctx) [24 119]))
        evs    (into {} (map-indexed (fn [p v] [p (events-of ctx v)]) voices))
        ord    (order (:parts ctx))]
    (loop [st (cantus-state ctx cantus) b 0 found []]
      (if (= b (:n ctx))
        found
        (let [[st found]
              (reduce (fn [[st found] p]
                        (reduce (fn [[st found] e]
                                  (let [[vs st'] (r/violations ctx st p e)]
                                    [st' (into found (map #(assoc % :part (get-in ctx [:parts p :name])) vs))]))
                                [st found]
                                (filter #(= b (:bar %)) (evs p))))
                      [st found] ord)]
          (recur st (inc b) found))))))

(defn check-cantus
  "Jeppesen's rules for a cantus firmus that it breaks, as warnings: it
   begins and ends on the final, ends by step, moves mostly by step
   within a tenth, with no repeated notes, one climax, and only
   singable intervals."
  [cantus]
  (let [mode (iv/infer-mode cantus)
        cands (when mode (iv/candidates (peek (vec cantus)) mode [24 119]))
        ns   (mapv (fn [m] (or (first (filter #(= m (:m %)) cands)) {:m m :d 0})) cantus)
        pairs (map vector ns (rest ns))]
    (cond-> []
      (nil? mode) (conj {:rule :mode :doc "no church mode on its final holds every note"})
      (not= (mod (first cantus) 12) (mod (peek (vec cantus)) 12)) (conj {:rule :begin-on-final})
      (and mode (not (iv/step? (peek (pop ns)) (peek ns)))) (conj {:rule :end-by-step})
      (and mode (some (fn [[a b]] (not (iv/melodic? a b))) pairs)) (conj {:rule :melodic-intervals})
      (some (fn [[a b]] (iv/same? a b)) pairs) (conj {:rule :repetition})
      (and mode (> (- (apply max (map :d ns)) (apply min (map :d ns))) 9)) (conj {:rule :span})
      (> (count (filter #{(apply max cantus)} cantus)) 1) (conj {:rule :climax})
      (and mode (> (count (filter (fn [[a b]] (iv/leap? a b)) pairs)) (quot (count pairs) 2)))
      (conj {:rule :mostly-steps}))))

;; ---------------------------------------------------------------------------
;; Output
;; ---------------------------------------------------------------------------

(defn- spell
  "Pitch m as musics text in the mode (\"B&4/\" for the B-flat of D
   dorian, \"C#5/\" for its leading tone), from the note's own letter;
   a pitch the mode doesn't know is spelled the generic way."
  [cands m]
  (if-let [{:keys [d]} (first (filter #(= m (:m %)) cands))]
    (let [letter (nth data/letter-order (mod d 7))
          oct    (quot d 7)
          acc    (- m (+ (* 12 (inc oct)) (data/diatonic-pcs letter)))]
      (str (str/upper-case (str letter)) ({-2 "&&" -1 "&" 0 "" 1 "#" 2 "##"} acc) oct "/"))
    (lp/pitch->mus m)))

(defn ->mus
  "A result as musics text: the voices in parallel, { [..] [..] },
   pitches absolute and spelled in the mode, ready for
   musics.mu.store/read! (optionally named id)."
  ([result] (->mus result nil))
  ([{:keys [voices parts mode]} id]
   (let [ci    (first (keep-indexed (fn [i [_ k]] (when (= :cantus k) i)) parts))
         final (first (peek (nth voices ci)))
         cands (iv/candidates final mode [24 119])
         part  (fn [[m dur]]
                 (let [rest (lp/part->mus (d/rest* nil nil dur))]
                   (if m (str (spell cands m) (subs rest 1)) rest)))]
     (str "{" (when id (str (name id) ": "))
          (str/join " " (for [v voices] (str "[!acc:explicit " (str/join " " (map part v)) "]")))
          "}"))))

;; ---------------------------------------------------------------------------
;; As a tree algo
;; ---------------------------------------------------------------------------

(defn species
  "Species counterpoint after Jeppesen against the child, a cantus prius
   factus of whole notes: :voices parts (the cantus included), the top
   added one in :kind and the others in 1st species: one stream of leaves
   per voice, top to bottom -- or [] when no solution is found. See
   musics.algo.counterpoint.jeppesen/counterpoint for the [pitch dur] score."
  {:algo {:short :species :in [:pitch] :out :part
          :params {:voices    {:type :int :min 2 :max 4 :default 2 :doc "parts, the cantus included"}
                   :kind      {:type :int :min 1 :max 5 :default 1 :doc "species (1st to 5th) of the florid voice"}
                   :cantus-in {:type :keyword :default :auto :doc "the part holding the cantus"
                               :choices [:auto :soprano :alto :tenor :bass]}
                   :mode      {:type :keyword :default :auto :doc "church mode, :major or :minor"
                               :choices [:auto :dorian :phrygian :lydian :mixolydian :aeolian :ionian :major :minor]}
                   :seed      {:type :int :min 0 :max 1000000 :default 1 :doc "search order (reproducible)"}}}}
  [cantus voices kind cantus-in mode seed]
  (mapv (fn [voice] (mapv (fn [[p dur]] (d/pitched nil nil dur (if p [p] []))) voice))
        (:voices (counterpoint {:cantus (vec cantus) :voices voices :kind kind :seed seed
                                :cantus-in (when (not= :auto cantus-in) cantus-in)
                                :mode (when (not= :auto mode) mode)}))))
;; ---------------------------------------------------------------------------
;; Live: a bar at a time
;; ---------------------------------------------------------------------------

(def ^:private sessions
  "Name -> a live counterpoint (live-start), an atom."
  (atom {}))

(def ^:private live-tries 4)
(def ^:private live-budget 600)

(defn- fresh [{:keys [final mode voices kind seed]}]
  (let [;; the compass a cantus on this final is taken to move in, for the voices' ranges
        span [(- final 2) (+ final 7) final]
        ctx  (context {:cantus span :voices voices :kind kind :mode mode
                       :cantus-in (when (< 2 voices) :tenor)})]
    {:ctx (assoc ctx :live? true :budget live-budget)
     :st {} :bars 0 :done? false :broken [] :reached {} :seed seed}))

(defn live-start
  "Start (or start over) the live counterpoint `name`, written a bar at a time
   as its cantus comes: `final` the MIDI note the cantus will end on, `mode`
   (:dorian ...), `voices` 2-4 with the cantus, `kind` 1, 2, 3 or 5 for the
   top added voice (the 4th kind needs the next bar before this one sounds),
   `seed`."
  [name final mode voices kind seed]
  (when-not (#{1 2 3 5} kind)
    (throw (ex-info "counterpoint: live, the kind is 1, 2, 3 or 5" {:kind kind})))
  (let [opts {:final final :mode mode :voices voices :kind kind :seed seed}]
    (swap! sessions assoc name (atom (assoc (fresh opts) :opts opts)))
    name))

(defn- session [name]
  (or (@sessions name)
      (throw (ex-info (str "counterpoint: no live counterpoint " name ", start it with live-start") {}))))

(defn- cantus-event [ctx b m]
  (let [cands (iv/candidates (:m (:final ctx)) (:mode ctx) [m m])]
    {:n (or (first cands) {:m m :d (:d (iv/note (:ks ctx) (dec m)))})
     :on (* 8 b) :len 8 :bar b}))

(defn- solve-bars
  "st with bars bs of the added voices filled without breaking a rule, or nil."
  [ctx st bs budget seed]
  (let [ctx (assoc ctx :budget budget :steps (atom 0) :rng (doto (atom nil) (rcore/seed! seed)))]
    (some-> (first (run 1 [q] (searcho ctx st (for [b bs p (order (:parts ctx))] [b p]) q))) deref)))

(defn- neighbours
  "The cantus notes likeliest to follow m: a step down and a step up in the mode."
  [ctx m]
  (let [ms (map :m (iv/candidates (:m (:final ctx)) (:mode ctx) [(- m 2) (+ m 2)]))]
    (remove nil? [(first (sort > (filter #(< % m) ms))) (first (sort (filter #(> % m) ms)))])))

(defn- with-bar
  "st plus bar b of from, placed again so that what each note still has to
   do is judged against st alone."
  [ctx st from b]
  (reduce (fn [st p]
            (reduce (fn [st e] (second (r/violations ctx st p (dissoc e :dis) false)))
                    st
                    (filter #(= b (:bar %)) (get from p))))
          st
          (order (:parts ctx))))

(defn- candidates
  "[solutions for bar b, the cantus notes that may follow]. Some are found on
   their own, some together with a next bar for each of those notes, so the
   search can go back into bar b to make the next one possible; the bar
   before the last is found with the last, on the final."
  [ctx ci st b m seed]
  (let [nexts (if (= (+ b 2) (:n ctx)) [(:m (:final ctx))] (when (> (:n ctx) (inc b)) (neighbours ctx m)))
        with  (fn [m'] (update st ci conj (cantus-event ctx (inc b) m')))
        alone (keep #(solve-bars ctx st [b] live-budget (+ seed %)) (range live-tries))
        ;; the cadence is where a search most often finds nothing: try harder there
        [tries budget] (if (= (+ b 2) (:n ctx)) [3 4000] [1 (* 3 live-budget)])
        pairs (for [m' nexts
                    i  (range tries)
                    :let [both (solve-bars ctx (with m') [b (inc b)] budget (+ seed i))]
                    :when both]
                (with-bar ctx st both b))]
    [(distinct (concat alone pairs)) nexts]))

(defn- ahead
  "How many of nexts leave st a next bar."
  [ctx ci st b nexts seed]
  (count (for [m' nexts
               :when (solve-bars ctx (update st ci conj (cantus-event ctx (inc b) m')) [(inc b)]
                                 ;; the last bar is worth the longest look
                                 (if (= (+ b 2) (:n ctx)) 2000 live-budget) seed)]
           m')))

(defn- forced-bar
  "A bar that breaks as few rules as it can, a whole note a voice, and the
   rules it breaks -- for when no bar keeps them all."
  [ctx st b]
  (reduce (fn [[st broken] p]
            (let [prev  (some-> (r/last-attack st p) :n :m)
                  tried (for [n (get-in ctx [:parts p :cands])
                              :let [ctx' (assoc ctx :steps (atom 0))
                                    [vs st'] (r/violations ctx' st p {:n n :on (* 8 b) :len 8 :bar b})]]
                          [(count vs) (if prev (abs (- (:m n) prev)) 0) st' vs])
                  [_ _ st' vs] (first (sort-by (fn [[c d]] [c d]) tried))]
              [st' (into broken (map #(assoc % :bar b) vs))]))
          [st []]
          (order (:parts ctx))))

(defn- next-bar
  "session with one more bar: the cantus note m, and against it the best of a
   few solutions -- one the likely next notes can follow, then the fewest
   penalties. ending? says the cantus is closing: the bar with m the final is
   the last, the one before it the cadence."
  [{:keys [ctx st bars seed] :as s} m ending?]
  (let [b    bars
        last? (and ending? (= (mod m 12) (mod (:m (:final ctx)) 12)))
        ctx  (assoc ctx :n (cond last? (inc b) ending? (+ b 2) :else (+ b 1000)))
        ci   (first (keep-indexed #(when (:cantus? %2) %1) (:parts ctx)))
        st   (update st ci (fnil conj []) (cantus-event ctx b m))
        [found nexts] (candidates ctx ci st b m (+ seed (* 100 b)))
        best (first (sort-by (fn [st'] [(- (ahead ctx ci st' b nexts seed))
                                        (r/penalty ctx st')])
                             found))
        [st' broken] (if best [best []] (forced-bar ctx st b))]
    (assoc s :st st' :bars (inc b) :done? (boolean last?) :broken (into (:broken s) broken))))

(defn- leaf [e]
  (let [dur (/ (:len e) 8)]
    (if (:n e)
      (d/pitched nil nil dur [(:m (:n e))])
      (d/rest* nil nil dur))))

(defn- heed
  "ending as mu gives it: a flag or a number, a key nobody set being no."
  [ending]
  (not (contains? #{nil false 0} (if (keyword? ending) nil ending))))

(defn- note-of [m]
  (when-not (number? m)
    (throw (ex-info (str "counterpoint: the cantus note is a MIDI number, got " m " -- 62 :cantus T! sets it") {})))
  (long m))

(defn live-bar
  "The next bar of the live counterpoint `name` against the cantus note `note`:
   a seq of leaves for each voice, top to bottom -- or [] after the last bar.
   `ending` true (or 1) once the cantus closes: its final is then the last bar."
  [name note ending]
  (let [a (session name)]
    (locking a
      (if (:done? @a)
        []
        (let [s (reset! a (next-bar @a (note-of note) (heed ending)))
              b (dec (:bars s))]
          (vec (for [p (range (:nv (:ctx s)))]
                 (mapv leaf (filter #(= b (:bar %)) (get (:st s) p))))))))))

(defn live-leaf
  "For a voice that is a function of onset: the leaf of voice `part` (0 the
   top) at `onset`, the bar it is in written when the first voice reaches it,
   against the cantus note `note` as it is then; [] after the last bar, which
   ends the voice. A voice that asks for onset 0 again after playing on starts
   the piece over.

     : cp ( $onset $part -- leaf ) :lc $part $onset :cantus :ending jeppesen/live-leaf ;"
  [name part onset note ending]
  (let [a (session name)]
    (locking a
      ;; a voice asks for onset 0 twice as it starts, so only one that got
      ;; further and is back at 0 has been started again
      (when (and (zero? onset) (pos? (get (:reached @a) part 0)))
        (reset! a (assoc (fresh (:opts @a)) :opts (:opts @a))))
      (swap! a update-in [:reached part] (fnil max 0) onset)
      (let [b (long onset)]
        (while (and (<= (:bars @a) b) (not (:done? @a)))
          (reset! a (next-bar @a (note-of note) (heed ending))))
        ;; = and not ==, which here is core.logic's unification
        (if-let [e (first (filter #(= (* 8 b) (:on %)) (get (:st @a) part)))]
          (leaf e)
          [])))))

(defn live-broken
  "The rules the live counterpoint `name` had to break so far, with their bars."
  [name]
  (mapv #(select-keys % [:rule :bar]) (:broken @(session name))))
