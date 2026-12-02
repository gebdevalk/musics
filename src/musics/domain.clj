(ns musics.domain
  "Domain model for musical parts.
   - Leaf, Rest, Drum, Bar are plain, :type-tagged maps (see fold-node
     below) -- no print-method of their own, so pr-str/EDN-round-trip
     their real data directly, same as containers already did.
   - Iterator remains an immutable record.
   - Containers are plain maps with :type, :id, :context, :children (vector).
   - No atoms inside nodes — all data is plain."
  (:require [musics.domain.context :as c]
            [musics.common.music-elements :as el]))

;; ============================================================
;; Leaf types
;;
;; Plain :type-tagged maps, not records -- deliberately: a record needs a
;; print-method override to avoid dumping raw field data at the REPL/into
;; pr-str, and that override is exactly what made musics.persist's
;; freeze/thaw necessary for these four types in the first place. A plain
;; map has no such override to begin with, so pr-str already emits real,
;; readable data -- see the fold-node/persist docstrings for the other
;; half of this (Context still holds atoms, so it's still not directly
;; EDN-readable; that's an orthogonal, still-real obstacle these four
;; types never had).
;; ============================================================

(declare rest*)

(defn pitched
  "Create a :PITCHED leaf (a note is one pitch, a chord several).
   duration should be a Ratio (Clojure fraction).
   pitches is a vector of ints (MIDI note numbers); with none it is
   silence, so a Rest of the same duration."
  ([id context duration pitches]
   (if (empty? pitches)
     (rest* id context duration)
     {:type :PITCHED :id id :context context :duration duration
      :pitches (vec pitches) :articulation nil :dynamic nil
      :modifiers [] :tied false}))
  ([id context duration pitches articulation dynamic modifiers tied]
   (if (empty? pitches)
     (rest* id context duration)
     {:type :PITCHED :id id :context context :duration duration
      :pitches (vec pitches) :articulation articulation :dynamic dynamic
      :modifiers (vec modifiers) :tied (boolean tied)})))

(defn rest*
  "Create a Rest (silent duration). tied: the note before it goes on through it
   (a hold the engine makes of it when a note is open, else silence)."
  ([id context duration] {:type :REST :id id :context context :duration duration})
  ([id context duration tied]
   (cond-> {:type :REST :id id :context context :duration duration} tied (assoc :tied true))))

(defn drum
  "Create a Drum (unpitched percussive event). program is its GM drum
   key, or a vector of keys for one layered stroke (x8\\36,39)."
  ([id context duration program]
   {:type :DRUM :id id :context context :duration duration :program program}))

(defn skeleton
  "Create a skeleton -- :LEAF itself, a leaf that is nothing more than its time:
   a duration and, when the note goes on into the next, a tie. A time-based
   generator makes it (the half product that has only the when and how long);
   mu's zip makes of it a :PITCHED (a pitch gives a note or a chord), a :DRUM
   or, with no sound, a :REST. value is what the grid slot it came from held
   (0/1 for a plain onset grid, a wider range for a weighted one), untyped here:
   a caller interprets it. Never played as it is."
  ([id context duration] (skeleton id context duration nil false))
  ([id context duration value] (skeleton id context duration value false))
  ([id context duration value tied]
   (cond-> {:type :LEAF :id id :context context :duration duration}
     (some? value) (assoc :value value)
     tied          (assoc :tied true))))

(defn pattern-node
  "Create a :PATTERN: a drum pattern (musics.pattern) as one part, a container like a parallel whose
   children are tracks ({:type :TRACK :program key :values \"x...\"}, written out or the id of one
   stored), all as long as :length cells (a sixteenth note each), with the :meter {:num :den} that
   makes its bars (4/4 when none). The engine reads it cell by cell (musics.events/walk-pattern) and
   plays it once; a repeat around it repeats it, like any part. Its duration, one pass, is on its
   context as every container's."
  [id context pat]
  (-> pat
      (assoc :type :PATTERN :id id :context (or context (c/context)))
      (update :children #(vec (or % [])))
      (as-> n (assoc-in n [:context :duration] (/ (:length n) 16)))))

(defn track-node
  "A :TRACK stored by itself: a drum's cells, the part X[ kick x...x... ] is. A container with no
   children, so it is stored and found as any part is."
  [id context program values]
  {:type :TRACK :id id :context (or context (c/context)) :children [] :program program :values values})

(defn bar
  "Create a Bar (unpitched zero duration signal event)."
  ([count] {:type :BAR :count count :duration 0}))

(defn jump
  "Create a navigation mark, zero duration: kind :segno ($), :ds, :dc,
   :fine, :coda or :simile (./.) -- see play-segments for how they play."
  [kind] {:type :JUMP :jump kind :duration 0})

;; ============================================================
;; Iterator (deferred-expansion wrapper)
;; ============================================================

(defrecord Iterator [type id context source params])

(defn iterator
  "Create an Iterator — a lazy traversal wrapper around a source Composite.
   type   — :REPEAT, :TREMOLO, etc.
   source — the walked Composite (sequence content)
   params — e.g. {:count 4, :repeat-type :volta, :alternative Composite}"
  [type id context source params]
  (->Iterator type id context source (or params {})))

(defn iterator? [x] (instance? Iterator x))

(defmethod print-method Iterator [^Iterator it ^java.io.Writer w]
  (.write w "#<Iterator ")
  (.write w (name (:type it)))
  (.write w " ")
  (.write w (pr-str (:id it)))
  (when-let [c (:count (:params it))]
    (.write w (str " ×" c)))
  (.write w ">"))

;; ============================================================
;; Predicates
;; ============================================================

(defn pitched? [x] (= :PITCHED (:type x)))

;; The leaves: every terminal element with a duration (and a tie). :LEAF itself is the
;; skeleton, a leaf that is nothing more yet; zip makes of it a :PITCHED (a note is one
;; pitch, a chord several), a :DRUM, or a :REST.
(def leaf-types
  (-> (make-hierarchy) (derive :PITCHED :LEAF) (derive :REST :LEAF) (derive :DRUM :LEAF)))
(defn leaf? [x] (and (map? x) (isa? leaf-types (:type x) :LEAF)))
(defn rest?  [x] (= :REST  (:type x)))
(defn drum?  [x] (= :DRUM  (:type x)))
(defn pattern? [x] (= :PATTERN (:type x)))
(defn track? [x] (= :TRACK (:type x)))
(defn skeleton? [x] (= :LEAF (:type x)))
(defn bar?   [x] (= :BAR   (:type x)))
(defn jump?  [x] (= :JUMP  (:type x)))
(defn jump-text [x] ({:segno "$" :ds "DS" :dc "DC" :fine "Fine" :coda "Coda" :simile "./."} (:jump x)))

(defn container? [x] (and (map? x) (contains? x :children)))

(defn part?
  "True if x is any musical part (leaf, rest, drum, skeleton, container, or iterator)."
  [x]
  (or (pitched? x) (rest? x) (drum? x) (skeleton? x) (container? x) (iterator? x)))

;; ============================================================
;; Container helpers
;; ============================================================

(defn children
  "Return children of a container, resolving keyword IDs via repo."
  [repo x]
  (mapv (fn [child]
          (if (keyword? child)
            (get repo child)
            child))
        (:children x)))

;(defmethod print-method Composite [^Composite c ^java.io.Writer w]
;  (let [inner (str/join " " (map #(str (type %)) (composite-children c)))]
;    (case (:type c)
;      :SEQ (str "[ " inner " ]")
;      :PAR (str "<< " inner " >>")
;      :ALGO (str "'[ " inner " ]'")
;      :QLIST (str "'( " inner " )")
;      :LIST (str "( " inner " )")
;      :SCORE (str "Score[" (:id c) " " inner " ]")
;      (str "( " inner " )"))))

;; ============================================================
;; Transform / mutate (immutable helpers)
;; ============================================================

(defn mutate
  "Return a new version of part with updated fields.
   Like Python's dataclasses.replace."
  [part & kvs]
  (apply assoc part kvs))

(defn transform
  "Apply fns left-to-right to part."
  [part & fns]
  (reduce (fn [p f] (f p)) part fns))

(defn transpose
  "Return a fn that transposes pitches by semitones."
  [semitones]
  (fn [part]
    (if (:pitches part)
      (update part :pitches #(mapv (partial + semitones) %))
      part)))

(defn invert
  "Return a fn that inverts pitches around an axis pitch (mirror:
   new = 2*axis - old) -- the classical inversion transform, transpose's
   usual partner. With no axis given, each part is inverted around the
   rounded mean of its own pitches instead -- a chord folds around its
   own center; a single-pitch leaf is unchanged (its only pitch is its
   own mean)."
  ([]
   (fn [part]
     (if (seq (:pitches part))
       (let [mean (Math/round (double (/ (reduce + (:pitches part)) (count (:pitches part)))))]
         ((invert mean) part))
       part)))
  ([axis]
   (fn [part]
     (if (:pitches part)
       (update part :pitches #(mapv (partial - (* 2 axis)) %))
       part))))

;; ============================================================
;; Scale-degree helpers -- public: shared by tonal-invert/tonal-
;; transpose/tonal-harmonize/snap-to-scale below, and directly useful on
;; their own for algorithmic composition working in degree-space (a
;; generator reasons in plain degree-index integers -- ordinary +/map/
;; iterate, no leaf/model involvement at all -- and only touches these
;; two at the boundary: pitch->degree-index to start from existing
;; material, degree-index->pitch/degree-leaf to materialize real leaves
;; once it's done). Degree is deliberately never *stored* on a leaf --
;; it's only meaningful relative to a key, and a leaf doesn't own one
;; (the context above it does, and that can change), so a stored degree
;; would either silently go stale under a key change or need the key
;; stored redundantly alongside it. Computing it fresh from :pitches on
;; demand, same principle ctx-value already uses for context, avoids
;; that entirely -- there's nothing here expensive enough to be worth
;; caching the way part-duration is.
;; ============================================================

(defn scale-pitch-classes
  "ks's scale (a musics.common.music-elements Key) as a sorted, deduplicated
   0..11 pitch-class vector. key-pitches walks scale steps cumulatively
   from the tonic's own pitch-class WITHOUT wrapping at 12 (e.g. G major
   -> [7 9 11 12 14 16 18], not [7 9 11 0 2 4 6]) -- correct for reading
   off absolute intervals above the tonic, but not directly comparable
   to an arbitrary pitch's own (mod 12) pitch-class without normalizing
   it the same way first, which is what this does."
  [ks]
  (vec (sort (distinct (map #(mod % 12) (el/key-pitches ks))))))

(defn pitch->degree-index
  "Absolute MIDI pitch -> scale-degree index against scale-pcs (from
   scale-pitch-classes) -- spans octaves, so consecutive scale degrees
   are consecutive integers. A pitch not on the scale snaps up to the
   nearest scale tone first, wrapping to the next octave's lowest degree
   if it's above every scale tone in its own octave."
  [scale-pcs pitch]
  (let [n      (count scale-pcs)
        pc     (mod pitch 12)
        octave (quot pitch 12)
        idx    (.indexOf scale-pcs (int pc))]
    (if (neg? idx)
      (let [nearest (some #(when (>= % pc) %) scale-pcs)]
        (if nearest
          (+ (* octave n) (.indexOf scale-pcs nearest))
          (+ (* (inc octave) n) 0)))
      (+ (* octave n) idx))))

(defn degree-index->pitch
  "The inverse of pitch->degree-index: a scale-degree index -> absolute
   MIDI pitch, against scale-pcs (from scale-pitch-classes)."
  [scale-pcs index]
  (+ (* (Math/floorDiv (int index) (count scale-pcs)) 12)
     (nth scale-pcs (Math/floorMod (int index) (count scale-pcs)))))

(defn degree-leaf
  "Create a Leaf from scale-degree index/indices instead of absolute
   pitches -- ks is a musics.common.music-elements Key, degree-or-degrees a
   single scale-degree index (a note) or a vector of them (a chord), in
   the same octave-spanning space pitch->degree-index/degree-index->
   pitch use. Converts immediately via degree-index->pitch and returns
   an ordinary Leaf, :pitches only -- ks and the degrees themselves are
   never retained on it, same shape as any other leaf (see the section
   comment above for why)."
  ([id context ks duration degree-or-degrees]
   (degree-leaf id context ks duration degree-or-degrees nil nil [] false))
  ([id context ks duration degree-or-degrees articulation dynamic modifiers tied]
   (let [scale-pcs (scale-pitch-classes ks)
         degrees   (if (sequential? degree-or-degrees) degree-or-degrees [degree-or-degrees])]
     (pitched id context duration (mapv (partial degree-index->pitch scale-pcs) degrees)
           articulation dynamic modifiers tied))))

(defn tonal-invert
  "Return a fn that inverts pitches around axis in SCALE STEPS rather
   than semitones: each pitch's degree-distance from axis within ks's
   scale (a musics.common.music-elements Key) is reflected to the other side
   and mapped back onto the scale. Unlike invert, the semitone span of
   an inverted interval can differ from the original -- it follows
   whatever interval pattern ks's scale actually has at that point
   (e.g. a major third above the axis can reflect to a minor third
   below it, if the scale isn't symmetric there -- this is the real,
   textbook behavior of tonal inversion, not an approximation of it).
   A pitch not already on the scale snaps up to the nearest scale tone
   first (see pitch->degree-index). A no-op if ks's scale is empty."
  [ks axis]
  (let [scale-pcs (scale-pitch-classes ks)]
    (if (zero? (count scale-pcs))
      (fn [part] part)
      (let [axis-idx (pitch->degree-index scale-pcs axis)]
        (fn [part]
          (if (:pitches part)
            (update part :pitches
                    #(mapv (fn [p]
                             (degree-index->pitch
                               scale-pcs (- (* 2 axis-idx) (pitch->degree-index scale-pcs p))))
                           %))
            part))))))

(defn tonal-transpose
  "Return a fn that transposes pitches by steps SCALE DEGREES rather
   than semitones -- diatonic transposition, tonal-invert's partner. The
   actual semitone span depends on where in ks's scale (a musics.common.music-
   elements Key) each pitch sits (e.g. transposing up a third in C
   major: C->E is 4 semitones, D->F is 3) -- this is the real behavior
   of a classical melodic \"sequence\" (a motif repeated at successive
   scale degrees, e.g. (iterate (tonal-transpose ks 1) motif)), which
   plain transpose (semitone-based) only approximates. Same out-of-
   scale/empty-scale handling as tonal-invert."
  [ks steps]
  (let [scale-pcs (scale-pitch-classes ks)]
    (if (zero? (count scale-pcs))
      (fn [part] part)
      (fn [part]
        (if (:pitches part)
          (update part :pitches
                  #(mapv (fn [p]
                           (degree-index->pitch
                             scale-pcs (+ steps (pitch->degree-index scale-pcs p))))
                         %))
          part)))))

(defn snap-to-scale
  "Return a fn that quantizes each pitch onto ks's scale (a musics.common.music-
   elements Key) -- a pitch already on the scale is unchanged, one that
   isn't snaps up to the nearest scale tone (pitch->degree-index's own
   policy). Useful after a chromatic transform (plain invert/transpose)
   to pull the result back onto the key. A no-op if ks's scale is empty."
  [ks]
  (let [scale-pcs (scale-pitch-classes ks)]
    (if (zero? (count scale-pcs))
      (fn [part] part)
      (fn [part]
        (if (:pitches part)
          (update part :pitches
                  #(mapv (fn [p] (degree-index->pitch scale-pcs (pitch->degree-index scale-pcs p))) %))
          part)))))

(defn tonal-harmonize
  "Return a fn that adds a scale-relative harmony pitch (steps scale
   degrees above -- or below, for negative steps) to each of a part's
   own pitches, turning a single note into a dyad (or thickening an
   existing chord by one more voice per pitch). The original pitches
   are kept, not replaced -- contrast tonal-transpose, which moves them
   instead of adding to them. Result pitches come back sorted low to
   high. A no-op if ks's scale is empty."
  [ks steps]
  (let [scale-pcs (scale-pitch-classes ks)]
    (if (zero? (count scale-pcs))
      (fn [part] part)
      (fn [part]
        (if (:pitches part)
          (update part :pitches
                  (fn [ps]
                    (vec (sort (mapcat (fn [p]
                                          [p (degree-index->pitch
                                               scale-pcs (+ steps (pitch->degree-index scale-pcs p)))])
                                        ps)))))
          part)))))

(defn times
  "Return a fn that multiplies the duration."
  [factor]
  (fn [part]
    (if (:duration part)
      (update part :duration #(* % factor))
      part)))

(defn to-tuplet
  "Scale duration by factor — e.g. 2/3 for triplet."
  [factor]
  (fn [part]
    (if (:duration part)
      (update part :duration #(/ % factor))
      part)))

(defn to-triplet
  "Shorthand for (to-tuplet 3/2) — 3 notes in the time of 2."
  []
  (to-tuplet 3/2))

(defn dotted
  "Return a fn that dots the duration."
  []
  (fn [part]
    (if (:duration part)
      (update part :duration #(* % 3/2))
      part)))

(defn dynamic
  "Return a fn that shifts a leaf's own :dynamic offset (added on top of
   the sampled context volume at resolve time -- see resolve-leaf in
   musics.domain.resolve) by delta. No-op for anything without a :dynamic
   field (Rest/Drum/containers)."
  [delta]
  (fn [part]
    (if (contains? part :dynamic)
      (update part :dynamic (fnil + 0) delta)
      part)))

;; ============================================================
;; Duration calculation (recursive, computed on demand)
;; ============================================================

;; ============================================================
;; Volta endings
;; ============================================================

(defn volta-endings
  "A volta repeat's endings, as LilyPond groups them: alternative
   [[e1] [e2]] -- every element a container -- gives each, a single
   volta [ ... ] itself; none for another repeat or no ending."
  [repo iter]
  (let [{:keys [alternative]} (:params iter)]
    (if-not (and alternative (not= :TREMOLO (:type iter)))
      []
      (let [kids (children repo alternative)]
        (if (and (seq kids) (every? container? kids)) (vec kids) [alternative])))))

(defn ending-for
  "Which of k endings pass i (0-based) of n plays, LilyPond's rule: the
   last pass the last ending, the passes before it the ones before, the
   earliest passes sharing the first."
  [k n i]
  (max 0 (- i (- n k))))

(defn- simile-bar
  "[from to) of the bar ./. at index j repeats: between the bar line
   right before it and the one before that (or the start). ./. fills its
   bar alone: a bar line or the end comes after it."
  [children j bad]
  (let [b (dec j)]
    (when-not (and (>= b 0) (bar? (children b)))
      (bad "./. comes right after a bar line"))
    (when-not (or (= (inc j) (count children)) (bar? (children (inc j))))
      (bad "./. fills its bar alone: a bar line or the end comes after it"))
    (let [a (inc (or (some #(when (bar? (children %)) %) (range (dec b) -1 -1)) -1))]
      (when (= a b) (bad "./. has no bar before it to repeat"))
      [a b])))

(defn- unfold-similes
  "Range [a b) with every ./. in it replaced by the bar it repeats."
  [children [a b] bad]
  (let [js (filter #(= :simile (:jump (children %))) (range a b))]
    (if (empty? js)
      [[a b]]
      (let [j (first js)]
        (concat [[a j]]
                (unfold-similes children (simile-bar children j bad) bad)
                (unfold-similes children [(inc j) b] bad))))))

(defn play-segments
  "The order a sequence's children (a vector) play in, as [from to)
   index ranges. Without DS or DC, [[0 n]]. With one: up to it, then
   from just after the segno ($, for DS) or from the start (DC) -- to
   Fine if there is one; else to the first Coda, going on after the
   second; else to the end, past the jump without taking it again. A ./.
   plays the bar before it once more. Throws on marks that can't be
   played that way."
  [children]
  (let [n     (count children)
        marks (reduce-kv (fn [m i c] (if (jump? c) (update m (:jump c) (fnil conj []) i) m))
                         {} children)
        bad   #(throw (ex-info (str "can't play these marks: " %) {:marks marks}))]
    (if (empty? marks)
      [[0 n]]
      (let [{[segno :as segnos] :segno [fine :as fines] :fine codas :coda} marks
            jumps (concat (:ds marks) (:dc marks))
            j     (first jumps)
            segs
            (cond
              (next segnos)                    (bad "more than one $")
              (next jumps)                     (bad "more than one DS or DC")
              (next fines)                     (bad "more than one Fine")
              (not (#{0 2} (count codas)))     (bad "Coda is written twice: where to leave, and the coda")
              (and fine (seq codas))           (bad "Fine and Coda together")
              (nil? j)                         [[0 n]]
              (and (:ds marks) (nil? segno))   (bad "DS without $")
              (and (:ds marks) (> segno j))    (bad "$ after DS")
              :else
              (let [start (if (:ds marks) (inc segno) 0)
                    [c1 c2] codas]
                (cond
                  fine (if (< start fine j)
                         [[0 j] [start fine]]
                         (bad "Fine belongs between the place jumped back to and the jump"))
                  c1   (if (and (<= start c1 j) (> c2 j))
                         [[0 j] [start c1] [(inc c2) n]]
                         (bad "the first Coda belongs before the jump, the second after it"))
                  :else [[0 j] [start n]])))]
        (if (:simile marks)
          (vec (remove (fn [[a b]] (= a b)) (mapcat #(unfold-similes children % bad) segs)))
          segs)))))

(declare duration)

(defn written-position
  "Where index i of children (a vector) is written: the summed
   durations before it."
  [repo children i]
  (reduce + 0 (map #(duration repo %) (subvec children 0 i))))

(defn duration
  "Return the total duration of any part (leaf or container).

   If a repo is provided, it resolves keyword IDs to containers.
   If no repo is given, it assumes the part is fully self-contained (or a leaf).

   (duration leaf)                     ; => 1/4
   (duration repo :s1)                 ; => duration of container with that ID
   (duration repo container-map)       ; => sum of all children
   (duration repo child-id-keyword)    ; => resolves recursively"
  ([part]
   (duration nil part))
  ([repo part]
   (cond
     ;; --- Leaf / Rest / Drum / Pulse ---
     (or (pitched? part) (rest? part) (drum? part) (skeleton? part))
     (:duration part 0)

     ;; --- a drum pattern: its cells are sixteenth notes; a track stored by itself is one row of it
     (pattern? part) (/ (:length part) 16)
     (track? part)   (/ (count (:values part)) 16)

     ;; --- Container: dispatch on type ---
     (container? part)
     (case (:type part)
       ;; Parallel — all children start at same time, total = max
       :PAR (reduce (fn [acc child] (max acc (duration repo child)))
                    0
                    (children repo part))
       ;; Default: sequential — sum children durations (SEQ, LIST, ALGO,
       ;; DATA, QUOTE, etc.), in the order they play (play-segments); a
       ;; choose [ … ] plays one of them, so its longest
       (let [kids (children repo part)]
         (if (or (:choose part) (:alternate part))
           (reduce (fn [acc child] (max acc (duration repo child))) 0 kids)
         (reduce (fn [acc [a b]] (+ acc (written-position repo (subvec kids a b) (- b a))))
                 0
                 (play-segments kids)))))

     ;; --- Iterator: its source :count times, each pass followed by its
     ;; volta ending (volta-endings, ending-for) -- what musics.events
     ;; plays. An endless one (:count :infinite) has no finite length; it
     ;; counts as 0 so sums and maxima stay finite.
     (iterator? part)
     (let [n (or (:count (:params part)) 1)]
       (if (= n :infinite)
         0
         (let [ends (volta-endings repo part) k (count ends)]
           (+ (* n (duration repo (:source part)))
              (if (pos? k)
                (reduce + (map #(duration repo (nth ends (ending-for k n %))) (range n)))
                0)))))

     ;; --- Keyword ID (look it up in repo, then recurse) ---
     (keyword? part)
     (if repo
       (recur repo (get repo part))
       0)

     ;; --- Any other map with a :duration field ---
     (map? part)
     (:duration part 0)

     ;; --- Fallback ---
     :else 0)))

(defn written-duration
  "A container's length as written, each child once and in order --
   where a walk building it stands; a :PAR's, or anything else's, its
   duration."
  [repo part]
  (if (and (container? part) (not= :PAR (:type part)))
    (let [kids (children repo part)] (written-position repo kids (count kids)))
    (duration repo part)))

(defn set-container-duration
  "Stamp a container's final duration, whether it has its own Context to
   cache it on or not. Regular containers (:SEQ/:PAR/etc.) hold it on
   :context, read back via Context's own :duration; a container without a
   Context keeps it as a bare top-level :duration key instead.
   part-duration reads either shape."
  [container dur]
  (if (:context container)
    (update container :context c/set-duration dur)
    (assoc container :duration dur)))

(defn part-duration
  "Get the duration of a part -- O(1), no repo traversal.
   Containers/Iterators: reads pre-computed :duration from Context,
                         set at pop-container time (a container without a
                         Context: a bare top-level :duration key, see
                         set-container-duration above).
   Leaves/Rest/Drum:     reads :duration field directly.
   Returns 0 if not yet set."
  [part]
  (cond
    (container? part) (or (get-in part [:context :duration]) (:duration part) 0)
    (iterator?  part) (or (get-in part [:context :duration]) 0)
    :else             (or (:duration part) 0)))

;; ============================================================
;; Pitch statistics (recursive, computed once at pop-container time)
;;
;; A simple, unweighted mean pitch per voice -- each chord tone counted
;; as its own data point, not duration-weighted -- used by
;; musics.engine to order simultaneous voices (a :PAR's children, or
;; a play-arg #{...}/(par ...) group) low-to-high before assigning each one a
;; fixed algo-index. {:sum :n} rather than a bare mean is what's baked,
;; so a parent container can (in principle) recombine several children's
;; stats correctly -- a mean of means is wrong unless weighted by count,
;; sum+count composes with plain addition.
;; ============================================================

(defn pitch-stats
  "Recursively sum pitches and count pitched events under part --
   {:sum s :n n}. Mirrors duration's own dispatch shape/style (always
   fully recomputes on container descent rather than trusting a child's
   own already-baked stats, same tradeoff duration itself already makes
   -- called once per pop-container, not a hot path).
   Only a Leaf's own :pitches contribute (a chord's tones each counted
   individually). Rest/Bar contribute nothing (no pitch at all); Drum is
   excluded too -- its :program is a GM percussion note number, not a
   musical pitch, so averaging it in would be meaningless. An Iterator
   contributes its :source's own stats (its :alternative, if any, is
   ignored -- a rare volta-ending case, not worth the extra recursion
   here)."
  ([part] (pitch-stats nil part))
  ([repo part]
   (cond
     (pitched? part)
     {:sum (reduce + (:pitches part)) :n (count (:pitches part))}

     (or (rest? part) (drum? part) (bar? part) (skeleton? part) (pattern? part) (track? part))
     {:sum 0 :n 0}

     (iterator? part)
     (pitch-stats repo (:source part))

     (container? part)
     (reduce (fn [acc child] (merge-with + acc (pitch-stats repo child)))
             {:sum 0 :n 0}
             (children repo part))

     (keyword? part)
     (if repo (recur repo (get repo part)) {:sum 0 :n 0})

     :else {:sum 0 :n 0})))

(defn set-container-pitch-stats
  "Bake stats ({:sum :n}, see pitch-stats) onto container as plain
   top-level keys (:pitch-sum/:pitch-n) -- computed once, at pop-
   container time (musics.input.reader.builder/pop-container,
   alongside set-container-duration), so reading it back later
   (part-pitch-stats/mean-pitch, at :PAR-fork time) is an O(1) field
   read, never a repo-walking recomputation."
  [container stats]
  (assoc container :pitch-sum (:sum stats) :pitch-n (:n stats)))

(defn part-pitch-stats
  "O(1) pitch stats for part -- {:sum :n}. A container reads its own
   baked :pitch-sum/:pitch-n (set-container-pitch-stats); an Iterator
   defers to its :source's baked stats; a Leaf is computed directly
   (cheap -- just its own :pitches); anything else (Rest/Drum/Bar, or a
   keyword not yet resolved) contributes {:sum 0 :n 0}."
  [part]
  (cond
    (container? part) {:sum (get part :pitch-sum 0) :n (get part :pitch-n 0)}
    (iterator? part)  (part-pitch-stats (:source part))
    (pitched? part)      {:sum (reduce + (:pitches part)) :n (count (:pitches part))}
    :else             {:sum 0 :n 0}))

(defn mean-pitch
  "Simple, unweighted mean pitch of part (see part-pitch-stats) -- nil if
   it has no pitched content at all (all rests/drums, or empty)."
  [part]
  (let [{:keys [sum n]} (part-pitch-stats part)]
    (when (pos? n) (/ sum n))))

(defn scale-duration
  "Recursively multiply the duration of a part by factor.
   part may be a Leaf/Rest/Drum/Pulse, a container map, or a keyword id
   into repo. Returns [repo' part'] -- repo' has any nested repo-
   registered containers rescaled in place (by id); part' is the value
   to store at the call site (the same keyword if part was a keyword,
   otherwise the scaled value)."
  [repo part factor]
  (cond
    (or (pitched? part) (rest? part) (drum? part) (skeleton? part))
    [repo (update part :duration * factor)]

    (keyword? part)
    (let [[repo' scaled] (scale-duration repo (get repo part) factor)]
      [(assoc repo' part scaled) part])

    (container? part)
    (let [[repo' new-children]
          (reduce (fn [[r acc] child]
                    (let [[r' child'] (scale-duration r child factor)]
                      [r' (conj acc child')]))
                  [repo []]
                  (:children part))]
      [repo' (-> part
                 (assoc :children new-children)
                 (set-container-duration (* factor (part-duration part))))])

    :else [repo part]))

;; ============================================================
;; fold-node -- generic catamorphism over a domain node
;; ============================================================

(defn- node-kind
  "Classify an already-resolved node for fold-node's own dispatch --
   nil for anything that's neither a recognized part nor a container/
   iterator (e.g. a Data container's plain Int/Float/String/etc values).

   Also recognizes a not-yet-thawed frozen Iterator, tagged
   :record-type :iterator by musics.persist's freeze -- a plain map
   just read back from EDN can never satisfy (instance? Iterator x), so
   a fold walking frozen/serialized data (thaw) needs this second way to
   still dispatch it to the :iterator handler. Never set on anything
   live, so this never affects a fold over the real domain tree (describe,
   or freeze itself)."
  [x]
  (cond
    (container? x)                         :container
    (or (iterator? x)
        (= :iterator (:record-type x)))    :iterator
    (pitched? x)      :leaf
    (rest? x)      :rest
    (drum? x)      :drum
    (skeleton? x)  :skeleton
    (bar? x)       :bar
    (jump? x)      :bar
    :else          nil))

(defn fold-node
  "Generic catamorphism (fold) over a domain node -- a functional
   Visitor: fold-node itself owns structure (recursing into a
   container's :children / an iterator's :source+:alternative,
   resolving and classifying each child); handlers is the algebra, one
   function per node-kind, deciding what that node's own data becomes in
   whatever shape this particular fold produces. Missing keys default to
   returning the node unchanged (:missing defaults to (constantly nil)).

     :container (fn [node folded-children] ...) -- folded-children is a
                 vector of {:kind :child :result}, in :children order,
                 kind one of :container :iterator :leaf :rest :drum :skeleton
                 :bar :ref :missing. :ref is a keyword child resolve-ref
                 chose not to resolve (see below) -- :result is that
                 keyword, unchanged.
     :iterator  (fn [node {:keys [source alternative]}] ...) -- source/
                 alternative are already folded the same way (alternative
                 nil if the iterator has none).
     :leaf :rest :drum :skeleton :bar
                 (fn [node] ...) -- terminal, nothing to recurse into.
     :missing   (fn [raw-child] ...) -- raw-child is the original keyword
                 a genuine resolution attempt (see resolve-ref) came back
                 nil for.

   resolve-ref (default identity) resolves a keyword child. A caller
   walking an already-resolved, self-contained subtree (freeze/thaw)
   leaves it as identity, so a keyword child is never touched and comes
   back as :kind :ref -- distinguished from :missing by resolve-ref
   returning the same keyword back unchanged (declined) vs nil (a real
   lookup that failed). A caller walking a live repo (describe) supplies
   real lookup, so :ref never arises there -- every keyword either
   resolves or is genuinely :missing.

   Returns nil for a nil node (an unresolvable root -- the one case a
   caller resolves before ever calling fold-node)."
  [node handlers & {:keys [resolve-ref] :or {resolve-ref identity}}]
  (letfn [(run [n k]
            (case k
              :container (let [folded (mapv fold-child (:children n))]
                           ((:container handlers) n folded))
              :iterator  (let [alt (get-in n [:params :alternative])]
                           ((:iterator handlers) n
                            {:source      (:result (fold-child (:source n)))
                             :alternative (when alt (:result (fold-child alt)))}))
              ((get handlers k (fn [node] node)) n)))
          (fold-child [raw]
            (if (keyword? raw)
              (let [resolved (resolve-ref raw)]
                (cond
                  (= raw resolved) {:kind :ref :child raw :result raw}
                  (nil? resolved)  {:kind :missing :child raw
                                    :result ((get handlers :missing (constantly nil)) raw)}
                  :else            (let [k (node-kind resolved)]
                                     {:kind k :child resolved :result (run resolved k)})))
              (let [k (node-kind raw)]
                {:kind k :child raw :result (run raw k)})))]
    (when (some? node)
      (run node (node-kind node)))))

;; ============================================================
;; Structure report
;; ============================================================

(def ^:private describe-handlers
  "fold-node algebra for `describe` -- containers/iterators are the only
   structural kinds; everything else (leaf/rest/drum/bar, or a Data
   container's plain scalar values, which fold-node classifies as nil)
   is atomic content: counted in :leaf-count, never listed. A dangling
   reference reports as a :MISSING placeholder instead of silently
   vanishing or crashing the caller."
  {:container (fn [node folded]
                (let [structural? (comp #{:container :iterator :missing} :kind)
                      structural  (filterv structural? folded)]
                  {:type       (:type node)
                   :id         (:id node)
                   :duration   (part-duration node)
                   :leaf-count (- (count folded) (count structural))
                   :children   (mapv :result structural)}))
   :iterator  (fn [node {:keys [source alternative]}]
                (cond-> {:type        :ITER
                         :id          (:id node)
                         :iter-type   (:type node)
                         :count       (:count (:params node))
                         :repeat-type (:repeat-type (:params node))
                         :duration    (part-duration node)
                         :source      source}
                  alternative (assoc :alternative alternative)))
   :missing   (fn [raw-child] {:type :MISSING :id raw-child})})

(defn describe
  "Abbreviated structural report from root-id: containers and iterators
   only -- leaves/rests/drums are counted, never listed individually.
   Returns a nested map (not a printed string), so callers can pr-str,
   pretty-print, or diff it:

     {:type :SEQ :id :verse :duration 1/2 :leaf-count 4 :children [...]}
     {:type :ITER :id :R.1 :iter-type :REPEAT :repeat-type :unfold
      :count 4 :source {...}}
     {:type :ITER :id :R.2 :iter-type :REPEAT :repeat-type :volta
      :count 2 :source {...} :alternative {...}}
     {:type :MISSING :id :verse}  ;; a reference not yet resolvable in repo"
  [repo root-id]
  (fold-node (get repo root-id) describe-handlers
             :resolve-ref (fn [child] (get repo child))))

(def ^:private brackets
  "The surface grammar's brackets (musics.ebnf). A type with no bracket
   of its own -- a transient wrapper, never registered, so never reached
   here in practice -- falls back to ( )."
  {:SEQ     ["[" "]"]
   :PAR     ["{" "}"]
   :DATA    ["'[" "]"]
   :CONTEXT ["^{" "}"]
   :ROOT    ["[" "]"]})

(defn- bracket-for [type]
  (get brackets type ["(" ")"]))

(defn- iter-header
  "Render an :ITER node's header the way the grammar writes it --
   repeat unfold/volta N, or repeat tremolo N -- followed (in
   print-structure) by its source block."
  [node]
  (case (:iter-type node)
    :REPEAT  (str "repeat " (:count node))
    :TREMOLO (str "repeat tremolo " (:count node))
    (str (name (:iter-type node)) (when (:count node) (str " ×" (:count node))))))

(defn print-structure
  "Pretty-print (describe repo root-id) as an indented tree using the same
   brackets as the surface grammar, e.g.:

     [ :song  dur 3/2
       [ :verse  dur 1/2  (4 leaves) ]
       repeat 2  dur 1/2
         [ :chorus  dur 1/4  (2 leaves) ]
     ]

   A repeat with an alternative ending renders the alternative
   as a block after the main source, as it's written in text. A dangling/forward reference (an id not yet resolvable
   in repo) is rendered as \"?? :id (unresolved)\" rather than crashing --
   including root-id itself not resolving to anything."
  [repo root-id]
  (letfn [(line [node depth]
            (let [pad (apply str (repeat (* 2 depth) " "))]
              (cond
                (nil? node)
                (str pad "?? " root-id "  (unresolved)\n")

                (= :MISSING (:type node))
                (str pad "?? " (:id node) "  (unresolved)\n")

                (= :ITER (:type node))
                (str pad (iter-header node)
                     "  dur " (:duration node) "\n"
                     (line (:source node) (inc depth))
                     (when-let [alt (:alternative node)]
                       (str pad "volta\n"
                            (line alt (inc depth)))))

                :else
                (let [[open close] (bracket-for (:type node))
                      header       (str open " " (:id node)
                                         "  dur " (:duration node)
                                         (when (pos? (:leaf-count node))
                                           (str "  (" (:leaf-count node) " leaves)")))]
                  (if (seq (:children node))
                    (str pad header "\n"
                         (apply str (map #(line % (inc depth)) (:children node)))
                         pad close "\n")
                    (str pad header " " close "\n"))))))]
    (print (line (describe repo root-id) 0))))

;; ============================================================
;; REPL smoke-test
;; ============================================================

(comment
  ;; --- Leaf / transforms ---
  (def n (pitched "c4" (c/context) 1/4 [60]))
  ((times 2) n)                                             ;; => duration 1/2
  ((to-tuplet 3/2) n)                                       ;; => duration 1/6 (triplet)
  ((dotted) n)                                              ;; => duration 3/8
  (transform n (transpose 7) (times 2))                     ;; => pitches [67], duration 1/2

  ;; --- Container (plain map) ---
  (def c {:type :SEQ :id :s1 :context (c/context) :children []})
  (container? c)                                            ;; => true
  (children nil c)                                          ;; => [] (no children to resolve)
  )