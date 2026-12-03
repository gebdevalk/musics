(ns ^:repl musics.pattern-literal-test
  "X{ … } a drum pattern and X[ … ] a track, written as text: read, shown, stored, played."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [musics.input.reader.builder :as builder]
            [musics.mu :as mu]
            [musics.mu.complete :as complete]
            [musics.mu.store :as store]
            [clojure.java.io :as io]
            [musics.mu.eval :as e]
            [musics.repo :as repo]
            [musics.events :as ev]
            [musics.test-support :refer [with-fresh-registries]]))

(defn- fresh [t]
  (let [saved @e/state]
    (try
      (with-fresh-registries
        (reset! e/state (assoc (e/fresh-state) :ns (:ns saved)))
        (repo/commit-node! :ROOT (get (:repo (builder/empty-session)) :ROOT))
        (t))
      (finally (reset! e/state saved)))))

(use-fixtures :each fresh)

(defn- run [& lines]
  (let [more (atom lines)]
    (with-out-str (mu/run-loop (fn [_] (let [l (first @more)] (swap! more rest) l))))))

(defn- shown
  "What .s shows of the one value text leaves."
  [text]
  (-> (run (str "clear " text " .s")) (str/replace #"^0> " "") (str/replace #"\n----\nok\n$" "")))

(defn- hits [id n]
  (->> (ev/events (repo/registry) id) (filter #(= :drum (:kind %))) (take n)
       (map (juxt :onset (comp first :pitches))) vec))

(deftest a-pattern-is-written-and-shown-as-it-reads
  (is (= "X{ 4/4 db1 x...x...x...x... sna ....x.......x... }"
         (shown "X{ 4/4 kick x...x...x...x... snare ....x.......x... }")))
  (testing "no meter: none shown, 4/4 is what it is"
    (is (= "X{ db1 x...x...x...x... }" (shown "X{ kick x...x...x...x... }"))))
  (testing "a name"
    (is (= "X{ beat: db1 x...x...x...x... }" (shown "X{ beat: kick x...x...x...x... }"))))
  (testing "what is shown reads back as itself"
    (doseq [text ["X{ 4/4 db1 x...x...x...x... sna ....x.......x... }"
                  "X{ 3/4 hhc x.x.x.x.x.x. }"
                  "X{ 4/4 db1 x...x...x...x...|x...x...x...x... }"]]
      (is (= text (shown text))))))

(deftest the-measures-are-optional
  (is (= "X{ 4/4 3 }" (shown "X{ 4/4 3 }")) "an empty one has the measures it was given")
  (is (= "X{ 1 }" (shown "X{ }")) "or one")
  (testing "a track of a measure goes round the measures written"
    (is (= "X{ db1 x...x...x...x...|x...x...x...x...|x...x...x...x... }" (shown "X{ 3 kick x...x...x...x... }")))))

(deftest a-drum-is-a-name-a-short-name-or-a-key
  (let [one "X{ db1 x...x...x...x... }"]
    (is (= one (shown "X{ db1 x...x...x...x... }")))
    (is (= one (shown "X{ 36 x...x...x...x... }")))
    (is (= one (shown "X{ Bass x...x...x...x... }")) "the start of a name")))

(deftest the-tracks-must-be-as-long
  (is (str/includes? (run "X{ kick x... snare x.x }") "not all as long: db1 4, sna 3"))
  (is (str/includes? (run "X{ kick x..x.x }") "not a whole number of measures of 4/4"))
  (testing "a meter makes it whole"
    (is (= "X{ 3/4 db1 x...x...x... }" (shown "X{ 3/4 kick x...x...x... }")))))

(deftest what-is-no-pattern-is-refused
  (is (str/includes? (run "X{ cowbellz x... }") "no drum"))
  (is (str/includes? (run "X{ 3/4 kick x... snare x... }") "not a whole number")  "4 cells of 3/4 is not whole")
  (is (str/includes? (run "X{ 2 kick x..x.x. }") "does not fit")))

(deftest a-track-is-a-part-of-its-own
  (is (= "X[ db1 x...x...x...x... ]" (shown "X[ kick x...x...x...x... ]")))
  (is (= "X[ kicks: db1 x... ]" (shown "X[ kicks: kick x... ]")))
  (testing "stored, and used by its id in a pattern"
    (run "X[ kicks: kick x...x...x...x... ] :kicks R!")
    (is (= "X{ pat: :kicks sna ....x.......x... }" (shown "X{ pat: :kicks snare ....x.......x... }")))))

(deftest a-pattern-is-stored-and-plays
  (run "X{ beat: kick x...x...x...x... } R!")
  (is (= [[0 36] [1/4 36] [1/2 36] [3/4 36]] (hits :beat 99)))
  (testing "a track by itself plays as a pattern of one"
    (run "X[ kicks: kick x.......x....... ] R!")
    (is (= [[0 36] [1/2 36]] (hits :kicks 99))))
  (testing "a pattern with a stored track in it"
    (run "X{ both: :kicks snare ....x.......x... } R!")
    (is (= [[0 36] [1/4 38] [1/2 36] [3/4 38]] (sort-by (juxt first second) (hits :both 99)))))
  (testing "a repeat round it"
    (run "X{ kick x...x...x...x... } 2 times :twice R!")
    (is (= 8 (count (hits :twice 99))))))

(deftest patterns-and-tracks-get-auto-ids-with-their-own-prefixes
  (testing "a pattern pat1, pat2 …, a track tr1, tr2 …, counted apart from seqs and parallels"
    (run "X{ kick x...x...x...x... } R!" "X{ snare ....x.......x... } R!" "X[ kick x... ] R!" "X[ snare x... ] R!"
         "[c d] R!" "{ [c] [d] } R!")
    (let [ids  (map name (keys @(repo/registry)))
          with #(count (filter (fn [id] (re-matches % id)) ids))]
      (is (= 2 (with #"pat\d+")) (str "the ids: " (sort ids)))
      (is (= 2 (with #"tr\d+")))
      (is (< 0 (with #"s\d+")))
      (is (< 0 (with #"p\d+")))))
  (testing "a stored auto id is not shown as a name, and not offered as one"
    (is (= "X{ db1 x...x...x...x... }" (shown "X{ kick x...x...x...x... }")))
    (run "X{ kick x...x...x...x... } R!")
    (is (not-any? #(re-matches #"(pat|tr)\d+" %) (:ids (complete/live)))))
  (testing "a name written is a name"
    (run "X{ beat: kick x...x...x...x... } R!")
    (is (some #{"beat"} (:ids (complete/live)))))
  (testing "the next one never takes an id that is stored"
    (run "X{ kick x...x...x...x... } R!" "\"4/4\" grid R!" "X{ kick x...x...x...x... } R!")
    (let [pats (filter #(= :PATTERN (:type (val %))) @(repo/registry))]
      (is (= (count pats) (count (set (map key pats))))))))

(defn- events-of [id kind n]
  (->> (ev/events (repo/registry) id) (filter #(= kind (:kind %))) (take n)
       (map (juxt :onset (comp first :pitches))) vec))

(deftest a-pattern-in-a-seq-by-its-id
  (run "X{ beat: kick x...x...x...x... } R!" "X{ fill: snare ....x.......x... } R!")
  (testing "the seq refers to the patterns, which play one after the other, a measure each"
    (run "[ :beat :fill ] :song R!")
    (is (= [:beat :fill] (:children (repo/current :song))))
    (is (= 2 (get-in (repo/current :song) [:context :duration])) "two measures of 4/4")
    (is (= [[0 36] [1/4 36] [1/2 36] [3/4 36] [5/4 38] [7/4 38]] (events-of :song :drum 99))))
  (testing "shown with the ids, which read back"
    (is (= "[song: :beat :fill]" (shown ":song R@"))))
  (testing "the same pattern twice, and the seq repeated"
    (run "[ :beat :beat ] :twice R!")
    (is (= 8 (count (events-of :twice :drum 99))))
    (run ":song R@ 2 times :songs R!")
    (is (= 12 (count (events-of :songs :drum 99))))))

(deftest a-pattern-written-in-a-seq
  (run "[ X{ kick x...x...x...x... } X{ snare ....x.......x... } ] :inline R!")
  (let [kids (:children (repo/current :inline))]
    (is (every? #(re-matches #"pat\d+" (name %)) kids) "each stored under an auto id, pat1 pat2")
    (is (= 2 (count kids))))
  (is (= [[0 36] [1/4 36] [1/2 36] [3/4 36] [5/4 38] [7/4 38]] (events-of :inline :drum 99)))
  (testing "shown as the ids, which are stored"
    (is (re-matches #"\[inline: :pat\d+ :pat\d+\]" (shown ":inline R@")))))

(deftest a-pattern-among-notes
  (run "X{ beat: kick x...x...x...x... } R!" "[ c4 :beat ] :mixed R!")
  (is (= [[0 60]] (events-of :mixed :note 99)) "the note first")
  (is (= [[1/4 36] [1/2 36] [3/4 36] [1N 36]] (events-of :mixed :drum 99))
      "the pattern after it: a note is a quarter, the drums follow")
  (is (= 5/4 (get-in (repo/current :mixed) [:context :duration]))))

(defn- with-file [f]
  (let [tmp (java.io.File/createTempFile "mu-session" ".edn")]
    (try (f (.getPath tmp)) (finally (io/delete-file tmp true)))))

(deftest patterns-and-tracks-survive-a-saved-session
  (with-file
    (fn [f]
      (run "X{ beat: 4/4 kick x...x...x...x... snare ....x.......x... } R!"
           "X[ kicks: kick x.......x....... ] R!"
           "X{ long: 2 hhc x.x.x.x.x.x.x.x. } R!"
           "[ :beat X{ snare ....x.......x... } ] :song R!"
           "X{ beat2: :kicks hhc x.x.x.x.x.x.x.x. } R!"
           "'groove X{ kick x...x...x...x... } :=")
      (let [before  (into {} (for [id [:beat :kicks :long :song :beat2] :let [n (repo/current id)]]
                               [id (select-keys n [:type :id :meter :length :children :program :values])]))
            played  (into {} (for [id [:beat :kicks :long :song :beat2]] [id (hits id 99)]))
            shown-b (into {} (for [id [:beat :kicks :long :song :beat2]] [id (shown (str ":" (name id) " R@"))]))
            ids     (set (keys @(repo/registry)))]
        (run (str "\"" f "\" save-session"))
        (with-out-str (store/reset-all!))
        (repo/commit-node! :ROOT (get (:repo (builder/empty-session)) :ROOT))
        (is (nil? (repo/current :beat)) "gone")
        (run (str "\"" f "\" restore-session"))
        (testing "every part is there as it was"
          (is (= ids (disj (set (keys @(repo/registry))) :tctx)) "the session's tctx is kept in the repo too")
          (doseq [id (keys before)]
            (is (= (before id) (select-keys (repo/current id) [:type :id :meter :length :children :program :values])) (str id))))
        (testing "shown as it was"
          (doseq [[id text] shown-b] (is (= text (shown (str ":" (name id) " R@"))) (str id))))
        (testing "and played as it was"
          (doseq [[id h] played] (is (= h (hits id 99)) (str id))))
        (testing "a pattern kept in a variable is written as text and read back"
          (is (= "X{ db1 x...x...x...x... }" (shown "\\groove"))))
        (testing "the auto ids go on where they were: a new pattern takes none that is stored"
          (let [stored (set (keys @(repo/registry)))]
            (run "X{ kick x...x...x...x... } R!" "X[ snare x... ] R!")
            (let [new (remove stored (keys @(repo/registry)))]
              (is (= 2 (count new)))
              (is (every? #(re-matches #"(pat|tr)\d+" (name %)) new)))))))))

(def ^:private drum-file
  "A .mus file: patterns written over lines, with comments between and inside them."
  "/* a drum part */
X{ beat: 4/4              // the groove
   kick  x...x...x...x...
   snare ....x.......x...
   hhc   x.x.x.x.x.x.x.x. /* eighths */ }

X[ kicks: kick x.......x....... ]
X{ fill: :kicks
        snare ....x.x.x.x.x.x. }
X{ 2 kick x...x...x...x... }
[ song: :beat :fill :beat ]
")

(deftest a-mus-file-with-patterns-is-loaded
  (let [tmp (java.io.File/createTempFile "drums" ".mus")]
    (try
      (spit tmp drum-file)
      (let [out (run (str "\"" (.getPath tmp) "\" load"))]
        (is (str/includes? out "stored :beat :kicks :fill") out)
        (is (re-find #"stored .*:song" out)))
      (testing "each part as written"
        (is (= :PATTERN (:type (repo/current :beat))))
        (is (= 3 (count (:children (repo/current :beat)))))
        (is (= :TRACK (:type (repo/current :kicks))))
        (is (= [:kicks] (filterv keyword? (:children (repo/current :fill)))) "the stored track, by its id")
        (is (= [:beat :fill :beat] (:children (repo/current :song)))))
      (testing "the pattern with no name has an auto id of its own"
        (is (some #(re-matches #"pat\d+" (name %)) (keys @(repo/registry)))))
      (testing "and they play"
        (is (= 14 (count (hits :beat 99))) "a hit for each cell that sounds: 4 kicks, 2 snares, 8 hats")
        (is (= 2 (apply min (filter #(>= % 2) (map first (hits :song 999))))) "the third part starts at two whole notes")
        (is (= 1 (apply min (filter #(>= % 1) (map first (hits :song 999))))) "the second at one"))
      (testing "shown as the literal, which reads back"
        (is (= "X{ beat: 4/4 db1 x...x...x...x... sna ....x.......x... hhc x.x.x.x.x.x.x.x. }" (shown ":beat R@"))))
      (finally (.delete tmp)))))

(deftest a-mus-file-with-a-bad-pattern-says-where
  (let [tmp (java.io.File/createTempFile "bad" ".mus")]
    (try
      (spit tmp "[c d]\nX{ kick x...x...x...x...\n   snare x.x }\n")
      (let [out (run (str "\"" (.getPath tmp) "\" load"))]
        (is (str/includes? out "not all as long") out)
        (is (nil? (repo/current :song)) "nothing of the file stored"))
      (finally (.delete tmp)))))
