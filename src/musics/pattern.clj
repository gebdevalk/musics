(ns musics.pattern
  "Drum patterns as data: a grid of cells, one row of cells for each drum, so a pattern can be made,
   changed, stored and played without a window.

   A **pattern** has a meter (4/4 when none), a length in cells and **tracks**, its `:children` as the
   children of a parallel are. Its cells are sixteenth notes: 4 to
   a beat, `16 * num/den` to a measure (16 in 4/4, 12 in 3/4 and in 6/8, 14 in 7/8), so a pattern of
   4 measures of 4/4 is 64 cells wide. A **track** is one drum, its MIDI key (35..81, a name from
   musics.common.music-data/drums or its key), and its **values**: a string with one character for
   each cell of the pattern,

       .  off        x  a hit        >  an accent        ^  marcato        -  a ghost note

   the four that sound are a ladder of levels (`cell-level`), a hit in the middle, a ghost note below
   it, an accent and a marcato above; the string is the grid as it is written, `\"x...x...x...x...\"` is four on the
   floor. A track is `{:type :TRACK :program 36 :values \"…\"}`, written in the pattern or stored under an id
   it names; only drums so far.

   Everything here is a value: a function returns the pattern changed, never changes it, and `=`
   compares patterns by what they hold. The rows of a grid are shown from the top by family and
   pitch (`ordered`), and a track's hits can be had as a number, one bit for each cell, the first
   cell the highest bit, so a measure of 4/4 is 4 hex digits, one for each beat (`hits-plane`, `hex`)."
  (:require [musics.common.music-data :as data]
            [musics.common.music-elements :as el]))

;; ---------------------------------------------------------------------------
;; the cells
;; ---------------------------------------------------------------------------

(def cell-order
  "The characters a cell can be, in the order a click goes through them: off, hit, accent, marcato,
   ghost, and off again."
  [\. \x \> \^ \-])

(def cell-names
  {\. :off \x :hit \> :accent \^ :marcato \- :ghost})

(defn cell? [c] (contains? cell-names c))

(defn next-cell
  "The cell after c in cell-order, round."
  [c]
  (let [i (.indexOf ^java.util.List cell-order c)]
    (when (neg? i) (throw (ex-info (str (pr-str c) " is no cell: . x > ^ or -") {:cell c})))
    (nth cell-order (mod (inc i) (count cell-order)))))

(def cells-per-whole-note 16)

;; ---------------------------------------------------------------------------
;; the meter and the width
;; ---------------------------------------------------------------------------

(defn meter-of
  "A Meter from a Meter, a string (\"4/4\", \"7/8\", the factors \"223\"), or a {:num :den} map."
  [m]
  (cond
    (instance? musics.common.music_elements.Meter m) m
    (string? m) (el/parse-meter-str m)
    (and (map? m) (:num m) (:den m)) (el/->Meter (:num m) (:den m) (:subdivisions m))
    :else (throw (ex-info (str "no meter: " (pr-str m)) {:meter m}))))

(defn cells-per-measure
  "How many sixteenths a measure of meter has, 16 * num/den. A meter that does not fall on a sixteenth
   (3/32) is an error."
  [meter]
  (let [{:keys [num den]} (meter-of meter)
        n (* cells-per-whole-note (/ num den))]
    (when-not (integer? n)
      (throw (ex-info (str num "/" den " does not divide into sixteenths") {:meter [num den]})))
    (long n)))

;; ---------------------------------------------------------------------------
;; the drums
;; ---------------------------------------------------------------------------

(def family-order
  "The families of the drums, from the top of a grid down: the high sounds first."
  ["Cymbals" "Hi-Hats" "Percussion" "Toms" "Snares" "Kicks"])

(defn drum-key
  "The MIDI key of a drum given as a key (36), a name or short name (\"kick\", \"bd1\", \"Bass Drum 1\"),
   a keyword (:kick) or the start of a name that can only mean one; an error for a name that is none."
  [d]
  (let [k (cond (integer? d) d
                (or (string? d) (keyword? d)) (data/resolve-drum (name d))
                :else nil)]
    (when-not (contains? data/drums k)
      (throw (ex-info (str (pr-str d) " is no drum: a key 35..81 or a name such as kick, snare, hhc") {:drum d})))
    k))

(defn drum-name [k] (get-in data/drums [k :name]))
(defn drum-abbr [k] (get-in data/drums [k :abbr]))

(defn- row-rank
  "The place of drum key k in a grid: the family from the top, then the higher key first."
  [k]
  [(.indexOf ^java.util.List family-order (get-in data/drums [k :group])) (- k)])

;; ---------------------------------------------------------------------------
;; tracks
;; ---------------------------------------------------------------------------

(defn track
  "A track of drum d (see drum-key) with length cells, all off: {:type :TRACK :id nil :program key
   :values \"....\"}."
  [d length]
  {:type :TRACK :id nil :program (drum-key d) :values (apply str (repeat length \.))})

(defn track?
  "Is x a track written out (a keyword child is one stored under that id)?"
  [x]
  (and (map? x) (= :TRACK (:type x))))

(defn length
  "How many cells a track has."
  [t]
  (count (:values t)))

(defn cell
  "The cell of track t at index i, a character."
  [t i]
  (when-not (< -1 i (length t))
    (throw (ex-info (str "cell " i " is outside the track, 0.." (dec (length t))) {:index i})))
  (nth (:values t) i))

(defn set-cell
  "t with cell i set to c (. x > ^ or -)."
  [t i c]
  (when-not (cell? c)
    (throw (ex-info (str (pr-str c) " is no cell: . x > ^ or -") {:cell c})))
  (cell t i)
  (let [^String v (:values t)]
    (assoc t :values (str (subs v 0 i) c (subs v (inc i))))))

(defn cycle-cell
  "t with cell i the next of its states: off, hit, accent, marcato, ghost, off."
  [t i]
  (set-cell t i (next-cell (cell t i))))

(defn used?
  "Does track t have a cell that sounds?"
  [t]
  (boolean (some #(not= \. %) (:values t))))

;; ---------------------------------------------------------------------------
;; patterns
;; ---------------------------------------------------------------------------

(defn meter-map
  "The meter of pattern p as {:num :den}: the one it has, else 4/4."
  [p]
  (let [m (some-> (:meter p) meter-of)]
    (if m {:num (:num m) :den (:den m)} {:num 4 :den 4})))

(defn measures
  "How many measures p has: its cells over the cells of a measure of its meter."
  [p]
  (/ (:length p) (cells-per-measure (meter-map p))))

(defn pattern
  "An empty pattern of meter (a Meter, \"4/4\" or {:num :den}) and measures (1 when not given; 4 for a
   pattern of four measures), no tracks. :length is its width in cells. Its tracks are its :children."
  ([meter] (pattern meter 1))
  ([meter measures]
   (when-not (pos-int? measures)
     (throw (ex-info (str "a pattern has a whole number of measures, 1 or more, not " (pr-str measures)) {:measures measures})))
   (let [m (meter-of meter)
         k {:num (:num m) :den (:den m)}]
     {:meter k :length (* measures (cells-per-measure k)) :children []})))

(declare update-track)

(defn- check-inline! [p]
  (when (some keyword? (:children p))
    (throw (ex-info "the pattern holds a track by its name: it can be read and played, not changed here" {}))))

(defn tracks
  "The tracks p holds written out, in the order written."
  [p]
  (filterv track? (:children p)))

(defn track-of
  "The track of drum d in p, or nil."
  [p d]
  (let [k (drum-key d)]
    (first (filter #(= k (:program %)) (tracks p)))))

(defn add-track
  "p with a track of drum d, all off; as it is when p has one of that drum already."
  [p d]
  (check-inline! p)
  (if (track-of p d)
    p
    (update p :children conj (track d (:length p)))))

(defn remove-track
  "p without the track of drum d."
  [p d]
  (check-inline! p)
  (let [k (drum-key d)]
    (update p :children #(into [] (remove (fn [t] (= k (:program t)))) %))))

(defn set-track-values
  "p with drum d's track (added when it has none) set to the cells in values, as long as the pattern."
  [p d values]
  (when-not (= (:length p) (count values))
    (throw (ex-info (str "the track has " (count values) " cells, the pattern " (:length p)) {:length (count values)})))
  (let [k (drum-key d)]
    (update-track (add-track p k) k #(assoc % :values values))))

(defn- update-track
  "p with the track of drum k changed by f."
  [p k f]
  (update p :children (fn [cs] (mapv #(if (and (track? %) (= k (:program %))) (f %) %) cs))))

(defn ordered
  "The tracks of p as a grid shows them, from the top: by family (cymbals, hi-hats, percussion, toms,
   snares, kicks), the higher key first within a family."
  [p]
  (vec (sort-by (comp row-rank :program) (tracks p))))

(defn pattern-cell
  "The cell of drum d at index i of p; an error when p has no such track."
  [p d i]
  (if-let [t (track-of p d)]
    (cell t i)
    (throw (ex-info (str "no track for " (pr-str d)) {:drum d}))))

(defn set-pattern-cell
  "p with cell i of drum d's track set to c; the track is added when p has none."
  [p d i c]
  (let [p (add-track p d)]
    (update-track p (drum-key d) #(set-cell % i c))))

(defn cycle-pattern-cell
  "p with cell i of drum d's track the next state, the track added when p has none."
  [p d i]
  (let [p (add-track p d)]
    (update-track p (drum-key d) #(cycle-cell % i))))

(defn measure-cells
  "The cells of track t in measure m (from 0) of p, a string."
  [p t m]
  (let [n (cells-per-measure (meter-map p))]
    (subs (:values t) (* m n) (* (inc m) n))))

(defn valid?
  "Does every track of p have exactly the cells its length needs?"
  [p]
  (every? #(and (= (:length p) (length %)) (every? cell? (:values %))) (tracks p)))

;; ---------------------------------------------------------------------------
;; bits: a view of a track as numbers
;; ---------------------------------------------------------------------------

(defn plane
  "The cells of track t that are one of chars (a set of characters), as a BigInteger of one bit for
   each cell, the first cell the highest bit, so what is written reads as the number."
  ^java.math.BigInteger [t chars]
  (let [v (:values t) n (count v)]
    (reduce (fn [^java.math.BigInteger acc i]
              (if (contains? chars (nth v i)) (.setBit acc (- n 1 i)) acc))
            java.math.BigInteger/ZERO
            (range n))))

(defn hits-plane "Every cell that sounds, of any kind." [t] (plane t #{\x \> \^ \-}))
(defn accents-plane [t] (plane t #{\>}))
(defn marcatos-plane [t] (plane t #{\^}))
(defn ghosts-plane [t] (plane t #{\-}))

(defn hex
  "The number of a plane of n cells as hex digits, one for each four cells (padded with zeros to the
   width): 16 cells are 4 digits, 64 are 16."
  [^java.math.BigInteger b n]
  (let [digits (long (Math/ceil (/ n 4.0)))
        s      (.toUpperCase (.toString b 16))]
    (str (apply str (repeat (max 0 (- digits (count s))) \0)) s)))

(defn plane->cells
  "The cells of a plane of n bits as a string of c and \\. (the first cell the highest bit), the other way
   of plane: (plane->cells (BigInteger. \"8888\" 16) 16 \\x) is \"x...x...x...x...\"."
  [^java.math.BigInteger b n c]
  (apply str (for [i (range n)] (if (.testBit b (- n 1 i)) c \.))))

;; ---------------------------------------------------------------------------
;; what a cell adds
;; ---------------------------------------------------------------------------

(def default-volume
  "The volume of a context that sets none (musics.common.music-data/quantities :volume); the levels of the
   cells are what is heard at it."
  (get-in data/quantities [:volume :default]))

(def cell-level
  "The volume a cell sounds at when the context is at the default volume: a ladder of four, a step
   of about 25 velocity apart (ghost 38, hit 64, accent 89, marcato 114, as MIDI velocities)."
  {\- 30, \x 50, \> 70, \^ 90})

(def cell-dynamic
  "What a cell adds to the volume of the context, its level less the default volume (so the level
   itself when the context is at the default, and the same distance above or below it when the context
   is a quieter or a louder, or a crescendo): - -20, x 0, > +20, ^ +40."
  (into {} (map (fn [[c level]] [c (- level default-volume)])) cell-level))

;; ---------------------------------------------------------------------------
;; as text, for looking at
;; ---------------------------------------------------------------------------

(defn text
  "p as a grid to read: the meter and the measures, then a line for each track from the top (by
   family and pitch), the drum's short name and its cells, a | between the measures."
  [p]
  (let [{:keys [num den]} (meter-map p)
        n    (measures p)
        wide (apply max 0 (map (comp count drum-abbr :program) (tracks p)))
        row  (fn [t] (str "  " (format (str "%-" wide "s") (drum-abbr (:program t))) "  |"
                          (apply str (map #(str (measure-cells p t %) "|") (range n)))))]
    (str "pattern " num "/" den ", " n (if (= 1 n) " measure" " measures")
         (if (empty? (tracks p))
           " (no tracks)"
           (apply str (map #(str "\n" (row %)) (ordered p)))))))
