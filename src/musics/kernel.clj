(ns musics.kernel
  "mu's kernel words as Clojure functions: numbers and comparison, the
   repo, namespaces, help, files and the defaults -- registered into mu's
   kernel namespace by musics.mu.library. The words of the stack itself
   (dup, swap, pick, …), of quotations (call, if, each, …), binding (:=)
   and printing the stack stay stack words in musics.mu.kernel."
  (:refer-clojure :exclude [min max mod abs int float load])
  (:require [clojure.core :as core]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [musics.common.music-elements :as el]
            [musics.domain.resolve :as r]
            [musics.input.abc-import :as abc]
            [musics.input.guido-import :as guido]
            [musics.input.lilypond-import :as ly]
            [musics.lilypond :as lilypond]
            [musics.midi.file :as midi-file]
            [musics.mu.eval :as e]
            [musics.mu.about :as about]
            [musics.mu.structure :as structure]
            [musics.mu.live :as live]
            [musics.mu.material :as mt]
            [musics.mu.print :as p]
            [musics.mu.suggest :as suggest]
            [musics.mu.value :as v]
            [musics.repo :as repo]))

(defn- fail [& parts] (throw (ex-info (str/join " " parts) {})))

;; -- numbers ------------------------------------------------------------
;; Arithmetic is + - * / (musics.arith); comparison and flags are
;; musics.compare.

(defn- numbers [& xs]
  (when-not (every? number? xs)
    (fail (if (next xs) "needs two numbers, got" "needs a number, got") (str/join " and " (map p/show xs)))))

(defn mod      "The remainder of a divided by b" [a b] (numbers a b) (core/mod a b))
(defn- extreme
  "f over the numbers of a stream, at least one."
  [word f xs]
  (let [ns (mt/numbers-of word xs)]
    (when (empty? ns) (fail "needs at least one number"))
    (core/apply f ns)))

(defn min
  "The smaller of two numbers, or the smallest of a stream's: 3 5 min, '[3 5 1] min"
  {:mu {:optional {:b number?}}}
  ([xs] (extreme "min" core/min xs))
  ([a b] (numbers a b) (core/min a b)))

(defn max
  "The larger of two numbers, or the largest of a stream's: 3 5 max, '[3 5 1] max"
  {:mu {:optional {:b number?}}}
  ([xs] (extreme "max" core/max xs))
  ([a b] (numbers a b) (core/max a b)))
(defn negate   "The number negated" [a] (numbers a) (- a))
(defn abs      "The number without its sign" [a] (numbers a) (core/abs a))
(defn round    "Rounded to the nearest whole number" [a] (numbers a) (long (Math/round (double a))))
(defn int      "Cut to a whole number, toward zero: 7/2 int gives 3" [a] (numbers a) (long a))
(defn float    "As a decimal number: 1/4 float gives 0.25" [a] (numbers a) (double a))
(defn rational "As an exact ratio: 0.1 rational gives 1/10" [a] (numbers a) (rationalize a))

;; -- the repo -------------------------------------------------------------

(defn- store-as [word refuse? value id]
  (cond
    (v/settings? value)
    (do (when-not (= id :tctx)
          (fail word ": an @{ … } is the session's tctx -- store it as :tctx"))
        (live/set-tctx! value)
        :tctx)
    (= id :tctx) (fail word ": :tctx holds the session's tctx -- write it @{ :key value … } and store that")
    :else (mt/store! value id word refuse?)))

(defn store
  "Store, silently, under the id on top if given; leaves the id it
   stored under. Refused when it would redefine an id that other stored
   parts use (R!! does that)"
  {:mu {:names ["R!"] :optional {:id keyword?}}}
  ([value] (store value nil))
  ([value id] (store-as "R!" true value id)))

(defn overwrite
  "Store as R! does, but redefine an id other stored parts use, saying which
   they are: [a: c d] R! [b: :a e] R! [a: e f] R!! changes b too"
  {:mu {:names ["R!!"] :optional {:id keyword?}}}
  ([value] (overwrite value nil))
  ([value id] (store-as "R!!" false value id)))

(defn fetch
  "What the repo holds under :id"
  {:mu {:names ["R@"]}}
  [id]
  (when-not (keyword? id) (fail "needs a name, like :motif, got" (p/show id)))
  (if (= id :tctx) (live/tctx->settings) (mt/fetch id)))

(defn- stored-id
  "The id x names -- a name, or material fetched with R@ -- if something
   is stored under it."
  [x]
  (let [id (cond (keyword? x) x (v/material? x) (:id x))]
    (when-not (and id (repo/current id))
      (fail "needs the name of something stored, like :motif, got" (p/show x)))
    id))

(defn ids!    "Every stored id" [] (prn (repo/ids)))
(defn usages! "The ids whose content uses it directly" [id] (prn (repo/usages (stored-id id))))
(defn forget!
  "Take a stored name out of the repo, and out of :ROOT: :motif forget.
   Refused while something stored uses it; what plays keeps playing"
  {:mu {:names ["R_"]}}
  [id]
  (repo/forget! (stored-id id)))

(defn rename!
  "Give a stored name another, everywhere it is used: :motif :theme
   rename. Refused when the new name is stored already or is no name"
  [old new]
  (when-not (keyword? new) (fail "needs the new name on top, like :theme, got" (p/show new)))
  (repo/rename! (stored-id old) new))

(defn ctx!
  "A part's context chain: each ancestor's own settings, nearest first; a
   seq not stored: its own settings, where they begin"
  [x]
  (r/ctx (if (and (v/material? x) (not (repo/current (:id x)))) (v/node x) (stored-id x))))

;; -- the defaults -----------------------------------------------------------

(defn- context-text
  "vals ({key value}, keys as a context holds them) as a ^{ } literal,
   those keep? accepts."
  [vals keep?]
  (let [fmt (fn [k x]
              (cond
                (instance? musics.common.music_elements.Key x) (str "!K:" (el/key->str x))
                (instance? musics.common.music_elements.Meter x) (str "!M:" (el/meter->str x))
                (number? x) (str "!" k ":" (if (ratio? x) x (pr-str x)))
                (keyword? x) (str "!" k ":" (name x))
                :else nil))]
    (str "^{ " (str/join " " (keep (fn [[k x]] (when (keep? k) (fmt k x))) (sort-by key vals))) " }")))

(defn defaults-text
  "The current defaults (:ROOT's played keys) as a ^{ } literal."
  []
  (context-text (some-> (repo/current :ROOT) :context :envelopes-atom deref)
                (set (map name r/played-keys))))

(defn defaults
  "The context every part starts from (:ROOT's), as a ^{ }"
  []
  (mt/read-text (defaults-text)))

;; -- namespaces, help, files --------------------------------------------------

(defn- name-of
  "A name given in quotes (\"tool\") or quoted ('tool, '[R])."
  [x]
  (cond (string? x) x
        (symbol? x) (str x)
        :else (fail "needs a name, \"tool\" or 'tool, got" (p/show x))))

(defn use!
  "Make namespace ns's words usable without ns/: \"pitch\" use, or 'pitch use"
  [ns]
  (let [n (name-of ns)] (swap! e/state update :use #(vec (distinct (conj % n))))))

(defn- clj-ns
  "The Clojure namespace a .clj file declares, from its (ns …) form."
  [path]
  (let [form (with-open [r (java.io.PushbackReader. (io/reader path))]
               (binding [*read-eval* false] (read r)))]
    (if (and (seq? form) (= 'ns (first form)) (symbol? (second form)))
      (second form)
      (fail "not a Clojure namespace (no ns form first):" path))))

(defn- short-name?
  "A name for a namespace's words: letters, digits, _ and -, in one or several parts joined by
   dots: p, pattern, r.p."
  [x]
  (and (or (string? x) (symbol? x))
       (re-matches #"[a-zA-Z][a-zA-Z0-9_\-]*(?:\.[a-zA-Z][a-zA-Z0-9_\-]*)*" (str x))))

(defn- alias-arity
  "How many arguments require and reqalgo take from stack: 2 when the top is an alias after a name
   (\"numeric.rng\" 'r, or 'numeric.rng 'r.n), else 1. A name of several parts alone is the namespace
   (the stack below it is not a name), not an alias."
  [stack]
  (if (and (>= (count stack) 2)
           (short-name? (peek stack))
           (or (not (str/includes? (str (peek stack)) "."))
               (let [below (peek (pop stack))] (or (string? below) (symbol? below)))))
    2 1))

(defn- alias-conflict
  "Why alias cannot name the words of namespace sym -- it names mu's own or
   another required namespace -- or nil."
  [sym alias]
  (let [st @e/state owner (get-in st [:required alias])]
    (when (and (contains? (:ns st) alias) (core/not= owner sym))
      (str "'" alias " is a namespace already " (if owner (str "(" owner ")") "of mu's own")
           " -- give a short alias: \"" sym "\" 'x require"))))

(defn require!
  "Load a Clojure namespace now, its public functions mu's words under
   its last name or a short alias: \"musics.algo.numeric.random\" require gives
   random/uniform, \"musics.algo.numeric.random\" 'r require r/uniform; a .clj
   file too (\"my/words.clj\" require). Requiring again reloads it, a
   file afresh. A name may be quoted instead of in a string: 'numeric.rng."
  {:mu {:optional {:alias short-name?} :arity alias-arity}}
  ([ns] (require! ns nil))
  ([ns alias]
   (let [n      (name-of ns)
         file?  (str/ends-with? n ".clj")
         _      (when (and file? (core/not (.exists (java.io.File. ^String n)))) (fail "no such file:" n))
         sym    (if file? (clj-ns n) (symbol n))
         alias  (str (or alias (last (str/split (str sym) #"\."))))]
     (when-let [why (alias-conflict sym alias)] (fail why))
     ;; a file's namespace is loaded afresh, so a function taken out of it goes
     (try (if file? (do (remove-ns sym) (load-file n)) (core/require sym :reload))
          (catch java.io.FileNotFoundException _ (fail "no namespace" (str sym) "on the classpath")))
     (swap! e/state #(-> % (update :ns dissoc alias) (assoc-in [:required alias] sym) (assoc-in [:sources alias] n)))
     ((requiring-resolve 'musics.mu.library/register!) sym alias)
     (println (str sym) "as" (str alias "/") (str "(" (count (get-in @e/state [:ns alias])) " words)")))))

(defn reqalgo!
  "Load a namespace of musics.algo, named without that start:
   \"numeric.rng\" reqalgo is \"musics.algo.numeric.rng\" require, and
   'numeric.rng 'r reqalgo gives it the alias r"
  {:mu {:optional {:alias short-name?} :arity alias-arity}}
  ([ns] (reqalgo! ns nil))
  ([ns alias] (require! (str "musics.algo." (name-of ns)) alias)))

(defn in!
  "Put new definitions into namespace ns"
  [ns]
  (swap! e/state assoc :in (name-of ns)))

(defn cls!
  "Clear the screen; the stack stays"
  []
  (@e/clear-screen))

(defn words!
  "List the words in use, then the other namespaces"
  []
  (doseq [ns (:use @e/state)
          :let [ws (sort (keys (get-in @e/state [:ns ns])))]
          :when (seq ws)]
    (println (str ns ":") (str/join " " ws)))
  (let [others (for [[ns m] (sort-by key (:ns @e/state)) :when (core/not (some #{ns} (:use @e/state)))]
                 (str ns "/ (" (count m) ")"))]
    (when (seq others)
      (println "also, qualified (pitch/lorenz) or after \"pitch\" use:" (str/join " " others)))))

(defn- algo-names
  "The names reqalgo takes, one for each namespace under musics/algo on the
   classpath (a directory or a jar), sorted: rhythmic.pattern, bridge, …"
  []
  (let [root "musics/algo/"
        urls (enumeration-seq (.getResources (.getContextClassLoader (Thread/currentThread)) "musics/algo"))
        paths (mapcat (fn [^java.net.URL u]
                        (case (.getProtocol u)
                          "file" (let [dir (io/file u)]
                                   (for [^java.io.File f (file-seq dir) :when (str/ends-with? (.getName f) ".clj")]
                                     (str/replace (str (.relativize (.toPath dir) (.toPath f))) java.io.File/separator "/")))
                          "jar"  (let [jar (.getJarFile ^java.net.JarURLConnection (.openConnection u))]
                                   (for [en (enumeration-seq (.entries jar))
                                         :let [n (.getName ^java.util.jar.JarEntry en)]
                                         :when (and (str/starts-with? n root) (str/ends-with? n ".clj"))]
                                     (subs n (count root))))
                          nil))
                      urls)]
    (->> paths
         (map #(-> % (str/replace #"\.clj$" "") (str/replace "/" ".") (str/replace "_" "-")))
         (remove #(str/ends-with? % "-test"))   ; the tests share the classpath under lein
         distinct sort)))

(def ^:private algo-modes #{"flat" "tree" "list" "categories"})

(defn- algo-mode? [x] (and (or (string? x) (symbol? x)) (contains? algo-modes (str x))))

(defn- algos-arity
  "How many arguments algos takes from the stack: a branch below a mode (2),
   a name alone, a mode or a branch (1), or nothing (0)."
  [stack]
  (let [name? #(or (string? %) (symbol? %))
        top   (peek stack)
        below (when (> (count stack) 1) (peek (pop stack)))]
    (cond (and (name? top) (algo-mode? top) (name? below) (core/not (algo-mode? below))) 2
          (name? top) 1
          :else 0)))

(defn- on-branch?
  "Is algorithm name n (rhythmic.pattern) on the branch, a group or namespace
   name or several joined by dots (rhythmic, pattern, numeric.chaos)?"
  [branch n]
  (str/includes? (str "." n ".") (str "." branch ".")))

(defn algos!
  "List the algorithms, the namespaces reqalgo takes, as the mode says: tree
   (the default) groups them by prefix, two spaces a level, each with its
   functions after it; flat writes the full names one to a line; list puts each
   function on a line of its own; categories leaves the functions out (and loads
   nothing -- the others load a namespace not loaded yet to read its
   functions). A branch, the name of a group or a namespace, shows only what is
   under it: algos, 'flat algos, 'jeppesen algos, 'counterpoint 'list algos"
  {:mu {:optional {:mode algo-mode?} :arity algos-arity}}
  ([] (algos! "tree"))
  ([x] (if (algo-mode? x) (algos! nil x) (algos! x "tree")))
  ([branch mode]
   (let [mode    (str mode)
         names   (cond->> (algo-names) branch (filter #(on-branch? (str branch) %)))
         aliases (into {} (map (fn [[a s]] [s a])) (:required @e/state))
         shown   (volatile! #{})
         indent  (fn [n] (apply str (repeat (* 2 n) " ")))]
     (when (empty? names)
       (fail "no group or namespace of algorithms called" (str branch) "-- 'categories algos lists them"))
     (doseq [n names
             :let [parts (str/split n #"\.")
                   depth (if (= mode "flat") 0 (dec (count parts)))
                   label (if (= mode "flat") n (last parts))
                   sym   (symbol (str "musics.algo." n))
                   fns   (when (not= mode "categories")
                           (try (core/require sym)
                                (->> (ns-publics sym) (filter (fn [[_ v]] (and (fn? @v) (core/not (:macro (meta v)))))) (map key) sort)
                                (catch Throwable _ ::fails)))
                   as    (when-let [a (aliases sym)] (str " (as " a "/)"))]]
       (when (not= mode "flat")
         (doseq [i (range depth)
                 :let [group (take (inc i) parts)]
                 :when (core/not (@shown group))]
           (vswap! shown conj group)
           (println (str (indent i) (last group)))))
       (vswap! shown conj parts)
       (cond (= mode "categories") (println (str (indent depth) label as))
             (= fns ::fails)  (println (str (indent depth) label as ": does not load"))
             (= mode "list")  (do (println (str (indent depth) label as ":"))
                                  (doseq [f fns] (println (str (indent (inc depth)) f))))
             :else            (println (str (indent depth) label as ":") (str/join " " fns)))))
   (println "the full name makes a namespace's functions words: \"rhythmic.pattern\" reqalgo")))

(defn see!
  "Show a word: its stack effect and what it does -- see dup, or
   \"dup\" see, 'dup see, '[R] see"
  [word]
  (let [n (name-of word) entry (e/lookup @e/state n)]
    (println (cond (nil? entry) (str "unknown word: " n " -- " (suggest/hint @e/state n))
                   (:source entry) (:source entry)
                   :else (let [[_ eff what] (re-matches #"(?s)(\(.*?\))\s\s(.*)" (str (:effect entry)))]
                           (if eff
                             (str n " " eff "\n  " what)
                             (str n " " (:effect entry))))))))

(def ^:private guide
  ["mu: music is written as text and goes on the stack; words change it, join it and play it."
   ""
   "  [c d e f]            a seq, now on the stack (a note alone is a value too)"
   "  7 +   2 *   [R]      up a fifth, twice as long, backwards: a word takes what lies under it"
   "  ->   -|>   +>  +|>   play now, at the next boundary; + joins what plays;  stop  pause"
   "  [bass: c2 g] ~ ->  a named seq is a voice of that name;  :bass stop,  :bass <- is what it plays"
   "  dup drop swap over   the stack is Forth's;  .s shows it,  clear empties it"
   "  see  words  help     \"dup\" see explains a word, words lists them, \"chord\" help searches"
   "  Tab                  completes words, ids, instruments and keys;  bye leaves (Ctrl+D too)"
   ""
   "  more: doc/md/mu-tutorial.md walks through it, doc/md/mu-repl.md has every word"])

(defn- matches
  "[where word effect] for each word whose name or description mentions text."
  [text]
  (let [t (str/lower-case text) st @e/state]
    (sort-by (fn [[_ w _]] (if (str/includes? (str/lower-case w) t) 0 1))
             (for [[ns ws] (sort-by key (:ns st)) [w entry] (sort-by key ws)
                   :let [eff (str (:effect entry))]
                   :when (or (str/includes? (str/lower-case w) t) (str/includes? (str/lower-case eff) t))]
               [(if (some #{ns} (:use st)) w (str ns "/" w)) w eff]))))

(defn about!
  "What a name is -- a word, a setting, a mark, an instrument, a drum, a
   scale, a rule of the grammar -- and where it can appear: about tempo,
   'tempo about, \"violin\" about"
  {:mu {:optional {:topic #(or (string? %) (symbol? %))}}}
  ([] (println (about/report @e/state "")))
  ([topic] (println (about/report @e/state (str topic)))))

(defn marks!
  "The marks that set a musical parameter, by value: marks tempo"
  [topic]
  (when-not (or (symbol? topic) (string? topic))
    (fail "takes a parameter's name, marks tempo -- got" (p/show topic)))
  (println (about/marks-text (str topic))))

(defn help!
  "mu in a few lines; with a word, as see explains it; with other text,
   the words that mention it: help, help dup, \"chord\" help, \"transpose\" help"
  {:mu {:optional {:topic #(or (string? %) (symbol? %))}}}
  ([] (run! println guide))
  ([topic]
   (let [n (name-of topic)]
     (if (try (e/lookup @e/state n) (catch clojure.lang.ExceptionInfo _ :ambiguous))
       (see! topic)
       (let [hits (matches n)]
         (if (empty? hits)
           (println (str "nothing mentions \"" n "\" -- " (suggest/hint @e/state n)))
           (do (doseq [[shown _ eff] (take 20 hits)]
                 (println (str shown "  " (first (str/split eff #"\s\s" 2)))))
               (when (> (count hits) 20) (println (str "… and " (- (count hits) 20) " more -- a longer text narrows it"))))))))))

(defn- file-text
  "The musics text of the file at path: a .mus file as it is, LilyPond
   (.ly), ABC (.abc) and GUIDO (.gmn, .guido) converted."
  [^String path]
  (let [ext (some-> (re-find #"\.([^./]+)$" path) second str/lower-case)
        src (slurp path)]
    (case ext
      "ly"              (ly/ly-text->mus-text src (or (.getParent (java.io.File. path)) "."))
      "abc"             (abc/abc-text->mus-text src)
      ("gmn" "guido")   (guido/guido-text->mus-text src)
      src)))

(defn load
  "Read a file into the repo: musics text (.mus), or LilyPond (.ly), ABC
   (.abc) or GUIDO (.gmn) converted to it. Prints what it stored and leaves
   the id of the last part written, the top-level one of a piece that
   puts its parts together at the end: \"piece.mus\" load :piece R@ …"
  [file]
  (let [path (name-of file)]
    (when-not (.exists (java.io.File. ^String path)) (fail "no such file:" path))
    ;; resolved, since musics.mu.store loads this ns
    (if-let [{:keys [ids]} (with-bindings {(requiring-resolve 'musics.mu.eval/*origin*) path}
                             ((requiring-resolve 'musics.mu.store/read!) (file-text path)))]
      (do (println "stored" (str/join " " (map pr-str ids)))
          (if (seq ids) (last ids) :mu/nothing))
      (fail "reading the file failed, see the error above:" path))))

(defn structure!
  "Print the structure of a file's musics text, or of text given as it is, and what looks wrong in it --
   a bracket never closed, a movement with other parts than its neighbours --
   without parsing it: \"piece.mus\" structure"
  [file]
  (let [path (name-of file)
        text (if (.exists (java.io.File. ^String path)) (file-text path) path)]
    (run! println (structure/report text))))

(defn save-session!
  "Save the session to a file: what is stored, mu's words and bindings
   (not the stack): \"piece.edn\" save-session"
  [file]
  ((requiring-resolve 'musics.persist/persist-session) (name-of file)))

(defn restore-session!
  "Restore a session saved with save-session: what is stored and mu's
   words and bindings are replaced by the file's; the stack stays"
  [file]
  (let [path (name-of file)]
    (when-not (.exists (java.io.File. ^String path)) (fail "no such file:" path))
    ((requiring-resolve 'musics.persist/restore-session) path)))

(defn render!
  "Write what playing the music would sound as to a MIDI file, no clock
   involved: x \"x.mid\" render; an endless one needs the seconds to
   write, x \"x.mid\" 60 render"
  {:mu {:optional {:seconds number?}}}
  ([x file] (render! x file nil))
  ([x file seconds]
   (let [path (name-of file)]
     (mt/sounding! "render" x)
     (when (and (nil? seconds) (or (mt/endless? x) (mt/loop? x)))
       (fail "the music is endless -- give the seconds to write: x \"x.mid\" 60 render"))
     (midi-file/write-events (take-while #(< (:t %) (or seconds 3600)) (mt/events x)) ; an hour at most
                             path :seed 0)
     (println "written" path))))

(defn tolilypond!
  "Write what playing the music would sound as to a LilyPond file, a staff
   for each voice, without playing it: x \"x.ly\" tolilypond; an endless one
   needs the seconds to write, x \"x.ly\" 60 tolilypond"
  {:mu {:optional {:seconds number?}}}
  ([x file] (tolilypond! x file nil))
  ([x file seconds]
   (let [path (name-of file)]
     (mt/sounding! "tolilypond" x)
     (when (and (nil? seconds) (or (mt/endless? x) (mt/loop? x)))
       (fail "the music is endless -- give the seconds to write: x \"x.ly\" 60 tolilypond"))
     ;; the whole piece: a score has no hour to stop at, as a sound file has
     (let [{:keys [text warnings]} (lilypond/->ly (cond->> (mt/events x :written? true)
                                                    seconds (take-while #(< (:t %) seconds))))]
       (spit path text)
       (doseq [w warnings] (println "tolilypond:" w))
       (println "written" path)))))
