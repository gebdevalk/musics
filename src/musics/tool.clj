(ns musics.tool
  "mu's tool words as Clojure functions: making, reading and reshaping
   any material -- a seq, a parallel, data, a stream -- keeping its form
   (a seq gives a seq, a stream a stream). Registered as the words of
   mu's tool namespace by musics.mu.library, as musics.music's are as
   music's; their names are mu's, so clojure.core's own are written in
   full here."
  (:refer-clojure :exclude [last nth take take-last drop-last partition shuffle
                            interleave filter remove take-while drop-while distinct dedupe map
                            iterate range concat flatten sort find])
  (:require [clojure.core :as core]
            [clojure.string :as str]
            [musics.algo.numeric.random :as random]
            [musics.common.music-elements :as el]
            [musics.mu.eval :as e]
            [musics.mu.material :as mt]
            [musics.mu.print :as p]
            [musics.mu.value :as v]))

(defn- fail [& parts] (throw (ex-info (str/join " " parts) {})))

(defn- count!
  "n, a whole number from 0."
  [n]
  (when-not (and (integer? n) (>= n 0)) (fail "needs a count (a whole number, 0 or more) on top, got" (p/show n)))
  n)

(defn- quotation! [q]
  (when-not (v/quotation? q) (fail "needs a quotation '( … ) on top"))
  q)

(defn- each
  "f (a fn of the elements) on x's elements, in x's form."
  [x f]
  (mt/reshape-keeping x f))

;; -- make -------------------------------------------------------------------

(defn range
  "The numbers from a up to (not including) b."
  {:mu {:names [".."]}}
  [a b]
  (when-not (and (number? a) (number? b)) (fail "needs two numbers"))
  (core/range a b))

(defn pull
  "n results of calling f, as a list: a quotation that leaves one value
   ('( 0.0 1.0 random/normal ) 12 pull), a function of nothing that keeps its
   state (60.0 2.0 walk/walk 16 pull) or a generator with a :value function
   (lorenz/lorenz 24 pull)"
  [f n]
  (when-not (and (integer? n) (<= 0 n 100000)) (fail "needs a count 0 to 100000 on top, got" (p/show n)))
  (let [step (cond (v/quotation-record? f) #(let [left (e/call [] f)]
                                             (when (empty? left) (fail "the quotation leaves nothing"))
                                             (peek left))
                   (fn? f)                 f
                   (and (map? f) (fn? (:value f))) (:value f)
                   :else (fail "needs a quotation '( … ), a function of nothing or a generator below the count, got" (p/show f)))]
    (vec (repeatedly n step))))

(defn iterate
  "x, then q of x, then q of that, forever: 1 '( 2 + ) iterate 4 take"
  [x q]
  (quotation! q)
  (mt/endless (core/iterate #(peek (e/call [%] q)) x)))

(defn scale
  "A key's scale, one octave up from its tonic, as a seq; or a root
   pitch number and intervals as the pitches."
  {:mu {:optional {:intervals (complement mt/key?)}}}
  ([key]
   (when-not (mt/key? key) (fail "needs a key, or a root pitch number and intervals, got" (p/show key)))
   (mt/key-line key (core/map #(+ 60 %) (el/key-pitches key))))
  ([root intervals]
   (when-not (number? root) (fail "needs a root pitch number under the intervals, or a key"))
   (core/map #(+ root %) (mt/elements intervals))))

;; -- access -----------------------------------------------------------------

(defn last
  "The last element"
  [x]
  (let [els (mt/finite! "last" (mt/elements x))]
    (when (empty? els) (fail "nothing in" (p/show x)))
    (core/last els)))

(defn- path-of
  "An index as a vector of whole numbers: n, or a data list '[1 2], the
   part counted 1, then the element counted 2 inside it."
  [word idx]
  (let [path (cond (integer? idx) [idx]
                   (or (v/material? idx) (v/pcset? idx) (sequential? idx)) (vec (mt/elements idx))
                   :else nil)]
    (when-not (and (seq path) (every? #(and (integer? %) (>= % 0)) path))
      (fail (str word ":") "needs a whole number from 0 or a path '[1 2] of them, got" (p/show idx)))
    path))

(defn nth
  "The element counted n from 0; a path '[1 2] goes down: element 1, then
   its element 2. A reference alone (r @) gives the value it holds"
  {:mu {:names ["@"] :arity (fn [stack] (if (v/ref? (peek stack)) 1 2))}}
  ([r] (v/ref-get r))
  ([x n]
   (reduce (fn [c i]
             (let [e (core/nth (mt/elements c) i ::none)]
               (when (= ::none e) (fail i "is past the end of" (p/show c)))
               e))
           x (path-of "nth" n))))

(defn- matching
  "A test of one element: the quotation q, or the value q is, compared as
   mu prints it."
  [word q]
  (if (v/quotation? q)
    #(mt/result word q %)
    (let [shown (p/show q)] #(= shown (p/show %)))))

(defn find
  "The first element a quotation accepts, else nil:
   [c e g c'] '( pitch 65 > ) find gives G4/4"
  [x q]
  (core/first (core/filter (matching "find" q) (mt/finite! "find" (mt/elements x)))))

(defn index-of
  "Where the first element is that a quotation accepts, or that equals a
   value as mu prints it, counted from 0 as nth counts (a bar line is an
   element too), else nil: [c e g] e index-of gives 1"
  [x q]
  (let [t (matching "index-of" q)]
    (core/first (keep-indexed (fn [i e] (when (t e) i)) (mt/finite! "index-of" (mt/elements x))))))

(defn indexes
  "Every place a quotation accepts, or that equals a value as mu prints
   it, counted from 0 as nth counts (a bar line is an element too), as a
   list: [C4 E4 C4 E4] C4 indexes gives '[0 2]; none gives '[]"
  [x q]
  (let [t  (matching "indexes" q)
        ns (core/keep-indexed (fn [i e] (when (t e) i)) (mt/finite! "indexes" (mt/elements x)))]
    (mt/read-text (str "'[" (str/join " " ns) "]"))))

(defn sum
  "The numbers of a stream added: '[1 2 3] sum gives 6; x durations sum is
   a seq's length"
  [x]
  (reduce + 0 (mt/numbers-of "sum" x)))

(defn mean
  "The mean of a stream's numbers, exact: '[60 62 65] mean gives 187/3"
  [x]
  (let [ns (mt/numbers-of "mean" x)]
    (when (empty? ns) (fail "needs at least one number"))
    (/ (reduce + ns) (core/count ns))))

(defn sort
  "A stream's numbers, the smallest first: '[3 1 2] sort gives '[1 2 3]; with
   a key q on top, any elements by the number it reads from each, the first
   of equals first: [g c e] '( pitch ) sort gives [c e g]"
  {:mu {:optional {:q v/quotation?}}}
  ([x]
   (when (or (v/material? x) (mt/leaf? x))
     (fail "needs numbers, got" (p/show x) "-- to sort music, give a key: x '( pitch ) sort"))
   (each x (fn [_] (core/sort (mt/numbers-of "sort" x)))))
  ([x q]
   (quotation! q)
   (each x (fn [els]
             (let [keyed (mapv (fn [el] [(mt/result "sort" q el) el]) (mt/finite! "sort" els))]
               (when-let [bad (first (core/remove (comp number? first) keyed))]
                 (fail "the key must read a number from each element, got" (p/show (first bad))))
               (core/map second (core/sort-by first keyed)))))))

(defn intervals
  "The steps between a stream's numbers, each minus the one before:
   '[60 64 67] intervals gives '[4 3]; x pitches intervals for a seq"
  [x]
  (each x (fn [_] (let [ns (mt/numbers-of "intervals" x)] (core/map - (core/rest ns) ns)))))

(defn length
  "How many elements (duration is the time a seq takes)"
  [x]
  (core/count (mt/finite! "length" (mt/elements x))))

;; -- form -------------------------------------------------------------------

(defn take
  "x cut to its first n elements"
  [x n]
  (let [n (count! n) x (mt/streamed x)]
    (if (mt/endless? x) (core/take n x) (each x (partial core/take n)))))

(defn take-last
  "x cut to its last n elements"
  [x n]
  (each x #(core/take-last (count! n) (mt/finite! "take-last" %))))

(defn drop-last
  "x without its last n elements"
  [x n]
  (each x #(core/drop-last (count! n) (mt/finite! "drop-last" %))))

(defn head
  "The first element: [c d e f] head gives C4/4 (n take is the first n)"
  [x]
  (let [els (mt/elements x)]
    (when (empty? els) (fail "nothing in" (p/show x)))
    (core/first els)))

(defn tail
  "x without its first element: [c d e f] tail gives [d e f] (split-at cuts
   at any n)"
  [x]
  (each x (partial core/drop 1)))

(defn rotate
  "x rotated by n, wrapping around, now (% rotates music anew as it plays)"
  [x n]
  (each x (fn [xs] (let [v (vec (mt/finite! "rotate" xs)) k (if (seq v) (mod (count! n) (core/count v)) 0)]
                     (core/concat (core/drop k v) (core/take k v))))))

(defn- not-endless!
  "A loop without an end is one element: ordering it does nothing."
  [sign x]
  (when (and (mt/repetition? x) (= :infinite (mt/repeat-count x)))
    (fail (str sign ":") "a loop has no order of its own to change -- write" sign "before ~, as [c d e]" (if (= sign "%") "1 %" "?") "~")))

(defn rotating
  "Music: rotate n [ x ], rotated n places further each time it plays, as
   written the first time ([c d e] 1 % ~ rotates every pass); data or a
   stream: rotated now, as rotate"
  {:mu {:names ["%"]}}
  [x n]
  (if (mt/music? x)
    (let [_ (not-endless! "%" x) k (count! n) m (mt/as-line x)]
      (or (mt/marked-seq m {:rotate k})
          (mt/read-text (str "rotate " k " " (p/show m)))))
    (rotate x n)))

(defn- grouped
  "The groups of x's elements as x's form gives them: data of data for
   data, a seq of seqs for music, else the groups."
  [x groups]
  (cond (vector? x)                         (with-meta (mapv #(with-meta (vec %) (meta x)) groups) {:data-type nil})
        (or (v/material? x) (mt/leaf? x))   (mt/line (core/map mt/line groups))
        :else                               groups))

(defn partition
  "In groups of n elements"
  [x n]
  (when (zero? (count! n)) (fail "needs a size above 0"))
  (grouped x (partition-all n (mt/finite! "partition" (mt/elements x)))))

(defn- orders
  "Every order of the positions 0..n-1, as the first position runs through
   them first: [0 1 2] [0 2 1] [1 0 2] [1 2 0] [2 0 1] [2 1 0]."
  [n]
  ((fn step [xs]
     (if (empty? xs)
       [[]]
       (for [i (core/range (core/count xs))
             more (step (core/concat (core/take i xs) (drop (inc i) xs)))]
         (cons (core/nth xs i) more))))
   (vec (core/range n))))

(defn perms
  "x's elements in every order, up to 6 elements (720 orders): music as a
   seq of groups, [b c d] perms the six groups ( b c d ) ( b d c ) ( c b d )
   ( c d b ) ( d b c ) ( d c b ), the written order first; a list as a list
   of lists"
  [x]
  (let [els (vec (mt/finite! "perms" (mt/elements x)))
        n   (core/count els)]
    (when (zero? n) (fail "perms: needs an element"))
    (when (> n 6) (fail "perms:" n "elements make" (reduce * (core/range 1 (inc n))) "orders -- 6 elements at most (720)"))
    (if (or (v/material? x) (mt/leaf? x))
      (mt/line (core/map (fn [o] (mt/group-of (core/map els o))) (orders n)))
      (with-meta (mapv (fn [o] (with-meta (mapv els o) (meta x))) (orders n)) {:data-type nil}))))

(defn parts
  "x split into n parts as equal as can be, the longer first:
   [a b c d] 2 parts gives [[a b] [c d]]"
  [x n]
  (let [xs (vec (mt/finite! "parts" (mt/elements x))) k (core/count xs)]
    (when-not (<= 1 (count! n) k) (fail "can't split" k "elements into" n "parts"))
    (let [sizes (core/map #(+ (quot k n) (if (< % (rem k n)) 1 0)) (core/range n))]
      (grouped x (core/map (fn [from size] (subvec xs from (+ from size))) (reductions + 0 sizes) sizes)))))

(defn shuffle
  "x in a random order, now (? orders music anew as it plays)"
  [x]
  (each x (comp random/shuffle #(mt/finite! "shuffle" %))))

(defn shuffling
  "Music: shuffle [ x ], in a new random order each time it plays
   ([c d e] ? ~ loops, shuffled every pass); data or a stream:
   shuffled now, as shuffle"
  {:mu {:names ["?"]}}
  [x]
  (if (mt/music? x)
    ;; without its own name: shuffle [name: …] would define a name that may be stored already
    (let [_ (not-endless! "?" x) m (mt/as-line x)]
      (or (mt/marked-seq m {:shuffle true})
          (mt/read-text (str "shuffle " (p/show (assoc-in m [:repo (:id m) :id] nil))))))
    (shuffle x)))

(defn sputter
  "Some elements repeated at random, a stutter"
  [x]
  (each x (comp random/sputter vec #(mt/finite! "sputter" %))))

(defn- joined
  "a and b as seqs of one: every instruction of both stays where it is
   written, so b's settings begin where b does (and carry on after it, as
   they would in text); anything else by elements."
  [a b]
  (let [sa (mt/items a) sb (mt/items b)]
    (if (and sa sb (= :SEQ (mt/kind a) (mt/kind b)))
      (mt/from-items a (into sa sb))
      (each a #(core/concat % (mt/elements b))))))

(defn- preceded
  "part, a voice of a parallel, with the instructions written at its
   start; anything but a plain seq is put in one first."
  [part instructions]
  (let [shown (p/show part)
        [_ name body] (re-matches #"(?s)\[([^\s:\[\]]+: )?(.*)\]" shown)]
    (mt/read-text (str "[" name (str/join " " instructions) " " (or body shown) "]"))))

(defn- voices-of
  "The parts b brings into a { }: its own if it is a parallel, its
   settings written into each, as they are left behind with it."
  [b]
  (if (= :PAR (mt/kind b))
    (let [ins   (for [[tag v] (mt/items b) :when (= :ins tag)] v)
          parts (mt/elements b)]
      (if (seq ins) (core/map #(preceded % ins) parts) parts))
    [b]))

(defn- side-by-side
  "The parts of a and b in one { }, a seq being one part; a parallel a
   keeps its settings, which reach the parts that join it."
  [a b]
  (doseq [x [a b]]
    (when-not (or (v/material? x) (mt/leaf? x))
      (fail "a parallel joins parallels and seqs, got" (p/show x))))
  (let [bs (voices-of b)]
    (if (= :PAR (mt/kind a))
      (mt/reshape a #(core/concat % bs))
      (mt/par-of (cons a bs)))))

(defn concat
  "a followed by b, one seq, as the text of both written together:
   [!mf c d] [!pp e f] concat gives [!mf c d !pp e f]. With a parallel,
   the parts of both in one { }, a seq being one part: {[a] [b]} {[c] [d]}
   concat gives {[a] [b] [c] [d]}, the second parallel's settings written
   into its parts"
  [a b]
  (if (some #(and (v/material? %) (= :PAR (mt/kind %))) [a b])
    (side-by-side a b)
    (joined a b)))

(defn flatten
  "x with the seqs inside it opened into it, one level: a b [2] flatten is a
   b concat; data opens the data inside it: '[1 '[2 3]] flatten is '[1 2 3]"
  [x]
  (let [data? (sequential? x)
        ;; a list inside data is a sequence, a seq inside music a :SEQ
        open? #(if data?
                 (and (sequential? %) (not (v/material? %)))
                 (and (v/material? %) (= :SEQ (mt/kind %))))]
    (if-let [slots (mt/items x)]
      (mt/from-items x (vec (mapcat (fn [[tag v :as slot]]
                                      (or (and (= tag :el) (open? v) (mt/items v)) [slot]))
                                    slots)))
      (each x #(core/mapcat (fn [e] (if (open? e) (mt/elements e) [e])) %)))))

(defn interleave
  "The elements of a and b, alternating"
  [a b]
  (each a #(core/interleave % (mt/elements b))))

;; -- a chunk: slice, splice, within -----------------------------------------

(defn- span
  "x's elements, checked for a chunk from start up to end (whole numbers,
   0 <= start <= end <= the element count; start < end when the chunk
   must hold something)."
  [word x start end non-empty?]
  (let [els (vec (mt/finite! word (mt/elements x)))]
    (when-not (and (integer? start) (integer? end) (<= 0 start end (core/count els))
                   (or (not non-empty?) (< start end)))
      (fail (str "needs a start and an end with 0 <= start " (if non-empty? "<" "<=") " end <= " (core/count els))
            "-- got" (p/show start) (p/show end)))
    els))

(defn- el-positions
  "Where the elements are among the slots (instructions between)."
  [slots]
  (vec (keep-indexed (fn [i [tag]] (when (= tag :el) i)) slots)))

(defn- edit
  "x with f applied to its slots at the end of path (f: slots, element
   positions, index -> slots), the instructions staying where written; a
   path goes down through the nested seqs."
  [word x idx f]
  (let [path (path-of word idx)
        slots (or (mt/items x) (mapv (fn [e] [:el e]) (mt/finite! word (mt/elements x))))
        pos   (el-positions slots)
        i     (core/first path)
        back  (fn [slots'] (if (mt/items x)
                             (mt/from-items x slots')
                             (each x (fn [_] (core/map second slots')))))]
    (if (next path)
      (do (when-not (< i (core/count pos)) (fail i "is past the end of" (p/show x)))
          (back (assoc slots (core/nth pos i) [:el (edit word (second (core/nth slots (core/nth pos i))) (vec (core/rest path)) f)])))
      (back (f slots pos i)))))

(defn- present!
  "The slot position of element i, else refused as span refuses."
  [pos i]
  (when-not (< i (core/count pos))
    (fail "needs an index with 0 <= n <" (core/count pos) "-- got" i))
  (core/nth pos i))

(defn put
  "x with the element at n replaced by y, one element; n a number or a
   path '[1 2]: [c d e] 1 g ! gives [c g e]"
  [x n y]
  (edit "put" x n (fn [slots pos i] (assoc slots (present! pos i) [:el y]))))

(defn insert
  "x with y, one element, put in before the element at n (n = the count
   appends); n a number or a path: [c d e] 1 g insert gives [c g d e]"
  [x n y]
  (edit "insert" x n
        (fn [slots pos i]
          (when-not (<= i (core/count pos)) (fail "needs an index with 0 <= n <=" (core/count pos) "-- got" i))
          (let [at (if (< i (core/count pos)) (core/nth pos i) (core/count slots))]
            (vec (core/concat (subvec slots 0 at) [[:el y]] (subvec slots at)))))))

(defn delete
  "x without the element at n; n a number or a path: [c d e] 1 _ gives
   [c e]"
  {:mu {:names ["_"]}}
  [x n]
  (edit "delete" x n
        (fn [slots pos i]
          (let [at (present! pos i)]
            (vec (core/concat (subvec slots 0 at) (subvec slots (inc at))))))))

(defn cut
  "x without the elements from start up to end, its instructions staying:
   [c d e f g] 1 3 cut gives [c f g]"
  [x start end]
  (let [els (span "cut" x start end true)
        slots (or (mt/items x) (mapv (fn [e] [:el e]) els))
        pos   (el-positions slots)
        gone  (set (core/subvec pos start end))
        slots' (vec (keep-indexed (fn [i s] (when-not (gone i) s)) slots))]
    (if (mt/items x)
      (mt/from-items x slots')
      (each x (fn [_] (core/map second slots'))))))

(defn- put-back
  "x with its elements start..end replaced by y's. On a seq the
   instructions stay as written, and a seq y brings its own: those
   before the first element replaced stay in front of y, those between
   the replaced elements wait after it for the next element to stay."
  [x start end y]
  (if-let [slots (mt/items x)]
    (let [pos (el-positions slots)
          n   (core/count pos)
          at  (if (< start n) (core/nth pos start) (core/count slots))
          [between tail] (if (= start end)
                           [[] (subvec slots at)]
                           (let [lst (core/nth pos (dec end))]
                             [(if (> lst at) (filterv (fn [[tag]] (= tag :ins)) (subvec slots (inc at) lst)) [])
                              (subvec slots (inc lst))]))
          ys  (or (when (= :SEQ (mt/kind y)) (mt/items y))
                  (mapv (fn [e] [:el e]) (mt/elements y)))]
      (mt/from-items x (vec (core/concat (subvec slots 0 at) ys between tail))))
    (each x (fn [els] (let [els (vec els)] (core/concat (subvec els 0 start) (mt/elements y) (subvec els end)))))))

(defn slice
  "The elements from start up to (not including) end, counted from 0 as
   nth counts: [c d e f g] 1 3 slice gives [d e]"
  [x start end]
  (span "slice" x start end true)
  (each x (fn [els] (subvec (vec els) start end))))

(defn splice
  "x with the elements from start up to end replaced by y's:
   [c d e f g] 1 3 [a b c] splice; start = end inserts"
  [x start end y]
  (span "splice" x start end false)
  (put-back x start end y))

(defn within
  "x with the chunk from start up to end run through q and put back where it came from:
   [c d e f g] 1 4 '( reverse ) within"
  [x start end q]
  (quotation! q)
  (span "within" x start end true)
  (let [out (e/call [(each x (fn [els] (subvec (vec els) start end)))] q)]
    (when-not (= 1 (core/count out))
      (fail "the quotation must leave one value, the chunk changed, left" (core/count out)))
    (put-back x start end (peek out))))

;; -- selection and map ------------------------------------------------------

(defn- by-test
  "f given a test of each element by q."
  [word f x q]
  (quotation! q)
  (each x (partial f #(mt/result word q %))))

(defn filter
  "x with only the elements q keeps: [c e g c'] '( pitch 65 < ) filter"
  [x q] (by-test "filter" core/filter x q))

(defn remove
  "x without the elements q drops; on a seq the later notes move earlier"
  [x q] (by-test "remove" (fn [t xs] (core/remove t xs)) x q))

(defn take-while
  "x cut at the first element q refuses, keeping what comes before"
  [x q] (by-test "take-while" core/take-while x q))

(defn drop-while
  "x without the elements before the first q refuses"
  [x q] (by-test "drop-while" core/drop-while x q))

(defn- by-print
  "f on xs, each element compared as mu prints it."
  [f xs]
  (core/map second (f (core/map (fn [x] [(p/show x) x]) xs))))

(defn distinct
  "x with each element once, the first time it comes (as printed)"
  [x]
  (each x (partial by-print (fn [shown] (let [seen (volatile! #{})]
                                          (core/filter (fn [[k]] (when-not (@seen k) (vswap! seen conj k))) shown))))))

(defn dedupe
  "x with an element repeated at once kept once (as printed)"
  [x]
  (each x (partial by-print #(core/map core/first (partition-by core/first %)))))

(defn choose-n
  "n elements, drawn at random without putting back"
  [x n]
  (each x #(random/choose-n (count! n) (vec (mt/finite! "choose-n" %)))))

(defn choose-from
  "As many elements, each drawn at random from x"
  [x]
  (each x (comp random/choose-from vec #(mt/finite! "choose-from" %))))

(defn select
  "One element, drawn by the weights"
  [x weights]
  (let [ws (vec (mt/finite! "select" (mt/elements weights)))
        xs (vec (mt/finite! "select" (mt/elements x)))]
    (when-not (and (seq xs) (= (core/count xs) (core/count ws)) (every? #(and (number? %) (not (neg? %))) ws))
      (fail "needs as many weights (numbers, not negative) as elements"))
    (random/weighted-choose xs ws)))

(defn map
  "Each element through q: notes give x's form back, anything else a
   stream -- [c e g] '( pitch ) map"
  [x q]
  (quotation! q)
  (let [ys (core/map #(mt/result "map" q %) (mt/elements x))]
    (cond
      (mt/endless? x) (mt/endless ys)
      (and (or (v/material? x) (mt/leaf? x)) (every? #(or (mt/leaf? %) (v/material? %)) ys))
      (mt/reshape-keeping (if (mt/leaf? x) (mt/line [x]) x) (constantly ys))
      :else ys)))
