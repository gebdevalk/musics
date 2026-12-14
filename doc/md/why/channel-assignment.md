# One channel per part (plan, not built)

![One channel per part: what a part does before each note](channel-plan.svg)

## The problem

A MIDI port has 15 channels for pitched sound. Every controller, the bend and the tuning are set
per channel. Today parts whose settings are equal share a channel, so each setting `mu` learns to
send is one more way to split them, and a swell or a pedal would need rules of its own.

## The rule

A **part** is a voice layer (`[path layer]`): a voice, or one of its instruments (`!i:40,73`) or
bend groups (`c%25`). It takes a free channel at its first note and keeps it until it ends. Being
alone there, it sends what differs before a note and nothing else is decided.

Only when no channel is free do parts share, as today's equal timbres do.

## Before each note

1. I have a channel to myself: send what differs, play.
2. I share one that carries my settings: play.
3. A channel is free: take it, send everything. A part that was sharing gets its own this way.
4. Another channel carries my settings: share it.
5. Another channel has my instrument: share it and play with its settings. Said once.
6. None: the note is dropped, as now.

A shared channel is never changed: a part whose settings change leaves it (3 to 6).

The free channel taken is the one free the **longest**, so that a note still fading keeps its
settings. Held keys are counted per channel (`release-pitches!`), so sharing stays safe.

## What follows

- A new setting is one more controller to send. No keys to design, no order to give way in.
- A swell, a moving bend, portamento or a pedal on the synth works for any part with a channel to
  itself. A part sharing one does without.
- Nothing is lost against today with more than 15 parts: parts with equal settings share either way.
- MIDI files and FluidSynth go by the same rule, with their 15 channels.

## Steps

1. The rule in `musics.midi.channels`, longest-free reuse included. The pool tests that expect two
   equal parts on one channel change.
2. Chorus, as the first new setting. Measure that Gervill and FluidSynth answer to it, and to
   attack, release, brightness and vibrato, before adding those.
3. The swell.
4. A second Gervill, only if a piece runs out: 30 channels, about 98 MB more with a shared
   soundfont, 1 to 2 % of a core, no drift between the two clocks over 100 s. Not measured:
   whether a note sent to both sounds at the same moment.

## Open

- How a swell is written. `cresc` sets a velocity per note, so it cannot mean this.
- Sending values during a note: neither the engine nor render has an action for it.
- The keyboard passed through from MIDI in is on channel 0, which the pool also hands out.

## Decided against

- **A compound key with an order in which settings give way:** more machinery, for a full pool only.
- **Channels set up in advance as places** (pan and reverb fixed): settings are rounded to the
  places or channels stand idle, and the list is one more thing to write. It would keep fading
  notes in place, and can be added later for that.
