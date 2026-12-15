# One channel per part (steps 1 to 3 built)

![One channel per part: what a part does before each note](channel-plan.svg)

## The problem

A MIDI port has 15 channels for pitched sound, one of which the keyboard takes. Every controller, the bend and the tuning are set
per channel. Where parts with equal settings share a channel, each setting `mu` learns to
send is one more way to split them, and a swell or a pedal would need rules of its own.

## The rule

A **part** is a voice layer (`[path layer]`): a voice, or one of its instruments (`!i:40,73`) or
bend groups (`c%25`). It takes a free channel at its first note and keeps it until it ends. Being
alone there, it sends what differs before a note and nothing else is decided.

Only when no channel is free do parts share.

## Before each note

1. I have a channel to myself: send what differs, play.
2. I share one that carries my settings: play.
3. A channel is free: take it, send everything. A part that has to change, or plays with
   another's settings, gets its own this way; one sharing equal settings stays.
4. Another channel carries my settings: share it.
5. Another channel has my instrument: share it and play with its settings, one tuned and bent as
   I am before any other. Said once.
6. None: the note is dropped, as now.

A shared channel is never changed: a part whose settings change leaves it (3 to 6).

The free channel taken is the one free the **longest**, so that a note still fading keeps its
settings. Held keys are counted per channel (`release-pitches!`), so sharing stays safe.

## What follows

- A new setting is one more controller to send. No keys to design, no order to give way in.
- A swell, a moving bend, portamento or a pedal on the synth works for any part with a channel to
  itself. A part sharing one does without.
- Parts beyond the 14th lose nothing when their settings are equal: they share.
- MIDI files and FluidSynth go by the same rule, with their 14 channels.

## Steps

1. **Built.** The rule in `musics.midi.channels`, longest-free reuse included, and channel 0 left
   to the keyboard passed through from MIDI in: 14 channels for parts.
2. **Built.** Chorus (`!Chorus:`, controller 93), the first new setting; both synths answer to it.
   Vibrato
   (`!Vibrato:`, controller 1) likewise. Brightness, attack, release, decay and resonance
   (71 to 75) change the sound on Gervill and not at all on FluidSynth: not added.
3. **Built.** The swell, two ways: `!Expression:` (controller 11), a setting followed while notes
   sound, and `\swell` on a note. `resolve` gives each note its values (`:moving`, one every 30 ms
   where they change); the engine queues them, render writes them; `move-control` sends them only on
   a channel the part has to itself.
4. A second Gervill, only if a piece runs out: 29 channels for parts, about 98 MB more with a shared
   soundfont, 1 to 2 % of a core, no drift between the two clocks over 100 s. Not measured:
   whether a note sent to both sounds at the same moment.

## Decided against

- **A compound key with an order in which settings give way:** more machinery, for a full pool only.
- **Channels set up in advance as places** (pan and reverb fixed): settings are rounded to the
  places or channels stand idle, and the list is one more thing to write. It would keep fading
  notes in place, and can be added later for that.
