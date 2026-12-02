(ns musics.matrix
  "A pattern as a matrix of numbers, and what the engine reads of it.

   **The matrix** (what is edited): time runs along the columns, the rows are sounds (a number, for a
   drum its MIDI key), a cell is a number, 0 for nothing. Only the rows in use are kept, a sorted map
   from the row's number to a `byte[length]` of its cells, so a drum added is a row added. A matrix is
   a value: `set-cell` copies the one row it changes and shares the others (the arrays are never
   changed in place), and `same?` compares by what the cells hold, since an array is not `=` to
   another.

   A cell is a **code**, 1 or more; what it adds to the volume is not in the matrix but in a table
   of dynamics, a vector indexed by code (nil for a code that is none). `drum-dynamics` is the
   table of musics.pattern: 1 a hit (+0), 2 an accent (+5), 3 a marcato (+10), 4 a ghost note (-20).

   **The realised form** (what plays): the matrix turned so time is the first index, a `byte[][]`
   of length entries. Entry t holds what sounds at step t as `[sound dynamic sound dynamic …]`, the
   sound the row's number, the dynamic the offset to the volume, the sounds in the order of their
   rows; a step with nothing is one shared empty array (`silence`). Reading step t is one array
   and a loop over the sounds that are there: no lookup, no allocation, no decoding."
  (:require [musics.pattern :as p]))

(def silence
  "The one array every step with nothing in it is."
  (byte-array 0))

(def drum-dynamics
  "The volume offset of a cell code of a drum pattern: 1 x, 2 >, 3 ^, 4 -."
  (into [nil] (map p/cell-dynamic (rest p/cell-order))))

;; ---------------------------------------------------------------------------
;; the matrix
;; ---------------------------------------------------------------------------

(defn matrix
  "An empty matrix of length steps."
  [length]
  (when-not (pos-int? length)
    (throw (ex-info (str "a matrix has 1 or more steps, not " (pr-str length)) {:length length})))
  {:length length :rows (sorted-map)})

(defn length [m] (:length m))

(defn row-numbers
  "The numbers of the rows in use, ascending."
  [m]
  (vec (keys (:rows m))))

(defn- check-step! [m t]
  (when-not (and (integer? t) (< -1 t (:length m)))
    (throw (ex-info (str "step " (pr-str t) " is outside the matrix, 0.." (dec (:length m))) {:step t}))))

(defn- check-row! [k]
  (when-not (and (integer? k) (<= 0 k 127))
    (throw (ex-info (str "a row is a number 0..127, not " (pr-str k)) {:row k}))))

(defn cell
  "The code at row k, step t; 0 where there is nothing (also for a row not in use)."
  [m k t]
  (check-step! m t)
  (if-let [^bytes r (get (:rows m) k)] (long (aget r t)) 0))

(defn set-cell
  "m with the cell at row k, step t set to code v (0 for nothing, up to 127). The row is added
   when it was not in use; only that row is copied."
  [m k t v]
  (check-row! k)
  (check-step! m t)
  (when-not (and (integer? v) (<= 0 v 127))
    (throw (ex-info (str "a cell is a code 0..127, not " (pr-str v)) {:cell v})))
  (let [^bytes old (get (:rows m) k)
        ^bytes r   (if old (aclone old) (byte-array (:length m)))]
    (aset r (int t) (byte v))
    (assoc-in m [:rows k] r)))

(defn row
  "The cells of row k as a vector of numbers, a row not in use all 0."
  [m k]
  (if-let [^bytes r (get (:rows m) k)] (mapv long r) (vec (repeat (:length m) 0))))

(defn trim
  "m without the rows that have nothing in them."
  [m]
  (update m :rows (fn [rows] (into (sorted-map) (remove (fn [[_ ^bytes r]] (every? zero? r))) rows))))

(defn same?
  "Do a and b hold the same cells (rows with nothing in them left out of the comparison)?"
  [a b]
  (let [ra (:rows (trim a)) rb (:rows (trim b))]
    (and (= (:length a) (:length b))
         (= (keys ra) (keys rb))
         (every? (fn [[k ^bytes r]] (java.util.Arrays/equals r ^bytes (get rb k))) ra))))

(defn from-pattern
  "The matrix of a drum pattern (musics.pattern): a row for each track, its key the row's number,
   a cell the index of its character in p/cell-order (. 0, x 1, > 2, ^ 3, - 4)."
  [pat]
  (reduce (fn [m t]
            (let [r (byte-array (count (:values t)))]
              (dotimes [i (count (:values t))]
                (aset r i (byte (.indexOf ^java.util.List p/cell-order (nth (:values t) i)))))
              (assoc-in m [:rows (:program t)] r)))
          (matrix (:length pat))
          (vals (:tracks pat))))

;; ---------------------------------------------------------------------------
;; the realised form
;; ---------------------------------------------------------------------------

(defn realise
  "The matrix turned so time is the first index: a byte[][] with an entry for each step, that step's
   sounds as [sound dynamic sound dynamic …], the sound the row's number, the dynamic the offset
   dynamics gives its cell's code (default drum-dynamics), a step with nothing the shared silence.
   Two passes over the rows: one counts what sounds at each step, one fills."
  ([m] (realise m drum-dynamics))
  ([m dynamics]
   (let [n     (int (:length m))
         ks    (long-array (keys (:rows m)))
         rs    ^objects (object-array (vals (:rows m)))
         nr    (alength ks)
         dyn   ^bytes (byte-array (map (fn [c] (if c (byte c) 0)) dynamics))
         have  (boolean-array (map some? dynamics))
         counts (int-array n)]
     (dotimes [i nr]
       (let [^bytes r (aget rs i)]
         (dotimes [t n]
           (let [c (aget r t)]
             (when-not (zero? c)
               (when-not (and (< c (alength have)) (aget have c))
                 (throw (ex-info (str "cell code " c " has no dynamic") {:code c :row (aget ks i) :step t})))
               (aset counts t (inc (aget counts t))))))))
     (let [out (object-array n)]
       (dotimes [t n]
         (aset out t (if (zero? (aget counts t)) silence (byte-array (* 2 (aget counts t))))))
       (let [fill (int-array n)]
         (dotimes [i nr]
           (let [^bytes r (aget rs i) k (byte (aget ks i))]
             (dotimes [t n]
               (let [c (aget r t)]
                 (when-not (zero? c)
                   (let [^bytes col (aget out t) j (* 2 (aget fill t))]
                     (aset col j k)
                     (aset col (inc j) (aget dyn c))
                     (aset fill t (inc (aget fill t))))))))))
       out))))

(defn sounds
  "How many sounds step t of realised form cols has."
  [^objects cols t]
  (quot (alength ^bytes (aget cols t)) 2))

(defn sound-at
  "The sound (row number) of the i-th sound of step t."
  [^objects cols t i]
  (long (aget ^bytes (aget cols t) (* 2 i))))

(defn dynamic-at
  "The dynamic offset of the i-th sound of step t."
  [^objects cols t i]
  (long (aget ^bytes (aget cols t) (inc (* 2 i)))))

(defn step
  "What sounds at step t as a vector of [sound dynamic], for looking at (playing reads the array)."
  [^objects cols t]
  (mapv (fn [i] [(sound-at cols t i) (dynamic-at cols t i)]) (range (sounds cols t))))

(defn steps
  "Every step of cols as a vector of what step returns."
  [^objects cols]
  (mapv #(step cols %) (range (alength cols))))
