(ns musics.domain.resolve
  "Two responsibilities:

   1. EVENT ACTUALIZATION (resolve-event)
      Called by the engine at tick time with the current structural-time
      (beats consumed so far on this track). Samples context envelopes
      (tempo, volume, instrument, transposition, panning, articulation,
      Meter -- the second-to-last only when the leaf itself doesn't
      carry an explicit articulation shorthand) at structural-time, all
      in ONE c/sample-many pass (see resolve-common); reads the one
      frozen constant (dynamic) directly from the leaf.

      :meter rides along on the returned MidiEvent specifically so
      musics.engine's own advance-bar!/bar-length (bar-crossing
      tracking, called right after every note fires) can reuse THIS
      SAME sampling pass instead of walking the chain a second time
      just for Meter, the way it used to -- 'everything the engine
      needs to play and account for one note' is meant to come from
      this one call, not from a second, independent lookup elsewhere.

      MidiEvent shape:
        {:onset         float    wall-clock seconds (from engine clock)
         :channel       int
         :pitches       [int]    MIDI note numbers, transposition and
                                  :octave (12 semitones each) applied
         :velocity      int      0-127, rescaled from :volume's own 0-100
                                  authoring scale (musics.common.context-keys/
                                  volume->midi), not just clamped
         :dur-secs      float    full musical duration in seconds, times
                                  :augment (so it also moves what follows)
         :dur-played    float    duration * articulation (for note-off)
         :program       int      MIDI program / timbre; a vector of
                                  them under !i:40,73 (the engine plays
                                  the note once per program)
         :tied          bool
         :cc            {int int} e.g. {10 64} for panning
         :meter         Meter or nil -- musics.common.music-elements/Meter in
                                  effect for this note, or nil if none
                                  is set anywhere in the chain (see
                                  musics.common.music-elements/meter-bar-length)
         :timing         float    :timing context value, seconds, sampled
                                  as-is -- see musics.engine/schedule!,
                                  which offsets the note-on by it
         :humanize  float    :humanize context value, 0.0-1.0,
                                  sampled as-is -- see humanize
         :swing, :swing-unit, :groove   a note's or drum's swing ratio,
                                  the note value swung and its groove
                                  (musics.events/felt folds them into
                                  :timing and :dur-played)}

   2. NAVIGATION (locate)
      Walks the repo DAG from a given root along an explicit path of
      selectors, threading the ctx-chain along the way exactly as a real
      traversal would (see build-chain/root-seed) -- used for REPL
      inspection/addressing, not by the live engine (which walks
      just-in-time via musics.engine instead)."

  (:require [musics.domain :as d]
            [musics.domain.context :as c]
            [musics.common.context-keys :as ck]
            [musics.common.music-data :as data]
            [musics.common.music-elements :as el]
            [musics.common.tuning :as tn]
            [musics.input.reader.leaf-parser :as lp]
            [musics.midi.channels :as ch]
            [musics.repo :as repo]))

(defn humanize
  "[onset-offset velocity] for a resolved note e: its :timing, plus, scaled
   by its :humanize (0..1), a random onset shift and velocity change
   of up to the :humanize quantity's :spread either way (velocity
   kept within 1..127). draw is a fn of no args
   giving a uniform double in [0,1) -- rand live, a seeded Random for a
   file, so a render is repeatable."
  [{:keys [timing humanize velocity]} draw]
  (let [m (or timing 0.0)
        h (or humanize 0.0)]
    (if (zero? h)
      [m velocity]
      (let [{:keys [secs] max-vel :velocity} (:spread (data/quantity :humanize))
            spread #(* h % (dec (* 2.0 (draw))))]
        [(+ m (spread secs))
         (-> (+ velocity (Math/round (double (spread max-vel)))) (max 1) (min 127) int)]))))

(defn- dflt
  "A quantity's default -- musics.common.music-data/quantities is the one source
   of truth; these are only reached when nothing in the ctx-chain (not
   even :ROOT) sets the key."
  [q]
  (:default (data/quantity q)))

;; ============================================================
;; Constants
;; ============================================================

(def ^:private drum-channel 9)
(def ^:private cc-panning   10)

;; ============================================================
;; Duration helpers
;; ============================================================

(defn chain-offset
  "Sum :duration fields of all contexts in chain (nearest-first).
   Gives total span of enclosing containers -- useful for relative
   timing calculations. Not the same as absolute leaf offset, which
   the engine accumulates per-track via structural-time."
  [chain]
  (reduce + 0 (keep :duration chain)))

;; ============================================================
;; Context sampling helpers
;; ============================================================

(defn- chain-links
  "The [ctx offset] links (see musics.domain.context/sample-many) to
   sample part against: ctx-chain, the chain the walk that reached part
   built, preceded by whatever of part's own baked :ctx-chain that walk
   didn't pass through.

   A leaf bakes its ancestors at parse time (builder/
   current-context-chain: nearest-first [ctx relative-offset] pairs,
   :ROOT last). Walked through its own container, the nearest baked
   ancestor is already on ctx-chain, so ctx-chain is returned as it is.
   Extracted from it (sq/times/cycle), the baked ancestors up to the
   first one ctx-chain does hold go in front, each re-based to its
   entry point (structural-time - relative-offset -- the relative
   offset is what keeps a ramp across several extracted leaves
   interpolating). So a container's own settings win, and the context
   playing it -- a referencing container's !tempo:, !ff, !key: -- still
   reaches what the container doesn't set itself. The baked :ROOT never
   goes in front: its defaults would answer every key before ctx-chain
   got a turn. Ancestors are compared by their :envelopes-atom, which
   the repo's container and the leaves share (the Context record
   itself is re-made as the container's :duration grows)."
  [part ctx-chain structural-time]
  (if-let [baked (:ctx-chain part)]
    (let [walked? (fn [ctx]
                    (let [a (:envelopes-atom ctx)]
                      (some #(identical? a (:envelopes-atom (if (vector? %) (first %) %))) ctx-chain)))
          n       (dec (count baked))]
      (loop [i 0 front []]
        (let [[ctx offset] (when (< i n) (nth baked i))]
          (if (or (nil? ctx) (walked? ctx))
            (if (zero? i)
              ctx-chain
              (let [[over rest] (split-with #(:override? (if (vector? %) (first %) %)) ctx-chain)]
                (-> (vec over) (into front) (into rest))))
            (recur (inc i) (conj front [ctx (- structural-time offset)]))))))
    ctx-chain))

(defn- redegree
  "part's degree notes under the key to: each pitch is its degree of to, moved by as much as a
   word had moved it from that degree of the key it was read under. A degree off the MIDI keys
   is refused."
  [{:keys [degrees degree-key pitches] :as part} to]
  (let [pitches (if (and to (not= to degree-key))
                  (mapv (fn [p [n _]] (+ p (- (el/degree-pitch to n) (el/degree-pitch degree-key n))))
                        pitches degrees)
                  pitches)]
    (doseq [[p [n _]] (map vector pitches degrees) :when (not (<= 0 p 127))]
      (throw (ex-info (str "S[ ]: degree " n " is pitch " (double p) ", off the MIDI keys (0 to 127)")
                      {:degree n :pitch p})))
    (assoc part :pitches pitches :degree-key (or to degree-key))))

(defn key-at
  "The Key in force where leaf sounds."
  [part ctx-chain structural-time]
  (get (c/sample-many (chain-links part ctx-chain structural-time) {"Key" nil} structural-time) "Key"))

(defn rekey
  "part with its pitches read under the key it is played in: a leaf
   keeps the Key its bare letters were resolved against (:key, see
   walker/written-key); where the context's :key differs,
   each pitch that is a degree of the leaf's own key takes the playing
   key's accidental for its letter (musics.common.music-elements/rekey -- c d
   e f g written in C plays c d e f# g under G), and :key becomes the
   playing key. A transpose around the leaf (:key-shift semitones)
   transposes both keys first, so its notes follow the playing key
   transposed the same way. A pitch written with its own accidental
   (chromatic in the leaf's key) stays. A chord symbol (:key-root)
   moves every tone by its root's change, so f:M in C plays f#:M
   under G rather than f# a c. Unchanged without a :key
   (generated material, ornament sub-notes), under :accidentals
   :explicit, or in the same key. Applied before the wall and
   ornaments, so both see the pitch that sounds."
  [part ctx-chain structural-time]
  (if-let [from (:key part)]
    (let [sampled (c/sample-many (chain-links part ctx-chain structural-time)
                                 {"Key" nil "accidentals" :implied} structural-time)
          to  (get sampled "Key")
          acc (get sampled "accidentals")]
      (if (or (nil? to) (= acc :explicit) (= from to))
        part
        (let [shift (:key-shift part 0)
              at    #(if (zero? shift) % (el/transpose-key % shift))
              f     (at from)
              t     (at to)]
          (if-let [root (:key-root part)]
            (let [d (- (el/rekey f t root) root)]
              (assoc part :key to :key-root (+ root d) :pitches (mapv #(+ % d) (:pitches part))))
            (assoc part :key to :pitches (mapv #(el/rekey f t %) (:pitches part)))))))
    (if (:degrees part)
      (redegree part (get (c/sample-many (chain-links part ctx-chain structural-time)
                                         {"Key" nil} structural-time)
                          "Key"))
      part)))

(defn- musical->seconds
  "duration is a whole-note fraction (quarter note = 1/4, per
   musics.common.music-data/note-lengths and the digit->fraction conversion in
   walker); tempo is quarter-note BPM (quarter-note-equivalent,
   per musics.common.music-elements/tempo->quarter-bpm -- 'quarter note implied'
   for a bare BPM, per the grammar). A quarter note's own duration in
   beats is (/ duration 1/4) = duration*4, so seconds = duration*4*60/
   tempo. Confirmed live before this was fixed: a quarter note at
   Tempo=120 computed 0.125s here (implying 480 BPM), not the musically
   correct 0.5s -- exactly the missing *4 -- cross-checked against
   musics.common.music-elements/duration-ms, an independent, already-correct
   implementation of this same conversion, which agreed with 0.5s."
  [duration tempo]
  (double (* (/ duration tempo) 240.0)))

(defn- panning->cc [panning]
  (int (max 0 (min 127 (^[double] Math/round (* (+ panning 1.0) 63.5))))))

;; ============================================================
;; Event actualization (called by engine at tick time)
;; ============================================================

(def ^:private common-keys+defaults
  "Tempo/volume/Meter/Partial, sampled for every leaf/rest/drum alike --
   the shared half of resolve-common's own single c/sample-many call.
   :Meter rides in the same batched pass specifically so
   musics.engine's advance-bar! never needs a second, separate
   chain walk of its own just to find it (see resolve-event's own
   docstring) -- 'everything required for playing/accounting for one
   note' comes from this one call, nothing the engine needs is ever
   looked up a second time elsewhere. default nil (not a real Meter)
   matches ctx-value-chain's own not-found contract -- core.async-
   engine/bar-length already treats a nil meter as 'no meter set
   anywhere in the chain', same as before this existed. :Partial rides
   along the same way, for the same reason -- musics.engine applies
   it once, against whichever leaf a voice resolves first, to seed that
   voice's own :bar-pos (see that ns's own comment on
   :partial-pending?); default nil means 'no partial in scope', same
   not-found contract as :Meter's own.
   :articulation joins this map only when the leaf itself has no
   explicit shorthand of its own (see resolve-common) -- assoc'd in
   per-call, not baked in here, since whether it's needed varies leaf
   to leaf.
   :timing/:humanize ride along the same way, for micro-timing (see
   musics.engine/schedule!'s own onset-offset handling) -- both
   default to 0.0, the :timing/:humanize quantities' defaults, so a
   piece that never sets either is
   completely unaffected: resolve-common's own sampled map already
   carries them through to every caller for free, no extra plumbing
   needed here beyond registering the defaults."
  {:Tempo (dflt :tempo) :volume (dflt :volume) :Meter nil :Partial nil
   :timing (dflt :timing) :humanize (dflt :humanize)
   :swing (dflt :swing) :swingUnit (dflt :swing-unit) :groove (dflt :groove)
   :accent nil :accentDepth (dflt :accent-depth)
   :augment (dflt :ratio)})

(def ^:private leaf-keys+defaults
  "What resolve-leaf samples on top of common-keys+defaults."
  {:instrument (dflt :instrument) :transposition (dflt :semitones)
   :octave (dflt :octave) :panning (dflt :panning)
   :tuning nil :a4 nil :Key nil :Reverb (dflt :reverb) :Chorus (dflt :chorus) :Vibrato (dflt :vibrato)
   :Expression (dflt :expression) :Pedal (dflt :pedal) :bend (dflt :bend) :Echo (dflt :echo)
   :Sostenuto (dflt :sostenuto) :Soft (dflt :soft)
   :Brightness (dflt :sound) :Resonance (dflt :sound) :Attack (dflt :sound) :Decay (dflt :sound) :Release (dflt :sound)})

(defn- as-strings
  "m with its keyword keys as the strings a context stores them under."
  [m]
  (reduce-kv (fn [acc k v] (assoc acc (name k) v)) {} m))

(defn- as-keywords
  "m with its string keys as the keywords the rest of this namespace reads."
  [m]
  (reduce-kv (fn [acc k v] (assoc acc (keyword k) v)) {} m))

(def ^:private common-strs (as-strings common-keys+defaults))
(def ^:private leaf-strs   (as-strings leaf-keys+defaults))
(def ^:private kit-strs    {"kit" (dflt :kit) "Reverb" (dflt :reverb) "Chorus" (dflt :chorus) "Echo" (dflt :echo)})

(def played-keys
  "Every context key playback reads -- the one answer to 'does setting
   this change what's heard'; the GUI shows sliders for these only."
  (into #{:articulation :Key :accidentals :kit} (concat (keys common-keys+defaults) (keys leaf-keys+defaults))))

(defn sample-leaf
  "The context's value for key k (a canonical context key) where leaf
   sits, from its own baked ancestors, else the key's default: what
   playback samples before the leaf's own overrides."
  [leaf k]
  (get (c/sample-many (chain-links leaf [] 0) {(name k) (get (ck/root-defaults) (name k))} 0) (name k)))

(defn- resolve-common
  "Sample tempo/volume (and articulation, unless part's own explicit
   shorthand wins outright -- see below) from chain-links at
   structural-time, in ONE c/sample-many call together with
   extra-keys+defaults (resolve-leaf's own instrument/transposition/
   panning, {} for resolve-rest/resolve-drum) -- a single pass over
   chain-links regardless of leaf type, not one pass per key the way
   this used to work (see c/sample-many's own docstring for why that
   matters: one deref per ancestor, not one per still-pending key, and
   no ancestor's own envelope points are ever touched or copied at
   all -- the query time shifts instead -- unlike musics.domain.resolve's
   old effective-chain, which eagerly re-based an entire ancestor's
   envelope map up front, for every key it happened to hold, not just
   the ones about to be sampled).

   Articulation: the leaf's own explicit shorthand (e.g. -. staccato),
   frozen at build time, wins when present -- it's the most specific,
   author-written-on-this-note information, so it's never even added
   to the keys c/sample-many is asked to look for. Otherwise sampled
   from chain-links, so a slur's forced legato (see walk-slur-start/-end
   in walker) applies to every note it spans that doesn't have
   its own explicit articulation, and stops applying (ctx-invalidate)
   the moment the slur ends.
   structural-time is sampled as-is (an exact Ratio/int, the same type
   the engine's own :structural atom accumulates in, summing Ratio
   :duration fields) rather than coerced to double here -- keeps
   envelope-point comparisons and interpolation exact all the way up to
   musical->seconds' own, unavoidable, real-world-seconds boundary
   below, instead of introducing float drift one step earlier than
   necessary. This also settles a small pre-existing inconsistency:
   resolve-leaf's own instrument/transposition/panination lookups used
   to sample at (double structural-time) instead, for no documented
   reason -- now that they share this same c/sample-many call, they get
   the same exact-time treatment tempo/volume/articulation always had.
   Returns shared timing values, plus whatever extra-keys+defaults asked
   for (resolve-leaf pulls its own instrument/transposition/panning back
   out of this same map)."
  [part chain-links structural-time extra-keys+defaults]
  (let [need-articulation? (nil? (:articulation part))
        keys+defaults (cond-> (merge common-strs extra-keys+defaults)
                        need-articulation? (assoc "articulation" (dflt :articulation)))
        ;; a note's own \name:value overrides win over the context's
        sampled      (merge (as-keywords (c/sample-many chain-links keys+defaults structural-time))
                            (:overrides part))
        tempo        (:Tempo sampled)
        volume       (:volume sampled)
        articulation (or (:articulation part) (:articulation sampled))
        dur-secs     (* (musical->seconds (:duration part) tempo) (:augment sampled))
        dur-played   (* dur-secs articulation)]
    (assoc sampled
           :tempo      tempo
           :volume     volume
           :meter      (:Meter sampled)
           :partial    (:Partial sampled)
           :dur-secs   dur-secs
           :dur-played dur-played)))

(defn- table-tonic
  "The pitch class a tuning's table starts on where it has none of its own: the tonic of key,
   moved as the notes are by a transpose (shift) around them."
  [key shift]
  (+ (:tonic-pc (:signature key) 0) shift))

(defn- tonic-spelling [key]
  (let [[_ accidental] (:display (:signature key))]
    [(el/key-tonic-letter key) (case accidental \# 1 \& -1 0)]))

(defn- by-fifths
  "[table pitches] for a tuning of one fifth: each note stands as many fifths from the start as
   its spelling says, and sounds by that; table is that of the twelve keys with these notes in
   it. From the tonic, a note is counted as it was before a transpose or a change of key moved
   it (shift); from a written start (.D), as it sounds."
  [{:keys [fifth root root-fifths] :as tuning} part key shift pitches]
  (let [counted (if root pitches (map #(- % shift) pitches))
        names   (lp/spellings part (map #(long (Math/ceil (- (double %) 0.5))) counted) key)
        from    (if root root-fifths (tn/fifths (tonic-spelling key)))
        ks      (mapv #(- (tn/fifths %) from) names)]
    [(assoc tuning :cents (tn/fifth-table fifth ks) :root (or root (mod (table-tonic key shift) 12)))
     (mapv (fn [p k] (+ p (/ (tn/offset fifth k) 100.0))) pitches ks)]))

(defn- stepped
  "pitches with the steps of the division each tone was written with (c^, d__) added: a step is
   a twelfth of an octave over the division's steps in semitones. Only an equal division has
   steps."
  [tuning part pitches]
  (if-let [steps (lp/steps part)]
    (if-let [n (:divisions (or tuning tn/equal))]
      (mapv (fn [p s] (+ p (* s (/ 12.0 n)))) pitches steps)
      (throw (ex-info (str "the step marks ^ and _ count the steps of an equal division (12edo, 19edo, 24edo ...); "
                           (:name tuning) " has none")
                      {:tuning (:name tuning)})))
    pitches))

(defn- tuned
  "[tuning pitches] as part's pitches sound: by tuning, whose table starts on the tonic of the
   key in force, moved as the notes are by a transpose around them, then by the steps written
   with a note and the frequency of A when one is set. The tuning returned is the table the
   channel takes."
  [part pitches tuning key shift a4]
  (let [[tuning pitches] (cond
                           (:fifth tuning) (by-fifths tuning part key shift pitches)
                           (:cents tuning) [tuning (mapv #(tn/tune tuning (table-tonic key shift) %) pitches)]
                           :else           [tuning pitches])
        pitches (stepped tuning part pitches)]
    [tuning (if a4
              (let [d (tn/reference-shift tuning a4)]
                (mapv #(+ % d) pitches))
              pitches)]))

(defn- with-controls
  "cc with each [controller amount] of settings (0 to 1 as 0 to 127), left out when it is the
   synth's own."
  [cc settings]
  (reduce (fn [cc [n amount]]
            (let [v (int (max 0 (min 127 (Math/round (* 127.0 (double amount))))))]
              (cond-> cc (not= v (ch/control-defaults n)) (assoc n v))))
          cc settings))

(def ^:private ramp-step "Seconds between the values sent while a note sounds." 0.03)

(defn- ramp
  "[[seconds value] ...] of a control through a note: (value x v) for the context key k in force
   at each moment x (0 to 1 through the note), now being k at its start. A note's own \\k: holds
   all through. The first is at 0, then each where the value changes."
  [{:keys [part chain-links]} structural-time {:keys [dur-secs dur-played]} k default now value]
  (let [length (double (if (:tied part) dur-secs dur-played))
        steps (max 1 (long (Math/ceil (/ length ramp-step))))
        span  (* (double (:duration part)) (/ length (max 1e-9 (double dur-secs))))
        fixed (get (:overrides part) (keyword k))
        level (fn [x]
                (value x (double (or fixed
                                     (if (zero? x)
                                       now
                                       (get (c/sample-many chain-links {k default}
                                                           (+ (double structural-time) (* x span)))
                                            k))))))]
    (reduce (fn [ramp i]
              (let [x (/ (double i) steps)
                    v (level x)]
                (if (= v (peek (peek ramp))) ramp (conj ramp [(* x length) v]))))
            [[0.0 (level 0.0)]]
            (range 1 (inc steps)))))

(defn- cc-value
  "0 to 1 as 0 to 127."
  [amount]
  (int (max 0 (min 127 (Math/round (* 127.0 (double amount)))))))

(defn- expression-ramp
  "Controller 11 through a note: the !Expression: in force, under \\swell times a rise from half
   to full and back. A swell over a tie has one shape, this note taking its :swell-span of it."
  [{:keys [part] :as resolved} structural-time {:keys [Expression swell] :as sampled}]
  (let [[from to] (map double (:swell-span part [0 1]))]
    (ramp resolved structural-time sampled "Expression" (dflt :expression) Expression
          (fn [x e]
            (cc-value (if swell
                        (* e (+ 0.5 (* 0.5 (Math/sin (* Math/PI (+ from (* x (- to from))))))))
                        e))))))

(defn- bend-ramp
  "The pitch bend through a note: the !bend: in force, in semitones, what a portamento into it
   slid (:slid), and under \\port the slide to the next note, there a step before this one ends."
  [{:keys [part] :as resolved} structural-time {:keys [dur-played] :as sampled}]
  (let [{:keys [semitones fraction]} (:port part)
        step (/ ramp-step (max ramp-step (double dur-played)))
        slid (fn [x]
               (if semitones
                 (* semitones (max 0.0 (min 1.0 (/ (- x (- 1.0 fraction)) (max 1e-9 (- fraction step))))))
                 0.0))]
    (ramp resolved structural-time sampled "bend" (dflt :bend) (:bend sampled)
          (fn [x bend]
            (int (max 0 (min 16383 (Math/round (+ (double ch/bend-centre)
                                                   (* (+ bend (:slid part 0) (slid x)) (/ ch/bend-centre ch/bend-range)))))))))))

(defn- pedal-ramp
  "[start ramp] of the pedal k (!Pedal:, !Sostenuto:) for a note: down or up as it says.
   Written down at this note, it is changed: up as the note starts, down once it sounds, so the
   sostenuto holds this note."
  [{:keys [chain-links]} structural-time {:keys [dur-played] :as sampled} k]
  (let [v (cc-value (get sampled (keyword k)))]
    (if (and (>= v 64) (c/written-at? chain-links k structural-time))
      [0 [[0.0 0] [(min 0.05 (/ (double dur-played) 2)) v]]]
      [v [[0.0 v]]])))

(def ^:private echo-count "The repeats !Echo: makes." 3)
(def ^:private echo-decay "How loud each repeat is, of the one before." 0.6)

(defn echoes
  "[[seconds velocity] ...], the repeats of a midi event under !Echo:, seconds after it."
  [{:keys [echo velocity]}]
  (when (and echo (pos? echo))
    (for [i (range 1 (inc echo-count))]
      [(* i (double echo)) (max 1 (int (Math/round (* (double velocity) (Math/pow echo-decay i)))))])))

(defn- resolve-leaf
  [{:keys [part chain-links] :as resolved} channel onset structural-time]
  (let [{:keys [volume dur-secs dur-played meter partial instrument transposition octave panning
                timing humanize swing swingUnit groove accent accentDepth Reverb Chorus Vibrato Echo]
         :as sampled}
        (resolve-common part chain-links structural-time leaf-strs)
        final-vel  (ck/volume->midi (+ volume (or (:dynamic part) 0)))
        program    (if (vector? instrument) (mapv int instrument) (int instrument))
        transpose  (int (+ transposition (* 12 octave)))
        panning-cc (panning->cc panning)
        shift      (+ transpose (:key-shift part 0))
        ;; zero? fast path: transposition defaults to 0 and stays there
        ;; for the overwhelming majority of pieces that never write !t:/
        ;; !transpose: anywhere -- mapv-ing +0 over every note's pitches
        ;; would still allocate a whole new, element-wise-identical
        ;; vector, on every single note, for nothing.
        [tuning pitches] (tuned part (if (zero? transpose) (:pitches part) (mapv #(+ % transpose) (:pitches part)))
                                (:tuning sampled) (:Key sampled) shift (:a4 sampled))
        offsets    (tn/octave-offsets tuning (table-tonic (:Key sampled) shift) (:a4 sampled))
        swelled    (expression-ramp resolved structural-time sampled)
        start      (second (first swelled))
        bends      (bend-ramp resolved structural-time sampled)
        bend       (second (first bends))
        [pedal pedals] (pedal-ramp resolved structural-time sampled "Pedal")
        [sost sosts]   (pedal-ramp resolved structural-time sampled "Sostenuto")
        controls   (into [[ch/reverb-cc Reverb] [ch/chorus-cc Chorus] [ch/vibrato-cc Vibrato]
                          [ch/soft-cc (:Soft sampled)]]
                         (for [[k n] ch/sound-ccs] [n (get sampled (keyword k))]))]
    {:onset      onset
     :channel    channel
     :pitches    pitches
     :velocity   final-vel
     :dur-secs   dur-secs
     :dur-played dur-played
     :program    program
     :tied       (boolean (:tied part))
     :cc         (cond-> (with-controls {cc-panning panning-cc} controls)
                   offsets (assoc :tune offsets)
                   (not= start (ch/control-defaults ch/expression-cc)) (assoc ch/expression-cc start)
                   (not= bend ch/bend-centre) (assoc :bend bend)
                   (pos? pedal) (assoc ch/pedal-cc pedal)
                   (pos? sost) (assoc ch/sostenuto-cc sost))
     ;; what moves while the note sounds; its first value is for a note a tie carries on
     :moving     {ch/expression-cc swelled, :bend bends, ch/pedal-cc pedals, ch/sostenuto-cc sosts}
     :echo       Echo
     :meter      meter
     :partial    partial
     :timing         timing
     :humanize      humanize
     :swing         swing
     :swing-unit    swingUnit
     :groove        groove
     :accent        accent
     :accent-depth  accentDepth}))

(defn notation-context
  "{:key :tempo} in force for part at structural-time -- what notation writes
   beside the note (musics.lilypond)."
  [part ctx-chain structural-time]
  (let [s (c/sample-many (chain-links part ctx-chain structural-time) {"Key" nil "Tempo" nil} structural-time)]
    {:key (get s "Key") :tempo (get s "Tempo")}))

(defn- resolve-rest
  [{:keys [part chain-links]} onset structural-time]
  (let [{:keys [dur-secs dur-played meter partial timing humanize Pedal Sostenuto]}
        (resolve-common part chain-links structural-time {"Pedal" (dflt :pedal) "Sostenuto" (dflt :sostenuto)})]
    {:onset      onset
     :channel    nil    ;; no MIDI output, duration drives clock only
     :pitches    []
     :velocity   0
     :dur-secs   dur-secs
     :dur-played dur-played
     :program    0
     :tied       (boolean (:tied part))
     :cc         {}
     :lift       (vec (for [[n v] [[ch/pedal-cc Pedal] [ch/sostenuto-cc Sostenuto]] :when (< (cc-value v) 64)] n))
     :meter      meter
     :partial    partial
     :timing         timing
     :humanize      humanize}))

(defn- resolve-drum
  [{:keys [part chain-links]} onset structural-time]
  (let [{:keys [volume dur-secs dur-played meter partial timing humanize swing swingUnit groove kit accent accentDepth Reverb Chorus Echo]}
        (resolve-common part chain-links structural-time kit-strs)]
    {:onset      onset
     :channel    drum-channel
     :pitches    (let [k (:program part)] (if (vector? k) (mapv #(or % 35) k) [(or k 35)]))
     :velocity   (ck/volume->midi (+ volume (or (:dynamic part) 0)))
     :dur-secs   dur-secs
     :dur-played dur-played
     :program    (int kit)
     :tied       false
     :cc         (with-controls {} [[ch/reverb-cc Reverb] [ch/chorus-cc Chorus]])
     :echo       Echo
     :meter      meter
     :partial    partial
     :timing         timing
     :humanize      humanize
     :swing         swing
     :swing-unit    swingUnit
     :groove        groove
     :accent        accent
     :accent-depth  accentDepth}))

(defn resolve-event
  "Actualize a raw event {:part p :ctx-chain chain} into a MidiEvent map.
   Called by the engine at tick time, right as a leaf fires.

   onset           -- wall-clock seconds (from engine's clock-atom)
   structural-time -- beats consumed so far (from engine's structural-atom)
   channel         -- MIDI channel assigned to this track by the engine

   ctx-chain is turned into chain-links before dispatch -- part's own
   baked :ctx-chain (if any) checked ahead of whatever the traversal
   threaded in, so a leaf resolves correctly even when it's been
   extracted from its container entirely (see chain-links' own
   docstring)."
  [{:keys [part ctx-chain]} channel onset structural-time]
  (let [links (chain-links part ctx-chain structural-time)
        event {:part part :chain-links links}]
    (cond
      (d/pitched? part) (resolve-leaf  event channel onset structural-time)
      (d/rest? part) (resolve-rest  event onset structural-time)
      (d/skeleton? part) (resolve-rest event onset structural-time)   ; only its time: it plays as a rest of its length
      (d/drum? part) (if (:held part)                       ; tied to: not struck
                       (resolve-rest event onset structural-time)
                       (resolve-drum event onset structural-time))
      :else          nil)))

;; ============================================================
;; Navigation helpers -- shared by locate
;; ============================================================

(defn- resolve-child [repo child]
  (if (keyword? child) (get repo child) child))

(defn- build-chain [part ctx-chain]
  (if-let [own-ctx (:context part)]
    (into [own-ctx] ctx-chain)
    ctx-chain))

(defn- root-seed
  "The chain a walk/locate starts from, before descending into anything.

   A session's repo always has a :ROOT container with a real context
   (built from musics.common.context-keys/root-defaults at session-start --
   see builder/initial-state) -- that IS the one true root
   context, so nothing else needs to construct or supply another one.

   If root-id is :ROOT itself, start with an empty chain: :ROOT's own
   context gets pushed exactly once, normally, via build-chain when the
   walk descends into it. If root-id is anything else (previewing a
   subtree without going through :ROOT at all, e.g. a bare :verse),
   :ROOT is never walked into, so its context is seeded here as the
   ultimate fallback beneath whatever the subtree provides."
  [repo root-id]
  (if (= root-id :ROOT)
    []
    (if-let [root-ctx (:context (get repo :ROOT))]
      [root-ctx]
      [])))

;; ============================================================
;; Navigation
;; ============================================================

(defn- child-index
  "Resolve one path selector to an index into a container's :children.
   An integer selects by position. A keyword selects the first child
   whose resolved :id matches it -- whether that child is a keyword
   reference into repo or an inline value with its own :id (e.g. an
   Iterator, which is never repo-registered under its own id -- see
   domain/describe-node). Returns nil if nothing matches."
  [repo children sel]
  (cond
    (and (integer? sel) (<= 0 sel) (< sel (count children))) sel

    (keyword? sel)
    (->> children
         (map-indexed (fn [i child] [i (resolve-child repo child)]))
         (some (fn [[i c]] (when (= sel (:id c)) i))))

    :else nil))

(defn locate
  "Navigate to a location in the repo, threading the ctx-chain along the
   way exactly as a real traversal (musics.events/walk-node) would via
   build-chain.

   `path` is a vector of selectors from root-id, each either:
     integer  -- child at that position
     keyword  -- the child whose :id matches (no need to know its
                 position -- e.g. [:chorus 1] means \"the child named
                 :chorus, then its 2nd child\")
   e.g. [1 0] means \"root's 2nd child, then that child's 1st child\".
   Iterators have no indexable/named children (only a :source), so any
   selector there always means \"descend into :source\" -- addressing
   is structural, not about which repeat pass.

   Returns {:part <leaf/rest/drum/container/iterator> :ctx-chain [...]
   :path path} for a valid path -- the returned :ctx-chain is the chain
   that node would receive as an occurrence (its own :context is NOT
   pushed, matching how a real traversal hands a leaf the chain built by
   its ancestors, never by itself). Returns nil if the path runs off the
   structure (bad index/unmatched id, path continues past a leaf, etc)."
  [repo root-id path]
  (loop [part      (get repo root-id)
         chain     (root-seed repo root-id)
         remaining path]
    (cond
      (nil? part) nil

      (empty? remaining)
      {:part part :ctx-chain chain :path path}

      (or (d/pitched? part) (d/rest? part) (d/drum? part)) nil

      (d/iterator? part)
      (recur (:source part) (build-chain part chain) (rest remaining))

      (d/container? part)
      (let [children (:children part)
            idx      (child-index repo children (first remaining))]
        (if idx
          (recur (resolve-child repo (nth children idx))
                 (build-chain part chain)
                 (rest remaining))
          nil))

      :else nil)))

(comment
  (def n1 (d/pitched :n1 (c/context) 1/4 [60]))
  (def n2 (d/pitched :n2 (c/context) 1/4 [62]))

  (def seq1 {:type :SEQ :id :s1
             :context (c/set-duration (c/context) 1/2)
             :children [n1 n2]})

  ;; :ROOT's own context carries the real tempo/volume defaults -- this
  ;; is what a session's :ROOT looks like (see builder/
  ;; initial-state), and it's the only root context there is: nothing
  ;; else needs to construct or pass in a second one.
  (def repo {:ROOT {:type :ROOT :id :ROOT
                    :context (c/set-duration
                               (c/context-root {"Tempo" 120 "volume" 80}) 1/2)
                    :children [:s1]}
             :s1 seq1})

  ;; locate -- navigate a path from root, same ctx-chain-threading a real
  ;; traversal would build
  (locate repo :ROOT [0 1])
  ;; => {:part n2 :ctx-chain [...] :path [0 1]}

  ;; resolve-event -- engine calls this at tick time
  ;; (engine supplies channel, onset, structural-time)
  (resolve-event {:part n1 :ctx-chain [(:context (:s1 repo))]} 0 0.0 0)
  ;; => {:onset 0.0 :channel 0 :pitches [60] :velocity 102
  ;;     :dur-secs 0.5 :dur-played 0.5 :program 0 :tied false
  ;;     :cc {10 64} :meter nil}
  ;; velocity 102, not the raw 80 authored on :ROOT's own "volume" --
  ;; see ck/volume->midi: (round (* 80 1.27)) = 102, the real
  ;; MIDI-scale rescale of :volume's own 0-100 authoring scale.
  ;; meter nil since this hand-built repo's own :ROOT never sets one
  ;; (a real session's :ROOT always does -- see musics.common.context-keys/reg!'s
  ;; own :Meter registration -- so nil only shows up for a repo built
  ;; by hand like this one, not real playback).
  );; ============================================================
;; A stored part's context chain
;; ============================================================

(defn- ref->part [view child]
  (if (keyword? child) (get view child) child))

(defn- ancestor-path
  "The nodes from :ROOT down to target itself, found by searching the
   tree (a Context has no parent pointer); matched by value, since a
   leaf's :id can repeat. nil when target isn't reachable from :ROOT;
   the first path when several are."
  [view target]
  (letfn [(search [part trail]
            (cond
              (nil? part) nil
              (= part target) (conj trail part)
              (d/iterator? part)
              (search (ref->part view (:source part)) (conj trail part))
              (d/container? part)
              (some #(search (ref->part view %) (conj trail part)) (:children part))
              :else nil))]
    (search (get view :ROOT) [])))

(defn full-ctx-chain
  "Every reachable ancestor's Context of part, nearest first, :ROOT
   included; nil when part isn't reachable from :ROOT."
  [view part]
  (when-let [nodes (ancestor-path view part)]
    (->> nodes reverse (keep :context))))

(defn- fmt-value
  "A context value as text writes it: a key G.major, a meter 12/8."
  [v]
  (cond (instance? musics.common.music_elements.Key v)   (el/key->str v)
        (instance? musics.common.music_elements.Meter v) (el/meter->str v)
        :else                                            (pr-str v)))

(defn- ramp-mark
  "The mark a point's interpolation is written with: < or > (linear), <s (smooth),
   <i (ease in), <o (ease out); nothing for a fixed point."
  [ip]
  (case ip :lin-up "<" :lin-down ">" :smooth "<s" :ease-in "<i" :ease-out "<o" ""))

(defn- fmt-context
  "A Context's own points as the instructions that write them, !key:value@time, on one
   line (a ramp !key:value<@time); nil when it has none."
  [ctx]
  (let [envs @(:envelopes-atom ctx)]
    (when (seq envs)
      (apply str
             (interpose "  "
               (for [[k env] (sort-by key envs)
                     [time [value ip]] @(:points-atom env)]
                 (str "!" k ":" (fmt-value value) (ramp-mark ip) "@" time)))))))

(defn ctx
  "Print a stored part's context chain: each ancestor's own authored
   values, nearest first, :ROOT's defaults left out."
  [x]
  (let [part  (repo/lookup x)
        nodes (when part (ancestor-path @(repo/registry) part))]
    (cond
      (nil? part)
      (println "Not found:" (pr-str x))

      (nil? nodes)
      (do (println "(not stored under :ROOT -- its own context only)")
          (println (str "  " (or (some-> part :context fmt-context) "(empty)"))))

      :else
      (let [chain (->> nodes reverse (remove #(= (:id %) :ROOT)))]
        (if (empty? chain)
          (println (pr-str (:id part)) "— no context chain (only :ROOT)")
          (doseq [c chain]
            (println (str (:id c) ": " (or (some-> c :context fmt-context) "(empty)")))))))))

(defn ctx-value
  "A context value of a stored part at time, its key canonicalized as a
   write does (:tempo -> :Tempo), sampled over its whole ancestor chain
   (or its own context and :ROOT's when it isn't reachable from :ROOT).
   (ctx-value :verse :tempo 0.0) -> 120"
  [x key time]
  (let [part  (repo/lookup x)
        view  @(repo/registry)
        chain (or (full-ctx-chain view part)
                  (keep :context [part (get view :ROOT)]))]
    (when (seq chain)
      (c/ctx-value-chain chain (name (ck/canonical-key key)) time))))
