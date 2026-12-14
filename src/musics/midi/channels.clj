(ns musics.midi.channels
  "The MIDI channel pool, shared by the live engine (musics.engine) and
   the file writer (musics.midi.file): a pure value, taken and released
   per voice layer ([path layer]).

   A tuning of twelve keys retunes a channel (:tune among the cc, the octave tuning message) and
   costs no channel of its own; pitch bend is left for what that cannot say.

   A channel carries one timbre, [program cc] (cc {10 pan}), and voices
   playing exactly that share it. A voice whose timbre changes stays on
   its channel when it is alone there, sending only what changed -- a
   program change, a CC -- before its next note; one sharing its channel
   moves to a channel already carrying the new timbre, else to a free
   one. 15 channels (9 is percussion); with all of them carrying other
   timbres a note gets none, rather than take another voice's.")

(def channels (vec (remove #{9} (range 16))))

(def empty-pool
  "{:claims {channel {:key [program cc] :refcount n}} :voices {[path layer] [channel key]}
    :left {channel #{control}}}, :left the controls a channel was last given away from their
    default, kept when the channel is freed: the synth keeps them."
  {:claims {} :voices {} :left {}})

(defn- carrying [claims key]
  (some (fn [[ch {k :key}]] (when (= k key) ch)) claims))

(defn- release [pool ch]
  (if-let [{:keys [refcount]} (get-in pool [:claims ch])]
    (if (<= refcount 1)
      (update pool :claims dissoc ch)
      (update-in pool [:claims ch :refcount] dec))
    pool))

(def bend-range
  "The pitch bend range mu sets (RPN 0) on a channel before it bends there, in semitones: a bend
   of 8192 +- 8192 is +- this many."
  2)

(def bend-centre 8192)

(def reverb-cc 91)

(def control-defaults
  "What a channel given something else goes back to for a timbre that says nothing of it: the
   bend's centre, and General MIDI's reverb send."
  {:bend bend-centre, reverb-cc 40, :tune (vec (repeat 12 0.0))})

(defn tuning-message
  "The bytes of the MIDI Tuning Standard's two-byte octave tuning for channel: offsets, the
   cents each key of the octave from C is moved by, -100 to 100. The non-real-time form, which
   retunes the notes that start after it and leaves those sounding."
  ^bytes [channel offsets]
  (let [mask (bit-shift-left 1 channel)]
    (byte-array
     (map unchecked-byte
          (concat [0xF0 0x7E 0x7F 0x08 0x09
                   (bit-and (bit-shift-right mask 14) 0x03) (bit-and (bit-shift-right mask 7) 0x7F) (bit-and mask 0x7F)]
                  (mapcat (fn [cents]
                            (let [v (max 0 (min 16383 (+ 8192 (Math/round (* 81.92 (double cents))))))]
                              [(bit-shift-right v 7) (bit-and v 0x7F)]))
                          offsets)
                  [0xF7])))))

(defn micro-groups
  "[[bend keys] ...] for pitches (MIDI numbers, some between the keys), in order of first
   appearance: the notes to sound on each channel. keys are whole MIDI keys, each pitch's nearest
   (halfway goes down); bend is the 14-bit pitch bend that moves them to the pitch, nil on the
   key itself. All whole: one group, no bend. offsets, when given, are the cents the channel's
   tuning moves each key of the octave by: a pitch takes the key that then needs the least bend,
   none for a pitch the tuning holds."
  ([pitches] (micro-groups pitches nil))
  ([pitches offsets]
   (if (and (not offsets) (every? integer? pitches))
     [[nil (vec pitches)]]
     (let [per  (/ bend-centre bend-range)
           off  (fn [n] (if offsets (/ (nth offsets (mod n 12)) 100.0) 0.0))
           one  (fn [p]
                  (let [near (long (Math/ceil (- (double p) 0.5)))
                        away (fn [n] (abs (- (double p) n (off n))))
                        ;; min-key takes the last of equals: the nearest key wins a tie
                        n    (if offsets (apply min-key away [(dec near) (inc near) near]) near)
                        n    (max 0 (min 127 n))
                        u    (Math/round (* (double per) (- (double p) n (off n))))]
                    [(when-not (zero? u) (+ bend-centre u)) n]))]
       (->> pitches (map one)
            (reduce (fn [acc [b n]] (if (some #(= b (first %)) acc)
                                      (mapv #(if (= b (first %)) (update % 1 conj n) %) acc)
                                      (conj acc [b [n]])))
                    []))))))

(defn- changes
  "What to send moving a channel from timbre from to timbre to:
   {:program p :cc {n v}}, each only when it differs. A :bend among the cc is the pitch bend, not
   a controller."
  [[from-program from-cc] [program cc]]
  (let [cc (into {} (remove (fn [[n v]] (= v (get from-cc n))) cc))]
    (cond-> {}
      (not= from-program program) (assoc :program program)
      (seq cc)                    (assoc :cc cc))))

(defn- settle
  "[pool' sends'] for channel ch about to carry cc: sends, plus the default of each control the
   channel was left with that cc says nothing of."
  [pool ch cc sends]
  (let [sends (reduce (fn [s n] (if (contains? cc n) s (assoc-in s [:cc n] (control-defaults n))))
                      sends (get-in pool [:left ch]))]
    [(assoc-in pool [:left ch] (set (filter #(contains? cc %) (keys control-defaults))))
     (not-empty sends)]))

(defn take-channel
  "[pool' channel sends] for the voice layer path playing key, [program
   cc]: sends what the channel still needs before the note ({:program
   :cc}, all of it on a fresh channel), nil when nothing; channel nil
   when every channel carries another timbre."
  [pool path [program cc :as key]]
  (let [[ch k] (get-in pool [:voices path])
        shared (carrying (:claims pool) key)]
    (cond
      (and ch (= k key))
      [pool ch nil]

      shared
      [(-> pool (release ch) (update-in [:claims shared :refcount] inc) (assoc-in [:voices path] [shared key]))
       shared nil]

      ;; alone on its channel: it stays, the channel carrying the new timbre
      (and ch (= 1 (get-in pool [:claims ch :refcount])))
      (let [[pool sends] (settle (-> pool (assoc-in [:claims ch :key] key) (assoc-in [:voices path] [ch key]))
                                 ch cc (changes k key))]
        [pool ch sends])

      :else
      (let [pool (-> pool (release ch) (update :voices dissoc path))]
        (if-let [free (some #(when-not (contains? (:claims pool) %) %) channels)]
          (let [[pool sends] (settle (-> pool (assoc-in [:claims free] {:key key :refcount 1})
                                         (assoc-in [:voices path] [free key]))
                                     free cc {:program program :cc cc})]
            [pool free sends])
          [pool nil nil])))))

(defn release-voice
  "pool with every channel the voice at path holds (one per layer) released."
  [pool path]
  (reduce (fn [p [[vp :as k] [ch]]]
            (if (= vp path) (-> p (release ch) (update :voices dissoc k)) p))
          pool (:voices pool)))
