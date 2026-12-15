# Microtones: a plan

Status: built are the `%` and fractional-number notation (printing, transposing, bend live and in
files), degrees `S[ … ]` in the key's scale, and tunings of twelve keys (`!tuning:`, `!a4:`), sent
as the octave tuning message. A tuning may also be one fifth (`pythagorean`, `meantone`, `Nedo`),
pitching each note by its spelling, and in an equal division `^` and `_` after a letter are steps
of it. Not built: tunings of other sizes, scales chosen from a tuning (section 3a) and the
single-note tuning change. Decisions and what is still open are at the end.

The goal: write and play pitches that fall between the twelve keys, measured in **cents**
(1200 to the octave, 100 to an equal-tempered semitone), and tune whole scales the way the
existing tuning standards do, instead of inventing a format of our own.

## The standards to adhere to

| Standard | What it is | What we take from it |
|---|---|---|
| **Scala `.scl`** | a scale file: a description, a count, then each degree above the 1/1 as cents (has a `.`) or a ratio (`3/2`); the last degree is the period (usually 2/1) | read as is; written back as is. The one file format every tuning tool shares (Scala's archive holds some 5000 scales) |
| **Scala `.kbm`** | a keyboard mapping: size of the map, first and last MIDI note, middle note, reference note and its frequency (A4 = 440 Hz), the formal octave, and which scale degree each key plays (`x` = unmapped) | read as is: it is what ties a scale to MIDI keys |
| **MIDI Tuning Standard (MTS)** | sysex messages that give each MIDI key a frequency: a semitone and a 14-bit fraction of it (about 0.006 cent). Single-note tuning change in real time (`F0 7F dev 08 02 …`), bulk dump, and the scale/octave variants | the way to retune a synthesizer by key. Polyphonic, no channel juggling; but it retunes the key on every channel at once |
| **Pitch bend + RPN 0** | 14-bit bend (8192 = centre) over a range set by RPN 0, ±2 semitones by default | works on any synth; one bend per channel, so one microtonal note per channel at a time |
| **MPE** (MIDI Polyphonic Expression) | one note per channel, each with its own bend (range ±48 by default) | the convention for polyphonic microtones on a synth that does not take MTS |
| **Frequency** | A4 = 440 Hz, `f = 440 · 2^((n − 69)/12)`; cents between f1 and f2 are `1200 · log2(f2/f1)` | one reference, settable (415, 432…) |

Scala's own conventions carry over: a ratio and a cents value are two spellings of the same
interval (`3/2` is 701.955 cents), the scale repeats at its period, and degree 0 is implicit.

## What is there already

- Pitches are whole MIDI numbers (`:pitches [60 64 67]`, `musics.domain`). Transposition adds
  semitones, `(partial + semitones)`.
- The grammar's accidentals are GUIDO's only: `#`, `##`, `&`, `&&`, `n` (`Accidental` in
  `musics.ebnf`).
- `musics.midi.live/pitch-bend` sends a 14-bit bend. A `:bend` setting exists (±2 semitones,
  `music_data.clj`), and `walk.clj` shows it driven by a random walk.
- The engine sends note-on/off per pitch on a channel taken from a pool keyed by `[program cc]`
  (`musics.midi.channels`), shared by every voice with the same timbre; 15 timbres at once.
- Pitch classes (`$[047]`, prime form, interval vector) assume mod 12.

## The plan, in layers

### 1. The pitch: a MIDI number plus cents

A pitch stays a number on the MIDI scale, but may be fractional: `60.5` is C4 plus 50 cents.
Cents are held as a ratio or a double, never a string. Everything that adds semitones already
works on it (`+` transposes by a fraction); nothing needs a new type.

Why not a frequency: intervals add as cents and multiply as frequencies, and every algorithm in
`musics.algo` (steps, intervals, inversion, `mean`) already adds. A frequency is the output of
tuning, not the input to composing.

### 2. Writing it (decided)

- **Percent of a semitone, `%`, after a note**: `c4 c%25 d%-14 e%50/8 f#%25`. 100% is a semitone,
  so `c%25` is 60.25. The sign and digits belong to the `%`, so a `-` there is never an
  articulation. The offset belongs to that one note, as `#` does: it does not carry to the next
  note in a relative line. The grammar takes `%` and a signed integer as one token, ahead of the
  articulation rule.
- **A bare number as a note**: `[60.25/4 62.0 64.5/8]`, a MIDI number with a duration. It needs its
  decimal point: a whole number written bare stays refused (`[1 2 3]` is data without its quote, and
  `[3/2 ( … )]` is checked as a tuplet slip), so `62.0` where `D4` would do. It is the value
  the algorithms and `zip` produce, and it reads back as printed. A pitch list may mix whole and
  fractional numbers (`'[60.25 62]`), which data refuses today (one element type per container).
- **Scale degrees, `S[ … ]`**: `S[1/4 3 5 3/2]`, numbers that are degrees of the scale in force.
  See below.

#### Degrees (built, for the key's scale)

- A degree is only a step of a scale: it has no pitch of its own. `S[ … ]` holds degrees, and the
  scale in force where it plays gives them their pitches. Today that is the key's scale (`!K:`, which
  carries a scale and a signature); a scale with microtones will be named by a context setting once
  the `.scl` reader exists.
- 1 is the tonic, in the octave of middle C; 0 and negatives go below it; counting goes on into
  higher octaves (or the scale's period).
- A degree takes what a note takes: a duration after its slash (`3/4`), articulations, dynamics, and
  cents (`3%-14`). Chords are `<1 3 5>`.
- Out of the MIDI keys is an error that names the degree.
- No `S{ }`; parts are `{S[…] S[…]}`. A seq is note names or degrees: a `[ ]` may gather `S[ ]` seqs, not hold one beside notes.

### 3. Tuning (built, for twelve keys)

Every way of writing a pitch gives a MIDI number; the tuning is applied to that number when the
note plays.

```
note with accidental  ─┐
pitch with cents      ─┼─>  MIDI number (+ cents)  ->  tuning  ->  pitch played
degree (via the key)  ─┘
```

- **A tuning is a table**: what each of the twelve keys of an octave sounds, in cents above the
  table's start. It knows nothing of scales or of how a note was written. A scale does its work
  before, in the key, where a degree becomes a number.
- **`!tuning:`** is a context setting, default `12edo`.
- **The table starts on the tonic** of the key in force, which keeps its equal-tempered pitch; a
  transpose around the notes moves the start with them. `!tuning:just.D` fixes it.
- **Sources**: `12edo`, `just` (5-limit), `pythagorean`, `meantone` (quarter-comma), and Scala
  `.scl` files of 1 to 12 pitches repeating at the octave.
- **Fewer than twelve** are laid on the keys when the table is made: five on C D E G A, seven on the
  white keys, else evenly; a key left out plays the mapped one below. `S[ ]` reaches the steps in
  turn through a key of that shape (`C.pentatonic-major`).
- **`.kbm`** beside the `.scl` gives the mapping instead, its start and reference frequency.
- A pitch between two keys takes the place of the nearer one, halfway the lower's.
- **Sent as** the octave tuning message (two-byte, non-real-time: notes already sounding keep
  their pitch) when no key moves more than 100 cents, else as bend.
- **`!a4:`** moves everything by one amount after the tuning. Precedence: 440, then a `.kbm`'s
  reference frequency, then a written `!a4:`.

Under a table, `c#` and `d&` are one number and so one pitch, as on a keyboard (under one fifth, 3a, they are two).

**Not built, and not wanted for now**: every step of a scale of more than twelve (all of 31edo). An
octave would no longer be twelve keys, so note names would lose their meaning. Twelve steps chosen
from it are an ordinary `.scl`.

### 3a. A tuning of one fifth (built)

```
k     = fifths from the tonic to the note as spelled     C 0, G 1, D 2, F -1, C# 7, D& -5
cents = (k × F) mod 1200                                 F the tuning's fifth
```

`F` is 701.955 (`pythagorean`), 696.578 (`meantone`) or `1200 × round(n × 0.58496) / n` (`nedo`,
`n` equal divisions). C# and D& are two pitches, so a note is no longer only its MIDI number: the
spelling is read from the note's text, else from the key. Sent as above, the channel's twelve keys
taking the spellings of its notes.

In an equal division a letter followed by `^` or `_` is that many steps up or down from the note
as the key reads it (`c^` in 24edo is a quarter tone, `d__` is `c^^`); each step is `1200 / n`
cents, added to the pitch the fifths give. A note takes steps or an accidental, not both, and a
tuning that is not a division refuses them.

A Scala file is also a scale of its own: `D.slendro` is a key whose scale is the file's pitches, any
number of them, with no letters and so no key signature; degrees and `S[ ]` read it as any key's.

A scale as a selection of a tuning's steps, apart from the key, is not built: it would be needed
only for a tuning of more than twelve steps that is not one fifth, or does not repeat at the
octave.

### 4. Sounding it

Built: the octave tuning message for a tuning of twelve keys, on the part's own channel, and bend
for a note between the keys. The single-note change and the `:microtones` choice below are not.

One resolved note carries `:pitch` (an integer key) and `:cents` (the remainder). The engine
chooses how to send it:

1. **MTS** when the synth accepts it: before the note-on, a single-note tuning change for that
   key, with the note's exact frequency. One channel, any number of simultaneous microtones. The
   cost: the retune applies to that key on every channel, so two voices that use the same key at
   different tunings must not overlap.
2. **Bend per channel** otherwise: a channel with the note's bend, set before the note-on, range
   set once by RPN 0. The channel pool must then key on the bend as well, so two notes of one
   timbre with different cents take two channels: the 15-timbre limit becomes a limit on
   simultaneous microtones. Chords with several microtones take several channels (MPE style).
3. **Render to a MIDI file**: bend events on the note's channel (the file has no pool to run
   out of), and a note's bend reset before the next note.

### Gervill, measured (phase 0, done)

Each case rendered through Gervill's own audio stream (`SoftSynthesizer.openStream`, no sound
card) and the pitch read from the spectrum, so these are measurements, not the documentation.

| Message | Result |
|---|---|
| Pitch bend, default range | works: 12288 on A4 gives 70.006, 9216 gives 69.253 (±2 semitones, as the standard says) |
| RPN 0, bend range 12 | works: the same bend then gives +6 semitones (75.001) |
| MTS single-note tuning change, real time (`F0 7F dev 08 02`) | works **only on a channel that selects the tuning**: RPN 3 (tuning program) picks it, RPN 4 the bank. Without the selection the message is accepted and nothing changes. The retune is per key, any value to 0.006 cent |
| MTS scale/octave tuning, 1 byte (`08 08`) | works, per channel through the channel bitmap; ±64 cents per pitch class, 1 cent steps; repeats in every octave; needs no program select |
| MTS scale/octave tuning, 2 bytes (`08 09`) | works the same, ±100 cents per pitch class, 14-bit resolution (37.5 cents measured as 69.383) |
| Tuning plus bend | they add (a retune of +25 cents and a bend of +25 gave 69.506) |

What this means for the choice: Gervill takes a tuning **per channel**, so a retune does not
leak to the other channels (a note on a channel that did not select it stayed at 440.08 Hz),
which removes the objection to MTS in the table above. A tuning of twelve pitch classes per
octave (just, Pythagorean, meantone: any `.scl` of 12 notes) is one 2-byte octave message per
channel and costs no extra channel for chords. A scale that is not 12 per octave, or a note off
its pitch class, uses the single-note change (one message per key, with the RPN select once per
channel) or a bend.

### Fluidsynth, measured (phase 0, done)

The same fifteen cases as MIDI files (the sysex and controller messages written into the file),
rendered with FluidSynth 2.4.4 (`fluidsynth -F x.wav`, the system GM SoundFont) and read from the
spectrum. Differences are against an unbent A4, which this SoundFont sounds 3 cents flat.

| Message | Result |
|---|---|
| Bend, default range | works: a half-range bend is +0.99 semitone, a quarter +0.24 |
| RPN 0, range 12 | works: +5.95 semitones |
| MTS single-note (`08 02`) | same as Gervill: nothing until the channel selects the tuning with RPN 3 (RPN 4 bank), then +0.25 semitone; only on channels that selected it; other keys unchanged |
| MTS octave tuning 1 byte and 2 bytes (`08 08`, `08 09`) | work, per channel through the bitmap, in every octave (+0.25 and +0.37, for 25 and 37.5 cents) |
| Tuning plus bend | they add (+0.49 for 25 and 25 cents) |

So both synths behave alike for everything in this plan, and one implementation serves both.
Not measured: Fluidsynth fed live through the virtual ALSA port (the file path above runs the same
engine; live input is a different route into it), and any synth other than these two.

Which one applies is a setting (`:microtones :mts / :bend / :auto`), `:auto` picking MTS where
the output takes it. Both Gervill and Fluidsynth are measured above, and behave alike.

### 5. The tools that assume twelve

- Pitch classes, prime form, interval vector, `$[ … ]` sets: mod 12 becomes mod *n* of the
  tuning's size (12 stays the default).
- Scales and keys (`D.major`, `key-of`): a key stays a 12-note thing; a tuning is the way to
  write others. A scale from a `.scl` is a list of degrees, with the same `scale` operations.
- Printing: a fractional pitch must read back as itself, like everything mu prints (how a cents
  note is spelled is question 2).
- Importers (LilyPond, ABC, GUIDO): a LilyPond quarter-tone name (`cih`, `ceh`) or ABC's `^/`,
  `_/` is read as cents.

### 6. Order of work

0. **Verify the output.** Done for Gervill and Fluidsynth (above); live Fluidsynth through the ALSA port is the one gap.
1. The pitch as a fractional number: parse `c4+25`, print it back, transpose and compare it,
   write it to a MIDI file with bend. Tests at each step.
2. Tuning values: `.scl` and `.kbm` reading (with the spec's edge cases: comments with `!`, a
   ratio with no `/`, an `x` in a map), `edo`, `just`, the converters. Test against published
   Scala files (a few go in `dev-resources/fixtures/`).
3. The `:tuning` setting and the resolve step that gives a note its cents (done).
4. The engine: bend per channel (works everywhere), then MTS, then `:auto`.
5. The mod-*n* generalization of the pitch-class words; GUI (the Settings window follows the
   tctx by itself).
6. Importers; the course and the words reference.

## Risks

- **Polyphony** is the hard part: bend is per channel, MTS per key. Both have a cost the plan
  accepts and makes visible rather than hides.
- **Rounding.** A cents value held as a double drifts when added many times; keeping it as a
  ratio of cents, or rounding at the MTS step (0.006 cent), keeps `c4+25 +25 -50` equal to `c4`.
- **Relative pitch** (`c d e`) works by letter distance in 12 steps. A microtonal accidental
  has to be one of the letter's modifiers, not a step of its own, or the relative chain breaks.

## Decisions

1. **Output**: octave tuning (2-byte) for a tuning of twelve pitch classes, bend for individual
   notes and a few offsets, the single-note change for arbitrary pitches that sound together;
   Gervill and Fluidsynth behave alike, so one implementation serves both.
2. **First version**: the notation (`c%25`, `60.25`), printing, transposing, a MIDI file with
   bend, live playback by bend. Tunings (`.scl`, `.kbm`) and the single-note and octave messages
   come in step two.
3. **Rounding**: the fraction of a semitone is kept exact (a ratio) in the domain, rounded only
   when sent (bend ≈ 0.012 cent a step at ±2, MTS ≈ 0.006).
4. **Relative pitch**: a `%` offset applies to its own note only.
5. **Scales that are not 12 notes**: degrees only; no note names for other tunings.
6. **Pitch-class words** (`$[047]`, prime form, interval vector) stay mod 12; a microtonal pitch is
   read as its nearest semitone there, and a 24-tone set is an error until asked for.
7. **Bend range**: mu sends RPN 0 with ±2 semitones itself, on a channel before the first bend
   there and in a MIDI file, so the bend means the same live and in a file.
8. **Data**: `'[60.25 62]` is allowed, whole and fractional numbers mix in pitch data.
9. **Importers** (LilyPond `cih`/`ceh`, ABC `^/`/`_/`): later, read as `%50` / `%-50`.
10. **Degrees**: `S[ … ]` as above: numbers, 1-based, the scale named by context (the key's for
    now), out of range is an error.
11. **Tuning**: a table of twelve keys applied to the MIDI number at playback, starting on the key's
    tonic unless the setting names a start (section 3).

## Still open

- A synth without the MTS octave message plays tunings untuned: no switch to bend them there yet.
- Whether a word should make `S[ ]` notes from plain numbers (`'[1 3 5]`), for the algorithms.
