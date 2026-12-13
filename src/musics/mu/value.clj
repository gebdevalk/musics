(ns musics.mu.value
  "mu's musical values: what a literal becomes on the stack, without
   entering the repo.

   The literals of one input are walked together, in order, against the
   current repo (up to each :=, after which the input reads on afresh),
   so a duration carries over and a relative pitch follows the note
   before it; each input starts fresh. A bare leaf becomes the
   leaf itself; any other literal a Material: its id and a repo holding
   it with everything it refers to. Nothing reaches musics.repo here --
   storing is R! (doc/md/mu-repl.md)."
  (:require [clojure.string :as str]
            [musics.domain.context :as c]
            [musics.input.reader.walker :as walker]
            [musics.mu.grammar :as g]))

(defrecord Material [id repo])
;; :base, assoc'd on, is the repo the literal was read against: what the
;; literal itself created or redefined is what differs from it.

(defn material? [x] (instance? Material x))

(defrecord Quotation [body source]
  ;; a quotation is a function of what it is given, so a Clojure function that
  ;; takes a fn (a fitness function, a constraint) takes '( … ) as well: the
  ;; arguments go on a stack of their own, the top of what is left is the result
  clojure.lang.IFn
  (invoke [this a]
    (peek ((requiring-resolve 'musics.mu.eval/call) [a] this)))
  (invoke [this a b]
    (peek ((requiring-resolve 'musics.mu.eval/call) [a b] this)))
  (invoke [this a b c]
    (peek ((requiring-resolve 'musics.mu.eval/call) [a b c] this)))
  (applyTo [this args]
    (peek ((requiring-resolve 'musics.mu.eval/call) (vec args) this))))


(defrecord PcSet [kind items])  ; $[047] classes, $(037) prime form, $<001110> interval vector

(defn pcset? [x] (instance? PcSet x))

(def ^:private pcset-brackets {:classes ["$[" "]"] :prime ["$(" ")"] :vector ["$<" ">"]})

(defn pcset-text
  "A pitch-class set as mu reads it back: its numbers glued together
   with T for 10 and E for 11 ($[047TE]), or apart when one is above 11
   ($<12 12 12 12 12 6>)."
  [{:keys [kind items]}]
  (let [[open close] (pcset-brackets kind)
        glyph (fn [n] (case (long n) 10 "T" 11 "E" (str n)))]
    (str open (if (every? #(<= 0 % 11) items)
                (apply str (map glyph items))
                (str/join " " items))
         close)))

(defrecord Mark [count])  ; | … ||||: a gathering mark, and -|>'s boundary
(def mark (->Mark 1))
(defn mark? [x] (instance? Mark x))
(defrecord Settings [entries])  ; @{ :k v … }: [[:k v] …], a tctx written out

(defn settings? [x] (instance? Settings x))

(defrecord Timed [value time ramp span])  ; 5@4, 3<, 3@1<, 3@1<4:9 inside a @{ }: a value from time (nil: the start) on, ramp :up, :down or nil, span [length target] of a ramp written with its end
(defrecord Curve [points])           ; :steps 3< 5@4: [[time value ramp?] …] in time order, a setting that changes while a voice plays

(defn timed? [x] (instance? Timed x))
(defn curve? [x] (instance? Curve x))

(def ^:private ramp->ip {nil :step, :up :lin-up, :down :lin-down})
(def ^:private ip->ramp {:lin-up :up, :lin-down :down})

(defn curve->entry
  "The tctx entry of a curve: an envelope, each value held from its time to the next, or gliding
   to the next one when it is a ramp."
  [curve]
  (c/envelope-from (map (fn [[t x r]] {:time t :value x :ip (ramp->ip r)}) (:points curve))))

(defn entry->curve
  "The curve an envelope of the tctx is, for T@ and the printout."
  [env]
  (->Curve (mapv (fn [[t [x ip]]] (if-let [r (ip->ramp ip)] [t x r] [t x])) @(:points-atom env))))

(defn entry-of
  "x as the tctx keeps it: a curve as its envelope, anything else as it is."
  [x]
  (if (curve? x) (curve->entry x) x))

(defn flatten-settings
  "The pairs [[:k x] …] of a @{ } with every value that is itself a @{ } written out as keys of the
   voice (or group) named by its key: :bass @{ :steps 5 } is :bass/steps 5, and a group nests with
   dots, :drums @{ :kick @{ :steps 8 } } is :drums.kick/steps 8. path is the voice the pairs belong
   to, nil for the tctx's own (shared) keys, which stay as they are; a key written with a slash
   (:bass/steps) already names its voice. A key that is none of these under a voice becomes
   :voice/key; one with a slash under a voice, :voice.ns/key."
  ([pairs] (flatten-settings nil pairs))
  ([path pairs]
   (vec (mapcat (fn [[k x]]
                  (if (settings? x)
                    (flatten-settings (if path (str path "." (name k)) (name k)) (:entries x))
                    [[(cond (nil? path) k
                            (namespace k) (keyword (str path "." (namespace k)) (name k))
                            :else (keyword path (name k)))
                      x]]))
                pairs))))

(defrecord Later [length])  ; 1/8 later: a start delay in whole notes, taken by a play word like a context or a mark
(defn later? [x] (instance? Later x))

(defn quotation-record?
  "A quotation '( … ) written in mu, as opposed to a Clojure fn standing in for one."
  [x]
  (instance? Quotation x))

(defn quotation?
  "A quotation '( … ), or a Clojure fn standing in for one: it takes the
   top value and leaves its result."
  [x]
  (or (instance? Quotation x) (fn? x)))

(def ^:private leaf-tags #{:Note :Chord :ChordSymbol :Rest :Drum :MultiRest})
(def ^:private literal-tags
  (into leaf-tags #{:DegreeSeq :Sequence :Parallel :Context  :Data :Pattern :Track :repeat :tuplet :shuffle :rotate :choose :alternate}))

(defn literal?
  "Is this parse node a musical literal (a leaf or a composite)?"
  [node]
  (and (vector? node) (contains? literal-tags (first node))))

(defn leaf? [x] (and (map? x) (contains? #{:PITCHED :REST :DRUM :LEAF} (:type x))))

(defn leaf-node? [node] (and (vector? node) (contains? leaf-tags (first node))))

(declare reachable)

(defn- var-map
  "The bindings that hold music as the walker's variables ({name
   {:children :context}}, what \\name splices into a literal), and the
   nodes they need in the repo. A sequence splices its children and
   replays its context, as a text variable does; a bare leaf is itself;
   any other material (a parallel, …) is one reference."
  [bindings]
  (reduce-kv
   (fn [[vm nodes] k x]
     (cond
       (leaf? x)
       [(assoc vm k {:children [x] :context (c/context)}) nodes]
       (instance? Material x)
       (let [n    (get (:repo x) (:id x))
             own  (select-keys (:repo x) (disj (reachable (:repo x) (:id x)) :ROOT))]
         [(assoc vm k (if (= :SEQ (:type n))
                        {:children (:children n) :context (:context n)}
                        {:children [(:id x)] :context (c/context)}))
          (merge nodes own)])
       :else [vm nodes]))
   [{} {}] bindings))

(defn read-literals
  "Walk the literal nodes of one input (text) together against repo and
   auto-ids, with bindings ({name value}, mu's := ) as variables. Returns
   {:values [v …] :ids [id …] :auto-ids …}, one value and the id it was
   read under per node: a leaf map for a bare leaf (its id the one-leaf
   seq parse would wrap it in), a Material for a composite. The auto-ids advance, so a later
   input never reuses an id."
  ([nodes text repo auto-ids] (read-literals nodes text repo auto-ids {}))
  ([nodes text repo auto-ids bindings]
   (if (empty? nodes)
     {:values [] :ids [] :auto-ids auto-ids}
     ;; :base stays the repo without the bound nodes: what a bound name
     ;; brings in is the literal's own, stored with it by R!
     (let [[vm bound] (var-map bindings)
           r    (walker/walk-each nodes text {:repo (merge repo bound) :auto-ids auto-ids :var-map vm})
           tree (:tree r)]
       {:values (mapv (fn [node id]
                        (cond
                          (leaf-node? node) (first (:children (get tree id)))
                          ;; a repeat is read inside a seq of its own;
                          ;; its value is the repeat, held inline there
                          (#{:repeat} (first node))
                          (let [it (first (:children (get tree id)))]
                            (assoc (->Material (:id it) (assoc tree (:id it) it)) :base repo))
                          :else (assoc (->Material id tree) :base repo)))
                      nodes (:ids r))
        :ids      (:ids r)
        :auto-ids (:auto-ids r)}))))

(defrecord Ref [label get set])
;; A place that holds a value, read with @ and written with ! : label is how it is
;; written (bass/onsets), get a fn of nothing, set a fn of the new value.

(defn ref? [x] (instance? Ref x))
(defn ref-get [r] ((:get r)))
(defn ref-set! [r x] ((:set r) x))

(defn node
  "A Material's own node."
  [m]
  (get (:repo m) (:id m)))

(defn- refs
  "The ids a node refers to: keyword children, and those of inline
   children, an iterator's source and its alternative, an override
   mark's context, recursively."
  [n]
  (letfn [(of [x] (cond (keyword? x) [x]
                        (map? x)     (concat (mapcat of (:children x))
                                             (of (:source x))
                                             (of (get-in x [:params :alternative]))
                                             (when (= :override (:key x)) (of (:ref x))))
                        :else        []))]
    (of (dissoc n :id))))

(defn reachable
  "Every id reachable from id in repo, id included."
  [repo id]
  (loop [todo [id] seen #{}]
    (if-let [k (peek todo)]
      (if (seen k)
        (recur (pop todo) seen)
        (recur (into (pop todo) (refs (get repo k))) (conj seen k)))
      seen)))

(defn own-nodes
  "The nodes a Material's literal created or redefined: reachable from
   its id and different from the repo it was read against."
  [m]
  (let [repo (:repo m) base (:base m {})]
    (into {} (for [k (reachable repo (:id m))
                   :let [n (get repo k)]
                   :when (and n (not= k :ROOT) (not (identical? n (get base k))))]
               [k n]))))


(defn read-domain
  "Walk text made only of literals ([c d] {…} ^{…} …) to the domain,
   nothing stored: the walker's {:tree id->node :ids [id …] :auto-ids …},
   one id per literal. Throws when text can't be read or holds anything
   but literals."
  ([text] (read-domain text nil))
  ([text session]
   (let [tree (g/parse text)]
     (when (g/failure? tree)
       (throw (ex-info (str "can't read this:\n" (with-out-str (print tree))) {:failure tree})))
     (when-let [x (first (remove literal? (rest tree)))]
       (throw (ex-info (str "only literals here, not " (pr-str x)) {:node x})))
     (walker/walk-each (rest tree) text session))))
