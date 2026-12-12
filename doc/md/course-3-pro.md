# Course, level 3: Pro

*Make music from rules, and steer it while it sounds.*

Levels 1 and 2 taught you to write and shape notes. This level teaches
the other way of working: you describe a **process** (a rhythm from a
number-theoretic rule, a melody from a walk, a bass from the chords) and
let it play, then change its settings with your hands or your ears while it
runs. You will also write words of your own.

It assumes [level 2](course-2-intermediate.md): the stack, `with`, repeats,
patterns, voices and `-|>`. Nothing here needs programming knowledge beyond
what the lessons say, but the way of thinking is closer to a modular
synthesizer than to a score, and it takes a little getting used to.

Conventions as before (`→` is what `.` would print; mu itself says `ok`). One new rule, because it will bite you: **`zip`,
`par` and a few other words gather everything on the pile** (or everything
above a `|` mark). If a stray value is still lying there from your last
experiment, they take it too. Type `clear` before an experiment that
gathers, or put a `|` in front of what you mean.

## Lesson 1. The idea: source, bridge, notes

An **algorithm** here is a plain function that makes **raw material**: a
row of numbers. It makes no music. Three kinds of step turn it into music:

1. a **source** makes numbers (a rhythm as pulses, a walk as pitches);
2. a **bridge** turns numbers into something musical (pulses into
   durations, numbers into pitches within a range, into volumes);
3. `zip` puts such streams together as notes.

Make the words of a source and of the bridges available (once per
session), then call them. Everything goes on the pile, parameters first:

```mu
'rhythmic.pattern reqalgo
'bridge reqalgo
clear
3 8 pattern/euclid
→ '[1 0 0 1 0 0 1 0]
clear
3 8 pattern/euclid 1/16 bridge/pulses->durations
→ '[3/16 3/16 1/8]
clear
3 8 pattern/euclid 1/16 bridge/pulses->durations '[60 64 67] zip
→ [C4/8. E4 G4/8]
```

(The `clear` lines empty the pile between experiments, for the reason in the
note above: `zip` would otherwise gather the leftovers.)

`3 8 pattern/euclid` spreads three onsets as evenly as possible over eight
pulses: the tresillo, `x..x..x.`. The bridge says each pulse is a sixteenth,
so an onset lasts until the next one: dotted eighth, dotted eighth, eighth.
`zip` then lays the pitches `60 64 67` (middle C, E, G as MIDI numbers) on
those durations.

Change a number and you change the music:

```mu
clear
5 8 pattern/euclid 1/16 bridge/pulses->durations '[60 62 64 67] zip
→ [C4/8 D4/16 E4/8 G4/16 C4/8]
clear
99 8 pattern/euclid
→ error
```

Nothing is silently bent: a rule that cannot be met says so. And `see` tells
you what any word takes and gives:

```
see pattern/euclid
words
"euclid" help
```

`words` lists every word; the ones with a slash belong to an algorithm
namespace you have required. The whole family (rhythm from number theory,
sieves and polyrhythms, melodies from Markov chains, walks and chaos,
counterpoint, swing and variation) is in the
[algorithm cookbook](algo-cookbook.md), 58 recipes, each one run for real.
Read it as you would a recipe book: pick one, change one number.

### Looping what you made

A result is music like any other, so the level 2 words apply: `[~]` loops
it, `->` plays it.

```mu
clear
3 8 pattern/euclid 1/16 bridge/pulses->durations '[60 64 67] zip [~]
→ repeat ~ [C4/8. E4 G4/8]
```

```
3 8 pattern/euclid 1/16 bridge/pulses->durations '[60 64 67] zip [~] ->
```

The pitches `60 64 67` ran out after three notes and started again: a list
goes round for as long as the rhythm needs it. That is a rule you will use a
lot: a short list against a longer one makes patterns of different lengths
that realign only after a while.

### Exercises 1

1. Make a Euclidean rhythm of 7 onsets in 12 pulses on a single pitch.
2. Make the 5-in-8 rhythm on a pentatonic scale (C D E G A) and loop it.
3. Make the same 5-in-8 rhythm on the two pitches C and G: notice that the
   pitch pattern (2 notes) and the rhythm (5 notes) realign only every 10
   notes.

<details><summary>Answers</summary>

```mu
clear
7 12 pattern/euclid 1/16 bridge/pulses->durations '[60] zip
→ [C4/8 C4/16 C4/8 C4 C4/16 C4/8 C4]
clear
5 8 pattern/euclid 1/16 bridge/pulses->durations '[60 62 64 67 69] zip [~]
→ repeat ~ [C4/8 D4/16 E4/8 G4/16 A4/8]
clear
5 8 pattern/euclid 1/16 bridge/pulses->durations '[60 67] zip [~]
→ repeat ~ [C4/8 G4/16 C4/8 G4/16 C4/8]
```

The last shows one pass only: it is the loop that makes the realignment
audible, a G first on pass two where a C was on pass one.

</details>

## Lesson 2. Putting streams on notes

`zip` is the glue. In its basic form it takes a stream of durations and a
stream of pitches, as above. In its general form it puts a stream on *one
named part* of notes you already have. The notes go under a `|` mark, then
the part's name, then the stream:

```mu
clear
| [c d e f] :duration '[1/8 1/8 1/4 1/2] zip
→ [C4/8 D4 E4/4 F4/2]
clear
| [c d e f] :volume '[40 60 80 100] zip
→ [C4/4\volume:40 D4\volume:60 E4\volume:80 F4\volume:100]
clear
| [c d e] :instrument '[40 :sea 73] zip
→ [C4/4\instrument:40 D4\instrument:122 E4\instrument:73]
```

So a melody you wrote can have its rhythm, its dynamics or its
instruments replaced by a process, or the other way round: a process
supplies the pitches and you write the rhythm. The parts you can name are
`:duration :pitch :drum :articulation :dynamic :ornament :tremolo :tied`, or
any context key (`:volume :instrument :pan` and so on). A list that is
shorter than the notes goes round.

Drums have their own: a seq of notes can be turned into drum hits, keeping
its rhythm:

```mu
clear
[c8 d e f] '[:kick :hhc :sna :hhc] as-drums
→ [x8\36 x\42 x\38 x\42]
```

### The names of the kinds

The bridges are named for the two kinds they join, `from->to`. There are
three-letter short names: `pul` pulses, `pit` pitches, `dur` durations,
`vol` volumes, `art` articulations, `wei` weights, `deg` degrees, `ins`
instruments. `bridge/pul>dur` is `pulses->durations`. A plural reader goes
the other way, from music to numbers:

```mu
clear
[c4 d e f g2] pitches
→ '[60 62 64 65 67]
[c4 d e f g2] durations
→ '[1/4 1/4 1/4 1/4 1/2]
```

That is how you *analyse* with the same tools: turn a melody into numbers,
reshape them, put them back with `zip`. A melody's contour, its rhythm, its
dynamics are three lists you can treat separately.

### Exercises 2

1. Take `[c d e f g a]` and give each note a volume rising from 30 to 80.
2. Take a rhythm of your own, as a list of durations, and put it on your
   favourite scale.

<details><summary>Answers</summary>

```mu
clear
| [c d e f g a] :volume '[30 40 50 60 70 80] zip
→ [C4/4\volume:30 D4\volume:40 E4\volume:50 F4\volume:60 G4\volume:70 A4\volume:80]
clear
'[1/8 1/8 1/4 1/8 1/8 1/4] '[60 62 64 65 67 69] zip
→ [C4/8 D4 E4/4 F4/8 G4 A4/4]
```

</details>

## Lesson 3. Words of your own

A **word** is a recipe you name. It is written between `:` and `;`, with a
**stack effect** in parentheses saying what it takes and what it leaves
(the part after `--`), so you and mu both know:

```mu
: penta ( -- scale ) '[60 62 64 67 69] ;
clear
3 8 pattern/euclid 1/16 bridge/pulses->durations penta zip
→ [C4/8. D4 E4/8]
: up ( x -- y ) 12 + ;
[c d e] up
→ [C5/4 D5 E5]
```

`penta` takes nothing and leaves a list: the scale the rest of your work
plays over. `up` takes music and leaves it an octave higher.

A word can have **named inputs**, written with a `$`, which makes it easy to
write and read:

```mu
: riff ( $onsets $pulses -- notes ) $onsets $pulses pattern/euclid 1/16 bridge/pulses->durations '[60 62 64 67] zip ;
clear
5 8 riff
→ [C4/8 D4/16 E4/8 G4/16 C4/8]
```

Now `5 8 riff` reads like an instruction to a player: "five in eight".

### Quotations

A **quotation** is a piece of program kept for later, written `'( ... )`.
You give one to a word that needs to run something for each note, or many
times, or only when asked:

```mu
clear
[c d e] '( 5 + ) each
```

A test such as `'( pitch 65 > )` is a quotation. So is `'( 0.0 1.0
random/normal )`, which `pull` calls a number of times:

```mu
'numeric.rng reqalgo
'numeric.random reqalgo
7 rng/seed
'( 0.0 1.0 random/normal ) 3 pull
→ '[-0.11 2.39 0.91]
```

### Random, but repeatable

`7 rng/seed` fixes the random stream. Seed it again with the same number and
you get the same draws:

```mu
7 rng/seed
'( 0.0 1.0 random/normal ) 3 pull
→ '[-0.11 2.39 0.91]
```

This is how you keep a take you like: write down the seed. Without a seed
the session's own is used, drawn when mu starts; it is shown in the banner.

### Saving your words

`"work.edn" save-session` saves everything stored *and* your words and the
names you bound with `:=`, so tomorrow `restore-session` gives them back. The
files you write as `.mus` can contain word definitions too, since a `.mus`
file is just mu input.

### Exercises 3

1. Write a word `canon ( x -- par )` that takes a seq and leaves it with a
   copy a fifth higher, entering one bar later (4/4).
2. Write a word `euc ( $k $n -- notes )` that makes a `k` in `n` rhythm on the
   scale of your choice.

<details><summary>Answers</summary>

```mu
: canon ( x -- par ) dup 7 + 1 delay {2} ;
clear
[c4 d e f] canon
→ {[C4/4 D4 E4 F4] [!K:G.major r1 G4/4 A4 B4 C5]}
: euc ( $k $n -- notes ) $k $n pattern/euclid 1/16 bridge/pulses->durations '[60 62 64 67 69] zip ;
clear
3 8 euc
→ [C4/8. D4 E4/8]
```

In `canon`, `dup` keeps the original, `7 +` moves the copy, `1 delay`
puts a bar of rest in front of it, and `{2}` plays the two at once.

</details>

## Lesson 4. Settings: numbers kept apart from the music

Typing numbers into the line makes you retype it for every experiment.
Mu keeps a table of named values, the **tctx**. Where a word needs a number,
a *keyword* the table holds stands for its value, so the line that makes
the music is written once, with names, and the numbers live apart:

```mu
clear
@{ :onsets 3 :pulses 8 :pulse 1/16 :euclid '( :onsets :pulses pattern/euclid :pulse bridge/pulses->durations penta zip ) } :tctx R!
:euclid T@@
→ [C4/8. D4 E4/8]
5 :onsets T!
:euclid T@@
→ [C4/8 D4/16 E4/8 G4/16 A4/8]
```

`@{ ... }` writes a whole table, `:tctx R!` makes it the session's. `T!`
stores one value (`5 :onsets T!`), `T@` reads it, and `T@@` reads a
**computed** one: here `:euclid` is a quotation, a line stored once and run
with the settings as they are *now*. Change a setting and run it again: the
recipe has not changed, only the number.

A setting may be computed from others, and then it follows them:

```mu
clear
'( :pulses 2 / int ) :onsets T!
16 :pulses T!
:onsets T@@
→ 8
:euclid T@@
→ [C4/8 D4 E4 G4 A4 C4 D4 E4]
```

This is the key idea of the level: a performance is *a process plus its
settings*, and the settings are the part your hands can reach.

### Settings that change in time

A setting can carry points in time, written after its first value:
`:steps 3 5@4` is 3 from the start and 5 from four whole notes on. A `<`
makes a ramp to the next point:

```mu
@{ :steps 3< 9@4 } :tctx R!
:steps T@
→ 3< 9@4
```

That is a setting that glides from 3 to 9 over four whole notes. Times
count from the start of the voice that reads it. `@1/4` is a quarter
note.

### A setting for one voice, or a group

A key written with a voice's name before the slash belongs to that voice.
The voice reads its own first, then its group's, then the shared one:

```mu
clear
8 :steps T!
5 :bass/steps T!
:bass/steps T@
→ 5
:lead/steps T@
→ 8
4 :drums/steps T!
5 :drums.kick/steps T!
:drums.snare/steps T@
→ 4
:drums.kick/steps T@
→ 5
```

A voice called `:drums.kick` is in the group `:drums` (the dot).
Whole tables can be written nested: `@{ :steps 8 :bass @{ :steps 5 } }`.

### Randomness that belongs to a setting

A computed key that draws, `'( 0 100 random/rand-int ) :r T!`, would
change on every read. Give it a **seed**, a key called `seed`, and it
repeats: the draw depends on the seed, the key and the beat. Written at the
shared level, every voice draws the same number at a given beat (two voices
following one random decision). Written in a voice's scope, it is that
voice's own.

```
7 :seed T!                the piece's seed
8 :bass/seed T!           the bass's own
:none :seed T!            nothing repeats
```

### Exercises 4

1. Write a table with `:onsets`, `:pulses` and a computed `:density` equal
   to `:onsets` divided by `:pulses`, and read it back.
2. Give the bass its own `:onsets` and read the lead's.

<details><summary>Answers</summary>

```mu
clear
@{ :onsets 3 :pulses 8 :density '( :onsets :pulses / ) } :tctx R!
:density T@@
→ 3/8
5 :bass/onsets T!
:lead/onsets T@
→ 3
```

</details>

## Lesson 5. Voices that follow their settings

Until now a voice played music you gave it. A **word voice** plays a word's
result and *re-reads its settings* each time it needs the next note, so a
change is heard at the next note.

The word needs `$` inputs, and you play it with their values under its
*quoted* name and a name for the voice:

```
: riff ( $onsets $pulses -- notes )
    $onsets $pulses pattern/euclid 1/16 bridge/pulses->durations '[60 62 64 67] zip ;
5 8 'riff :bass ->
```

The quote keeps `riff` from running now: the voice runs it, again and
again, with the inputs it holds. `5` and `8` are its first inputs. Now
while it plays:

```
:bass/onsets T@             5
3 :bass/onsets T!           three in eight, from the next note
:bass settings              every input, its value, range and default
:bass gui                   the settings window, a slider for each input
```

Each input has a range, taken from the algorithm that reads it (`onsets` is
0 to 32, `pulses` 1 to 32), and some are tied (`onsets` at most `pulses`).
A value outside is refused, so a slider cannot take you somewhere
meaningless.

`-|>` plays at the next boundary, so you can enter a voice in time:

```
5 8 'riff :bass -|>
```

### A voice as a function of time

A word with `$onset` among its inputs is a different kind of voice: it
gives **one note** for the onset the voice has reached, and is asked again
for the next one. Nothing is made ahead of time: *what plays is looked up as
it plays*, which is why a setting can steer it note by note:

```
: tick ( $onset $base -- note )
    | '[1/16] '[1] $base $onset 16 * int 8 mod + * zip ;
60 'tick :v ->
```

Here `$onset` is the voice's own position, a fraction of a whole note: `1/16`
for the second sixteenth. The stack gives the other inputs (`60` is
`$base`). `3 :v/base T!` is heard at the next note.

The settings you read inside such a voice can be keywords: inside a voice,
`:onsets 8 pattern/euclid` means "the tctx's onsets, in eight", so the line
is written once and the table steers it. This substitution happens only
while a voice runs, never at the prompt; there, read a key with `T@@`.

### A quotation as a voice

The simplest live voice changes music you already have:

```
[c d e g] [~] '( 5 + ) :up ->        the loop, a fourth higher
'( 7 + ) :up retree                  now a fifth, from the next note
```

`retree` gives a running voice another quotation without stopping it.

### Exercises 5 (with your ears)

1. Play `5 8 'riff :bass ->`, then use `T!` to move onsets from 5 down to 2
   and back up while it plays.
2. Add a second voice from the same word, `3 8 'riff :lead +>`, and give
   each its own `:lead/onsets` and `:bass/onsets`.
3. Open the Settings window (`:tctx gui`) and move a slider by hand.

## Lesson 6. Meter, weight and feel

You met `!accent:metric`. Under it is a model of how a meter *weighs* its
places: **indispensability** (Barlow), a ranking of how essential each
pulse of a bar is to the sense of the meter. The downbeat is the highest;
the others follow from the grouping. You can ask for the ranking and use it:

```mu
'rhythmic.indispensability reqalgo
clear
'[2 2 3] indispensability/indisp
→ '[11 0 4 8 2 6 10 1 5 9 3 7]
```

That is a 12-pulse bar grouped 2 × 2 × 3: pulse 0 has rank 11 (the
strongest), pulse 1 rank 0 (the weakest). Keep only the strongest half and
you get the rhythm a meter "wants":

```mu
clear
'[2 2 3] indispensability/indisp 0.5 bridge/weights->pulses
→ '[1 0 0 1 0 1 1 0 0 1 0 1]
clear
'[2 2 3] indispensability/indisp 0.5 bridge/weights->pulses 1/16 bridge/pulses->durations penta zip
→ [C4/8. D4/8 E4/16 G4/8. A4/8 C4/16]
```

Lower the density and the rhythm thins out to what the meter cannot do
without; raise it and it fills in. A density that moves in a performance
(`:density 0.3 0.8@8`) is a rhythm that fills in as a piece goes on.

The same weights drive `!accent:barlow` (every place its own weight) and
the grooves `!laidBack` and `!pushed`, which delay or push the weak places
by a few milliseconds up to a thirty-second. They shape what you hear
without changing what is written, so a part keeps in step with others.

### Exercises 6

1. Make the rhythm of a 7/8 bar grouped 2+2+3 at density 0.6 on one pitch.
2. Make three voices of the same meter at densities 0.3, 0.5 and 0.8, on
   three octaves of one pitch, and loop them together.

<details><summary>Answers</summary>

```
clear
'[2 2 3] indispensability/indisp 0.6 bridge/weights->pulses 1/8 bridge/pulses->durations '[60] zip
```

For 2, make each with its own density and its own octave
(`'[48]`, `'[60]`, `'[72]`), put them in `{3}` and `[~]`.

</details>

## Lesson 7. Harmony and counterpoint made for you

### A walking bass under chords

`walking-bass` takes a seq of chord symbols and makes a bass line under it,
a quarter a beat, each chord's root on its first beat, and the last beat
before a chord change leading into the next one. It is a new line each time
you run it, so it keeps varying when it is a part of a loop:

```mu
clear
[F3/1:7 | b&:7 | c:7 | f:7] 4 walking-bass
```

```
[F3/1:7 | b&:7 | c:7 | f:7] dup walking-bass {2} [~] ->
```

`dup` keeps the chords, `walking-bass` makes a bass from the copy,
`{2}` plays the two together, and `[~]` loops them. A number before
`walking-bass` says how many choruses to walk.

### Species counterpoint

Fux and Jeppesen taught counterpoint in five **species** against a given
melody, the *cantus firmus*. `jeppesen/species` composes it with their
rules, and *checks* them: it says what rule breaks, and where, in anything
you write by hand.

```mu
'counterpoint.jeppesen reqalgo
clear
'[62 65 64 62 67 65 69 67 65 64 62] 2 1 :auto :auto 1 jeppesen/species
→ '[[D5/1 D5 E5 F5 E5 D5 C5 A#4 A4 C#5 D5] [D4 F4 E4 D4 G4 F4 A4 G4 F4 E4 D4]]
```

It takes the cantus (D F E D G F A G F E D, as MIDI numbers), the number
of voices (2 to 4), the species of the added voice (1 to 5), which part holds
the cantus and the mode (`:auto` finds them), and a seed. It gives one seq
per voice, top to bottom. Here: first species, two voices, the mode found
to be D dorian: note the C# of the cadence. Three voices with the added
voice in second species:

```
'[62 65 64 62 67 65 69 67 65 64 62] 3 2 :auto :auto 1 jeppesen/species
```

The rules are described in [counterpoint](counterpoint.md): there are hard
rules (no parallel fifths, no dissonant leaps) that the result obeys, and
soft ones scored by a penalty so that the best of several tries is kept.

### Exercises 7

1. Walk a bass under the twelve bars of a blues in F and play the chords
   above it.
2. Write a cantus of your own (eight to twelve whole notes in a mode) and
   compose a second-species counterpoint above it; play both.

## Lesson 8. Working like a composer

### The loop of working

A practical rhythm for a piece, which most people find along the way:

1. **Material.** Write the parts you know as `.mus` text in a file, one
   named part each. Keep them small.
2. **Process.** For what you do not want to write note by note, use a
   word with inputs: a rhythm source, a walk, a counterpoint, a bass.
3. **Settings.** Put the numbers in the tctx, per voice and per group,
   with the seeds noted down.
4. **Play, listen, move one number.** Change *one thing at a time*, by
   ear, with `T!` or a slider, and keep what works.
5. **Fix it.** When a run is right, write down its seed and settings,
   `save-session`, and `render` it for a score or a mix.

### Keeping a piece

A piece lives in three files, which you can keep together in a folder:

| File | Holds |
|---|---|
| `piece.mus` | the written parts, and any word definitions |
| `piece.edn` | a session: everything stored, your words and bindings, the tctx |
| `piece.mid` | what you rendered (a loop needs the seconds: `x [~] "piece.mid" 90 render`) |

Nothing of what *plays* is saved: a performance is not a document. The
voices' positions are not kept, but their settings are, in the tctx. If you
love a take, it is the settings and the seed you saved.

### Where it connects

- **Notation programs.** `render` writes a MIDI file that any of them open.
  The other way, `load` reads `.ly`, `.abc` and `.gmn`, so a score
  you have in LilyPond can be played and changed live.
- **A keyboard.** The GUI's Record MIDI panel writes what you play as text.
- **Sound.** The quality of the sound is the soundfont's:
  `soundfonts` lists the ones mu finds, `3 soundfont` chooses, and
  `try-soundfonts` plays a phrase through every instrument of every one so
  you can choose by ear. Fluidsynth through qsynth gives a fuller sound;
  see [setup](setup.md).

## Capstone: a study in processes

Compose a piece of five to eight minutes of *one idea heard through
several processes*. A way to begin:

- one **harmonic frame**: a chord sequence as a stored seq, with a key and
  a meter given once, in a context used by every part;
- a **walking bass** under it, in a voice `:bass`;
- a **melody voice** from a word with `$` inputs (a Euclidean rhythm on a
  scale or on the chord tones) in a voice `:lead`;
- a **counterpoint** made with `jeppesen/species` over a cantus taken from
  your own melody (`pitches` gives you its numbers);
- a **drum pattern** in `X{ }`, repeated and changed at bar lines with
  `-|>`;
- **settings** in the tctx: densities that thin out and fill in over time
  (`:density 0.3 0.8@16`), seeds noted down;
- a **form** that you conduct live: the order in which voices enter and
  leave, written as a short list for yourself, performed with `+>`,
  `-|>`, `hush` and `solo`.

When it is as you want it: `save-session`, render, and write down what you
would do differently.

## Where to go next

| You want | Read |
|---|---|
| every recipe, each run for real | [algo-cookbook](algo-cookbook.md) |
| every word | [mu-words](mu-words.md), and `words` and `"x" see` in mu |
| the full notation | [parsing](parsing.md) |
| the voice that is a function of time | [pull-voice](pull-voice.md), [hoketus-dynamic](hoketus-dynamic.md) |
| counterpoint in depth | [counterpoint](counterpoint.md) |
| which instruments blend | [blending](blending.md) |
| why it is built as it is | [decisions](why/decisions.md) |

Congratulations: nothing in the program is out of your reach now. The rest
is practice, and music.
