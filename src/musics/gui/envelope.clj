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
