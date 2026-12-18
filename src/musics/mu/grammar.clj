(ns musics.mu.grammar
  "mu's grammar: musics.ebnf with mu's own rules appended
   (resources/musics/mu.ebnf), starting at MuInput. One grammar for .mus
   text and mu, so a musical literal means in mu what it means in a
   file."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [instaparse.core :as insta]
            [musics.mu.structure :as structure]))

(def ^:private grammar
  (str (slurp (io/resource "musics/input/musics.ebnf"))
       "\n"
       (slurp (io/resource "musics/mu.ebnf"))))

(def parser (insta/parser grammar :start :MuInput :string-ci false))

(def ^:dynamic *parallel-from*
  "Text of at least this many characters is parsed in parts side by side."
  12000)

(def ^:dynamic *part-size*
  "The smallest [ ] group parsed on a thread of its own."
  800)

(defn- spaced
  "text with every character but the newlines turned into a space: the base
   `blanked` copies a group into."
  ^chars [^String text]
  (let [a (.toCharArray text)]
    (dotimes [i (alength a)] (when-not (= \newline (aget a i)) (aset a i \space)))
    a))

(defn- blanked
  "text with everything outside [start, end) turned into spaces, newlines kept,
   so every position in what is left is the one in the whole text. base is
   (spaced text)."
  ^String [^String text ^chars base ^long start ^long end]
  (let [a (aclone base)]
    (.getChars text start end a start)
    (String. a)))

(defn- placeholder
  "The same-length text a carved group is replaced by in the skeleton: a
   Sequence holding one note, with the group's newlines where they were."
  [^String text {:keys [start end]}]
  (let [inner (subs text (inc start) (dec end))
        k (some (fn [i] (when-not (= \newline (.charAt inner i)) i)) (range (.length inner)))
        masked (apply str (map #(if (= \newline %) % \space) inner))]
    (str "[" (subs masked 0 k) "c" (subs masked (inc k)) "]")))

(defn- skeleton-text [^String text groups]
  (let [sb (StringBuilder.)]
    (loop [pos 0, [g & more :as gs] (sort-by :start groups)]
      (if (empty? gs)
        (.append sb (subs text pos))
        (do (.append sb (subs text pos (:start g)))
            (.append sb (placeholder text g))
            (recur (:end g) more))))
    (.toString sb)))

(defn- span-of [node] (when (vector? node) (insta/span node)))

(defn- fill
  "tree with each carved placeholder Sequence (found by its span) replaced by
   its parsed group, metadata kept; nil when a group's place is not a Sequence."
  [tree parts]
  (let [placed (volatile! 0)
        walk (fn walk [node]
               (if-not (vector? node)
                 node
                 (let [sp (span-of node)
                       part (when sp (get parts (first sp)))]
                   (cond (and part (= :Sequence (first node)) (= (second sp) (:end (:group part))))
                         (do (vswap! placed inc) (:tree part))
                         :else (with-meta (into [] (map walk) node) (meta node))))))
        out (walk tree)]
    (when (= @placed (count parts)) out)))

(defn- parse-in-parts
  "The parse tree made by parsing the large [ ] groups of text side by side,
   or nil when that can't be done safely (brackets that don't balance, a
   group that isn't a Sequence where it stands, anything that fails): the
   caller then parses the whole text."
  [text]
  (let [s (structure/scan text)
        groups (when (:balanced? s) (structure/carve s *part-size*))]
    (when (>= (count groups) 2)
      (let [skeleton (future (insta/parse parser (skeleton-text text groups)))
            base     (spaced text)
            done     (->> groups
                          (pmap (fn [g]
                                  (let [t (insta/parse parser (blanked text base (:start g) (:end g)))]
                                    (when (and (not (insta/failure? t)) (= 2 (count t))
                                               (= :Sequence (first (second t))))
                                      [(:start g) {:group g :tree (second t)}]))))
                          doall)
            skeleton @skeleton]
        (when (and (not (insta/failure? skeleton)) (every? some? done))
          (fill skeleton (into {} done)))))))

(defn parse
  "The parse tree of one input, or an instaparse failure. An empty seq,
   [], is the Sequence with nothing in it. A large text has its large [ ]
   groups parsed side by side (musics.mu.structure finds them), which gives
   the tree one parse of the whole text gives."
  [text]
  (let [tree (or (when (>= (count text) *parallel-from*) (parse-in-parts text))
                 (insta/parse parser text))]
    (cond->> tree (not (insta/failure? tree)) (insta/transform {:EmptyLine (fn [] [:Sequence])}))))

(defn failure? [x] (insta/failure? x))

(defn incomplete?
  "Is text an unfinished input -- does it fail only at its very end (an
   open bracket, '(, a definition without ;, an open string)? A failure
   earlier in the text is a real error, not an unfinished input."
  [text]
  (let [r (parse text)]
    (and (insta/failure? r)
         (>= (:index r) (count (str/trimr text))))))
