(ns musics.mu.structure
  "The structure of musics text, found by reading its brackets alone: where
   each [ ] and { } group begins and ends, what it is called, and what looks
   wrong -- a bracket never closed or closed by the wrong kind, a string or
   block comment left open, a movement with fewer parts than the others. It
   reads characters only (strings and comments are skipped, nothing else is
   understood), so it takes milliseconds on a file that takes seconds to
   parse, and it is what musics.mu.grammar uses to parse the large parts of
   a file side by side. No dependency on the parser or the repo."
  (:require [clojure.string :as str]))

(defn- open-kind
  "What the group opening at i is, from the characters before it."
  [^String text ^long i ^Character c]
  (let [prev  (when (pos? i) (.charAt text (dec i)))
        prev2 (when (> i 1) (.charAt text (- i 2)))
        name-char? #(and % (or (Character/isLetterOrDigit (char %)) (= \_ %)))]
    (if (= c \[)
      (cond (= prev \') :data
            (and (= prev \S) (not (name-char? prev2))) :degree
            (and (= prev \X) (not (name-char? prev2))) :track
            (and prev (Character/isDigit (char prev))
                 (re-find #"(?:^|[^0-9])[0-9]+:[0-9]+$" (subs text (max 0 (- i 12)) i))) :op
            :else :seq)
      (cond (= prev \^) :context
            (= prev \@) :settings
            (and (= prev \X) (not (name-char? prev2))) :pattern
            :else :par))))

(def ^:private id-re
  #"(?:\s|//[^\n]*(?:\n|$)|/\*[\s\S]*?\*/)*([A-Za-z][A-Za-z0-9_]*):(?=\s|[\]}])")

(defn- group-id
  "The name written right after an opening bracket (`[ KyrieS: …`), or nil."
  [^String text ^long start]
  (let [m (.matcher id-re text)]
    (.region m (inc start) (min (.length text) (+ start 400)))
    (.useTransparentBounds m true)
    (when (.lookingAt m) (.group m 1))))

(defn- line-starts ^ints [^String text]
  (let [n (.length text)]
    (int-array (cons 0 (for [i (range n) :when (= \newline (.charAt text i))] (inc i))))))

(defn position
  "[line column] (both from 1) of index i, for the line-starts of a text."
  [^ints starts ^long i]
  (let [k (java.util.Arrays/binarySearch starts (int i))
        line (if (neg? k) (- (- k) 2) k)]
    [(inc line) (inc (- i (aget starts line)))]))

(defn- scan-groups
  "{:groups top-level groups, :problems [{:kind :index :message}]} -- each
   group {:kind :start :end :open :id :children}, end one past its close."
  [^String text]
  (let [n (.length text)]
    (loop [i 0, stack (), roots [], problems []]
      (if (>= i n)
        {:groups roots
         :problems (into problems
                         (map (fn [g] {:kind :unclosed :index (:start g)
                                       :message (str "this " (:open g) " is never closed")}))
                         stack)}
        (let [c (.charAt text i)]
          (cond
            (= c \")
            (let [j (.indexOf text "\"" (inc i))]
              (if (neg? j)
                {:groups roots
                 :problems (into (conj problems {:kind :unclosed-string :index i
                                                 :message "this string is never closed"})
                                 (map (fn [g] {:kind :unclosed :index (:start g)
                                               :message (str "this " (:open g) " is never closed")}))
                                 stack)}
                (recur (inc j) stack roots problems)))

            (and (= c \/) (< (inc i) n) (= \/ (.charAt text (inc i))))
            (let [j (.indexOf text "\n" i)] (recur (if (neg? j) n j) stack roots problems))

            (and (= c \/) (< (inc i) n) (= \* (.charAt text (inc i))))
            (let [j (.indexOf text "*/" (+ i 2))]
              (if (neg? j)
                (recur n stack roots (conj problems {:kind :unclosed-comment :index i
                                                     :message "this /* comment is never closed"}))
                (recur (+ j 2) stack roots problems)))

            (or (= c \[) (= c \{))
            (recur (inc i)
                   (conj stack {:kind (open-kind text i c) :start i :open c :id (group-id text i) :children []})
                   roots problems)

            (or (= c \]) (= c \}))
            (if (empty? stack)
              (recur (inc i) stack roots
                     (conj problems {:kind :unmatched :index i :message (str "this " c " closes nothing")}))
              (let [g (peek stack), rest-stack (pop stack)
                    want (if (= (:open g) \[) \] \})
                    g' (-> g (assoc :end (inc i)) (dissoc :open))
                    problems' (if (= c want)
                                problems
                                (conj problems {:kind :mismatch :index i
                                                :message (str "this " c " closes the " (:open g) " opened at [line], but needs a " want)
                                                :opened (:start g)}))]
                (if (empty? rest-stack)
                  (recur (inc i) rest-stack (conj roots g') problems')
                  (recur (inc i)
                         (conj (pop rest-stack) (update (peek rest-stack) :children conj g'))
                         roots problems'))))

            :else (recur (inc i) stack roots problems)))))))

(defn- seq-parts [g] (filter #(= :seq (:kind %)) (:children g)))

(defn- part-count-problems
  "Where three or more parallels sit side by side and one has another number
   of parts than most, say so: a movement with six parts among fours."
  [g owner]
  (let [owner' (or (:id g) owner)
        pars (filter #(= :par (:kind %)) (:children g))
        counts (frequencies (map (comp count seq-parts) pars))
        [mode k] (first (sort-by (comp - val) counts))
        unique-mode? (and mode (= 1 (count (filter #(= k (val %)) counts))))
        own (when (and (>= (count pars) 3) unique-mode? (>= k 2))
              (for [p pars :let [c (count (seq-parts p))] :when (not= c mode)]
                {:kind :part-count :index (:start p) :severity :warning
                 :message (str "'" (or (:id p) owner' "this group") "' has " c " parts, most of its neighbours have " mode)}))]
    (concat own (mapcat #(part-count-problems % owner') (:children g)))))

(defn scan
  "The structure of text: {:length :lines :groups :problems}. A problem is
   {:kind :index :line :column :message :severity} (:error for brackets and
   strings, :warning for what only looks odd), in the order the reading met
   them: after a wrong bracket the later ones may only follow from it. :balanced? says whether the
   groups can be trusted, i.e. no :error was found."
  [^String text]
  (let [{:keys [groups problems]} (scan-groups text)
        starts (line-starts text)
        at (fn [i] (position starts i))
        explain (fn [p]
                  (let [[l c] (at (:index p))
                        msg (cond-> (:message p)
                              (:opened p) (str/replace "[line]" (str "line " (first (at (:opened p))))))]
                    (assoc p :line l :column c :message msg
                           :severity (or (:severity p) :error))))
        all (->> (concat problems (when (empty? problems) (mapcat #(part-count-problems % nil) groups)))
                 (map explain))]
    {:length (.length text) :lines (alength starts) :groups groups :problems (vec all)
     :balanced? (empty? (filter #(= :error (:severity %)) all))
     :line-starts starts}))

(defn- size [g] (- (:end g) (:start g)))

(defn carve
  "The groups worth parsing on their own thread: every [ ] group of at least
   min-size characters that holds no other group of that size (those are
   carved instead), found by going down through [ ] and { } groups. A group
   that follows a command word (transpose, repeat, …) is carved too: musics.mu.grammar
   checks what it stands for before using it."
  [{:keys [groups]} min-size]
  (letfn [(big-inside? [g] (some #(or (>= (size %) min-size) (big-inside? %)) (:children g)))
          (walk [g]
            (cond (not (#{:seq :par} (:kind g))) []
                  (< (size g) min-size) []
                  (and (= :seq (:kind g)) (not (big-inside? g))) [g]
                  :else (mapcat walk (:children g))))]
    (vec (mapcat walk groups))))

;; -- the report ---------------------------------------------------------------

(defn- shown-kids [g] (filter #(#{:seq :par} (:kind %)) (:children g)))

(defn- brackets [g] (if (= :par (:kind g)) ["{" "}"] ["[" "]"]))

(def ^:private ^:dynamic *starts* nil)

(defn- datum
  "What a group is called, where it is and how big: KyrieS 6-58, 1,290
   (its lines, then its characters)."
  [g]
  (let [[l1] (position *starts* (:start g))
        [l2] (position *starts* (dec (:end g)))]
    (str (when (:id g) (str (:id g) " ")) (if (= l1 l2) l1 (str l1 "-" l2)) ", " (format "%,d" (size g)))))

(defn- outline-lines
  "A group drawn as its brackets with its data inside: on one line when
   nothing nested is shown, else its own name opening, each nested group
   on a line of its own, then the closing bracket."
  [g depth max-depth]
  (let [[open close] (brackets g)
        kids (when (< depth max-depth) (shown-kids g))
        pad (apply str (repeat (* 2 depth) " "))]
    (cond
      (empty? kids) [(str pad open (datum g) close)]
      (every? #(empty? (when (< (inc depth) max-depth) (shown-kids %))) kids)
      [(str pad open (datum g) " " (str/join " " (map #(str (first (brackets %)) (datum %) (second (brackets %))) kids)) close)]
      :else (concat [(str pad open (datum g))]
                    (mapcat #(outline-lines % (inc depth) max-depth) kids)
                    [(str pad close)]))))

(defn report
  "The structure and the problems of text, as lines to print: the groups
   drawn as their brackets with name and size inside, down to max-depth
   levels (3 by default), a run of more than 40 at the top cut short."
  ([text] (report text 3))
  ([text max-depth]
   (let [{:keys [length lines groups problems line-starts]} (scan text)
         starts line-starts
         shown (take 40 groups)]
     (concat
      [(format "%,d characters, %,d lines" length lines)]
      (if (empty? problems)
        ["no problems found"]
        (cons (str (count problems) (if (= 1 (count problems)) " problem:" " problems:"))
              (for [{:keys [line column message severity]} problems]
                (str "  line " line ", column " column ": " message
                     (when (= :warning severity) "  (a warning)")))))
      ["structure (name, lines, characters):"]
      (binding [*starts* starts] (doall (mapcat #(outline-lines % 0 max-depth) shown)))
      (when (> (count groups) 40) [(str "  … and " (- (count groups) 40) " more at the top")])))))
