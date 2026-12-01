(ns musics.gui.envelope
  "The drawing of an envelope, as data: the points of an `Envelope` (time in whole notes, a value,
   the interpolation to the next point) turned into the line a window draws and the dots on it,
   like a stave diagram. Pure: no JavaFX, so it is tested as numbers; `musics.gui.components/
   envelope-view` puts it on the screen.

   The line is what the engine reads: a step is flat to the next point and then a jump, a linear
   ramp straight, a smooth or an ease curve sampled with the very function `Envelope` samples with
   (`musics.domain.context/easing`), and after the last point the value is held."
  (:require [musics.domain.context :as c]))

(defn points
  "The points of env as [[time value ip] …] in time order."
  [env]
  (mapv (fn [[t [v ip]]] [t v ip]) @(:points-atom env)))

(defn numeric?
  "Does every point of pts hold a number (a ramp and a drawing are of numbers)?"
  [pts]
  (every? #(number? (second %)) pts))

(def ^:private ease-samples 12)

(defn line
  "The line through pts as [[t v] …], the corners of a step included, held to end-t."
  [pts end-t]
  (let [pts (vec pts)]
    (vec
      (concat
        (mapcat
          (fn [[[t0 v0 ip] [t1 v1]]]
            (cond
              (or (nil? ip) (#{:fixed :step :invalid} ip)) [[t0 v0] [t1 v0]]
              (#{:lin-up :lin-down} ip)                    [[t0 v0] [t1 v1]]
              :else (let [e (c/easing ip)]
                      (for [i (range (inc ease-samples))
                            :let [f (/ i (double ease-samples))]]
                        [(+ t0 (* f (- t1 t0))) (+ (* (- 1 (e f)) v0) (* (e f) v1))]))))
          (partition 2 1 pts))
        (let [[t v] (peek pts)] [[t v] [(max end-t t) v]])))))

(defn bounds
  "{:t-max :v-min :v-max} the drawing of pts covers: time from 0 to a sixth past the last point (one
   whole note for a single point at 0), and the values from v-lo to v-hi when they are given (the
   range of a key), else those of the points, a tenth wider each way, a flat line in the middle."
  ([pts] (bounds pts nil nil))
  ([pts v-lo v-hi]
   (let [last-t (apply max 0 (map first pts))
         vs     (map second pts)
         lo     (or v-lo (apply min vs))
         hi     (or v-hi (apply max vs))
         pad    (if (== lo hi) 1.0 (* 0.1 (- hi lo)))]
     {:t-max (if (pos? last-t) (* last-t 1.2) 1.0)
      :v-min (if v-lo lo (- lo pad))
      :v-max (if v-hi hi (+ hi pad))})))

(defn layout
  "The drawing of pts in a box of width by height, with a margin: {:line [x y x y …] :dots [[x y] …]},
   x from the left, y from the top, so a higher value is higher. bounds are {:t-max :v-min :v-max}."
  [pts {:keys [width height margin] :or {margin 4}} {:keys [t-max v-min v-max]}]
  (let [w  (- width (* 2 margin))
        h  (- height (* 2 margin))
        x  (fn [t] (+ margin (* w (/ (double t) t-max))))
        y  (fn [v] (+ margin (* h (- 1.0 (/ (- (double v) v-min) (- v-max v-min))))))
        xy (fn [[t v]] [(x t) (y v)])]
    {:line (vec (mapcat xy (line pts t-max)))
     :dots (mapv (fn [[t v]] (xy [t v])) pts)}))

;; ---------------------------------------------------------------------------
;; editing: the points move, are added and taken away; each fn takes pts and gives pts
;; ---------------------------------------------------------------------------

(def shapes
  "The shapes of the line that leaves a point, [ip name]: what the editor offers."
  [[:fixed "step"] [:lin-up "linear"] [:smooth "smooth"] [:ease-in "ease in"] [:ease-out "ease out"]])

(def tctx-shapes
  "The shapes a curve of the tctx can have, which the mu text can write: a step, or a ramp (< >)."
  [[:step "step"] [:lin-up "linear"]])

(defn free-range
  "[v-min v-max] for the editor of a curve whose key has no range of its own: the values of pts with
   half their spread to spare each way, not below 0 when none of them is."
  [pts]
  (let [vs   (map second pts)
        lo   (double (apply min vs))
        hi   (double (apply max vs))
        span (max (- hi lo) 1.0)
        v-min (- lo (* 0.5 span))]
    [(if (>= lo 0) (max 0.0 v-min) v-min) (+ hi (* 0.5 span))]))

(defn unlayout
  "The time and the value at pixel px py of a box laid out as `layout` lays it out: the inverse of
   it, [t v], not clamped to anything."
  [{:keys [width height margin] :or {margin 4}} {:keys [t-max v-min v-max]} px py]
  (let [w (- width (* 2 margin))
        h (- height (* 2 margin))]
    [(* t-max (/ (- px margin) (double w)))
     (+ v-min (* (- v-max v-min) (- 1.0 (/ (- py margin) (double h)))))]))

(defn- snap-time [t grid]
  (/ (Math/round (double (/ t grid))) (/ 1 grid)))

(defn- snap-value [v {:keys [v-min v-max integral?]}]
  (let [v (-> v (max v-min) (min v-max))]
    (if integral? (Math/round (double v)) (/ (Math/round (* v 100.0)) 100.0))))

(defn move-point
  "pts with the point idx at time t and value v, the time snapped to a grid (1/16 of a whole note
   unless :grid says otherwise) and kept strictly between its neighbours' (a grid apart), the first
   point's time kept as it is when it is at 0, and the value clamped to :v-min :v-max, a whole number
   when :integral?."
  [pts idx t v {:keys [grid] :or {grid 1/16} :as opts}]
  (let [pts   (vec pts)
        n     (count pts)
        [t0 _ ip] (nth pts idx)
        lo    (if (pos? idx) (+ (first (nth pts (dec idx))) grid) 0)
        hi    (if (< idx (dec n)) (- (first (nth pts (inc idx))) grid) ##Inf)
        t'    (if (and (zero? idx) (zero? t0)) 0 (-> (snap-time t grid) (max lo) (min hi)))]
    (assoc pts idx [t' (snap-value v opts) ip])))

(defn insert-point
  "[pts' idx] with a new point at time t and value v (snapped and clamped as move-point does), its
   shape that of the point before it (a step before the first), idx where it is; [pts nil] when a
   point is already there."
  [pts t v {:keys [grid] :or {grid 1/16} :as opts}]
  (let [pts (vec pts)
        t'  (snap-time t grid)]
    (if (some #(= t' (first %)) pts)
      [pts nil]
      (let [idx (count (take-while #(< (first %) t') pts))
            ip  (if (pos? idx) (nth (nth pts (dec idx)) 2) :fixed)]
        [(into (subvec pts 0 idx) (cons [t' (snap-value v opts) ip] (subvec pts idx))) idx]))))

(defn remove-point
  "pts without the point idx; as they are when only two points are left (a curve of one is a value)."
  [pts idx]
  (if (<= (count pts) 2)
    (vec pts)
    (into (subvec (vec pts) 0 idx) (subvec (vec pts) (inc idx)))))

(defn set-shape
  "pts with the line leaving the point idx of shape ip; a linear one rises or falls to the next
   value, as a < or a > writes it."
  [pts idx ip]
  (let [pts (vec pts)
        nxt (get pts (inc idx))
        ip  (if (and (#{:lin-up :lin-down} ip) nxt)
              (if (>= (second nxt) (second (nth pts idx))) :lin-up :lin-down)
              ip)]
    (assoc-in pts [idx 2] ip)))
