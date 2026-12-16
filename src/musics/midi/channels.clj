(ns musics.midi.channels
  "The MIDI channel pool, shared by the live engine (musics.engine) and
   the file writer (musics.midi.file): a pure value, taken and released
   per voice layer ([path layer]).

   A tuning of twelve keys retunes a channel (:tune among the cc, the octave tuning message) and
   costs no channel of its own; pitch bend is left for what that cannot say.

   A part (voice layer) takes a free channel at its first note and keeps it until its voice
   ends; alone there, it sends only what differs -- a program change, a CC -- before a note. The
   channel taken is the one free longest, so that a note still fading keeps its settings. Parts
   share only when none is free: a channel carrying the same [program cc] (cc {10 pan}), else
   one with the same instrument, played with its settings, one tuned and bent alike if there is
   one; else the note gets none. A shared channel is never changed. 14 channels: 9 is percussion, 0 the keyboard passed through from
   MIDI in (musics.input.midi/thru-channel).")

(def channels
  "The channels parts play on."
  (vec (remove #{0 9} (range 16))))

(def empty-pool
  "{:claims {channel {:key [program cc] :refcount n}} :voices {[path layer] [channel key]}
    :free [channel], the one free longest first
    :left {channel #{control}}, the controls a channel was last given away from their default,
    kept when the channel is freed: the synth keeps them.
    :lent #{[path layer]}, the parts told they play with another's settings}"
  {:claims {} :voices {} :free channels :left {} :lent #{}})

(defn- carrying [claims key]
  (some (fn [[ch {k :key}]] (when (= k key) ch)) claims))

(defn- release [pool ch]
  (if-let [{:keys [refcount]} (get-in pool [:claims ch])]
    (if (<= refcount 1)
      (-> pool (update :claims dissoc ch) (update :free conj ch))
      (update-in pool [:claims ch :refcount] dec))
    pool))

(def bend-range
  "The pitch bend range mu sets (RPN 0) on a channel before it bends there, in semitones: a bend
   of 8192 +- 8192 is +- this many: two octaves, for \\port to slide in."
  24)

(def bend-centre 8192)

(def reverb-cc 91)

(def chorus-cc 93)

(def vibrato-cc "The modulation wheel: vibrato depth." 1)

(def expression-cc "Expression: loudness that may change while a note sounds." 11)

(def pedal-cc "The sustain pedal." 64)

(def sostenuto-cc "The sostenuto pedal: holds the keys down when it goes down." 66)

(def soft-cc "The soft pedal." 67)

(def sound-ccs
  "The controls of an instrument's sound, by context key; 64 is the instrument's own."
  {"Resonance" 71, "Release" 72, "Attack" 73, "Brightness" 74, "Decay" 75})

(def holding-ccs "The pedals that keep notes sounding, lifted when a voice ends."
  [pedal-cc sostenuto-cc])

(def control-defaults
  "What a channel given something else goes back to for a timbre that says nothing of it: the
   bend's centre, General MIDI's reverb send, and no chorus
   or vibrato, full expression, the pedals up, the sound the
   instrument's own."
  {:bend bend-centre, reverb-cc 40, chorus-cc 0, vibrato-cc 0, expression-cc 127, pedal-cc 0, sostenuto-cc 0, soft-cc 0, 71 64, 72 64, 73 64, 74 64, 75 64, :tune (vec (repeat 12 0.0))})

(defn bend-with
  "The 14-bit pitch bend that is a and b together (each a bend, 8192 the centre; nil is none)."
  [a b]
  (max 0 (min 16383 (+ (or a bend-centre) (- (or b bend-centre) bend-centre)))))

(defn bent
  "cc for the notes that need micro, a bend to reach a pitch between the keys (nil: none): the
   two bends add."
  [cc micro]
  (if micro (assoc cc :bend (bend-with micro (:bend cc))) cc))

(defn- pitched-as
  "What of cc says at which pitch a key sounds."
  [cc]
  [(get cc :tune (:tune control-defaults)) (get cc :bend bend-centre)])

(defn- same-instrument
  "A channel with program, for a part wanting cc: one tuned and bent as cc is before any other,
   and own before the others among either."
  [claims program cc own]
  (let [with (->> claims
                  (filter (fn [[_ {[p] :key}]] (= p program)))
                  (sort-by (fn [[ch]] (if (= ch own) 0 1))))
        want (pitched-as cc)]
    (first (or (first (filter (fn [[_ {[_ c] :key}]] (= want (pitched-as c))) with))
               (first with)))))

(def effect-defaults
  "The effect sends, which the drum channel takes too, as the synth starts them."
  (select-keys control-defaults [reverb-cc chorus-cc]))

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

(defn- join
  "pool with the part at path moved to channel ch, which others hold, and recorded with what
   the channel carries: a part that wanted something else tries again at its next note."
  [pool path ch]
  (let [[old] (get-in pool [:voices path])
        pool  (release pool old)]
    (-> pool
        (update-in [:claims ch :refcount] inc)
        (assoc-in [:voices path] [ch (get-in pool [:claims ch :key])]))))

(defn take-channel
  "[pool' channel sends lent] for the part path playing key, [program cc]: sends what the
   channel still needs before the note ({:program :cc}, all of it on a fresh channel), nil
   when nothing; channel nil when no channel is free and none has the instrument; lent true the
   first time the part plays with another's settings."
  [pool path [program cc :as key]]
  (let [[ch k] (get-in pool [:voices path])
        alone? (and ch (= 1 (get-in pool [:claims ch :refcount])))]
    (cond
      (and alone? (= k key))
      [pool ch nil]

      alone?
      (let [[pool sends] (settle (-> pool (assoc-in [:claims ch :key] key) (assoc-in [:voices path] [ch key]))
                                 ch cc (changes k key))]
        [pool ch sends])

      (and ch (= k key))
      [pool ch nil]

      (seq (:free pool))
      (let [free (first (:free pool))
            pool (-> (release pool ch) (update :free (comp vec rest)))
            [pool sends] (settle (-> pool (assoc-in [:claims free] {:key key :refcount 1})
                                     (assoc-in [:voices path] [free key]))
                                 free cc {:program program :cc cc})]
        [pool free sends])

      :else
      (if-let [same (carrying (:claims pool) key)]
        [(join pool path same) same nil]
        (if-let [near (same-instrument (:claims pool) program cc ch)]
          [(-> (join pool path near) (update :lent conj path)) near nil (not (contains? (:lent pool) path))]
          [(-> pool (release ch) (update :voices dissoc path)) nil nil])))))

(defn move-control
  "[pool' send?] for controller n of channel ch going to v while a note sounds, asked for by the
   part path: only where the part has the channel to itself and the channel is not there already.
   The channel's key follows, so the next note sends what differs from where the movement ended."
  [pool path ch n v]
  (if (and (= ch (first (get-in pool [:voices path])))
           (= 1 (get-in pool [:claims ch :refcount]))
           (not= v (get (second (get-in pool [:claims ch :key])) n (control-defaults n))))
    (let [[program cc] (get-in pool [:claims ch :key])
          default? (= v (control-defaults n))
          key      [program (if default? (dissoc cc n) (assoc cc n v))]]
      [(-> pool
           (assoc-in [:claims ch :key] key)
           (assoc-in [:voices path] [ch key])
           (update-in [:left ch] (fnil (if default? disj conj) #{}) n))
       true])
    [pool false]))

(defn lift-pedals
  "[pool' [[channel control] ...]]: the pedals among controls that the voice at path holds down,
   on the channels where it is the only one, to be sent lifted; pool' has them lifted."
  [pool path controls]
  (reduce (fn [acc [[vp :as k] [ch]]]
            (if (= vp path)
              (reduce (fn [[pool lifted] n]
                        (let [[pool send?] (move-control pool k ch n 0)]
                          [pool (cond-> lifted send? (conj [ch n]))]))
                      acc controls)
              acc))
          [pool []] (:voices pool)))

(defn release-voice
  "pool with every channel the voice at path holds (one per layer) released."
  [pool path]
  (reduce (fn [p [[vp :as k] [ch]]]
            (if (= vp path) (-> p (release ch) (update :voices dissoc k) (update :lent disj k)) p))
          pool (:voices pool)))
