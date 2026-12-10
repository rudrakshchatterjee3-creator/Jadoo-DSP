# HearPrint: why it is hard to hear, and how to make it count

Research notes, 2026-12-09. Trigger: the user ran HearPrint and heard no
difference. Nothing here is built yet. Anything that changes the sound needs
the user's ears (CLAUDE.md rule 9).

## 1. Why the current HearPrint is nearly inaudible (from the code)

`audio/HearPrint.kt` is careful by design, and every safety step shrinks the result:

| Step | Effect on a typical result |
|---|---|
| Thresholds relative to the listener's own 500 Hz–2 kHz median | A listener with normal hearing ends near flat. That is correct, but it means "nothing to fix". |
| Strength 0.5 (half-gain rule) | A 6 dB difference becomes 3 dB. |
| Caps: +2 dB at 250/500 Hz, +6 dB elsewhere (+5 at 10 kHz, +4 at 12 kHz) | Larger differences are cut off. |
| 0.2/0.6/0.2 smoothing | A dip at one pitch loses about 40 % of its lift. |
| "Never darker": no cut from 1 kHz up, bass never lifted more than treble | Removes half the possible moves. |
| Static EQ (PreEQ) | The same lift on loud and quiet music. Loud music masks it; quiet details get no special help. |

Measurement noise is real, so the caution is not wrong: uncalibrated earbuds
showed a mean absolute error of 6.7 dB against an audiometer (Honor FlyPods
study, PMC8196774), and seal and position change the result.

## 2. What products people do notice do differently

- **Mimi** (Sony, Beyerdynamic, Skullcandy and others): a Békésy-style threshold
  test, plus a newer masked-threshold test. Processing is **multiband dynamics**,
  not a fixed EQ: patent US 10,455,335 parameterises a multiband dynamic
  processor from the test, and Mimi says it sets 100+ parameters. Users pick
  Softer / Recommended / Richer. Even so, TechCrunch could not hear it on one
  headphone model and heard it clearly on another.
- **Apple Headphone Accommodations:** "amplify soft sounds" at Slight / Moderate /
  Strong, plus a tone choice (Balanced, Vocal range, Brightness). Without an
  audiogram it uses A/B preference picks (Custom Audio Setup). Asymmetric ears
  are fitted to the better ear.
- **Hearing-aid science (WDRC):** soft sounds get the most gain and loud ones
  little, because a fixed boost that makes quiet sounds audible makes loud
  sounds too loud (loudness recruitment). Moderate evidence that WDRC improves
  audibility (PMC4111434 and related reviews). Caveat for music: some listeners
  prefer linear gain on recorded music to avoid pumping.
- **NAL-NL2:** for mild loss, listeners preferred about 3 dB less overall gain
  than the older formula; new users get 3 dB less than experienced ones. Gentle
  is the norm for mild loss.

The common thread: the noticeable products make **quiet detail** louder, let the
user pick a **strength they can hear**, and add a **preference** layer. JadOO
has the preference layer (Taste). It lacks the other two.

## 3. What JadOO's engine can do (DSP_SOP §1)

- PreEQ: static per-band gain. That is HearPrint today.
- MBC: per-band compressor with post-gain, RMS detection per ~21 ms block.
  A band with post-gain and compression above a knee is a "lift soft sounds,
  leave loud ones" stage: the same shape as WDRC, and the same thing
  `planBluetoothMbc` already does with its level-aware zones.
- Limits: MBC bands are shared with DBFB, Analog Bass, HDR, Exciter and Hi-Res
  (max 12); on wired the Analog Bass + DBFB layout is still an open item
  (CLAUDE.md rule 10). No cross-channel mixing, no look-ahead beyond the block.

## 4. Options

**A. Make the current curve audible and honest (EQ only, small, low risk)**
1. Strength choices like Apple/Mimi: Gentle (0.5, today) / Balanced (0.75) /
   Strong (1.0, caps raised to about +9 dB, 250/500 Hz to +4 dB).
2. A hold-to-compare button on the HearPrint card while music plays.
3. When the result is under about 1.5 dB everywhere, say so in plain words:
   "Your result is close to typical hearing, so HearPrint changes little."
   That turns "it does nothing" into a good result.

**B. Soft-detail lift (the real upgrade)**
HearPrint's lift moves from static EQ to level-aware gain: full lift on quiet
passages and details, fading out on loud ones. Bluetooth first, because its
zone plan already does level-aware boosts; wired after the MBC layout open
item is settled with the user. Re-voices the feature: needs ears.

**C. Better test (later)**
Mimi-style masked thresholds, or Apple-style A/B picks without a tone test.
Only worth it after A and B show the listener can hear the result.

## 5. Code we may learn from (JadOO is GPL-3.0)

- Tympan (hearing-aid library, MIT software per its OSHWA certification): WDRC
  and fitting code; usable with credit.
- openMHA (AGPL-3.0, with some MathWorks- and BSD-licensed parts): reference
  for multiband compression fitting. AGPL code mixed in would carry AGPL terms
  for that part. Learn from it; don't copy.
- UC San Diego Open Speech Platform: WDRC plus an A/B self-fitting web app; licence not checked.
- Mimi's processing is patented and closed: read the patent text for ideas only.

## 6. Sources

- Mimi FAQ and test notes: https://mimi.io/faq/products-and-solutions, https://mimi.io/blog/how-to-interpret-your-hearing-test-results-mt-test-for-sound-personalization
- Mimi patent: https://uspto.report/patent/grant/10455335
- TechCrunch review of Mimi: https://techcrunch.com/?p=2232366
- Apple Headphone Accommodations: https://support.apple.com/HT211218
- NAL-NL2: https://pmc.ncbi.nlm.nih.gov/articles/PMC4627149, https://pmc.ncbi.nlm.nih.gov/articles/PMC4040825
- Recruitment and WDRC: https://pmc.ncbi.nlm.nih.gov/articles/PMC4111434, https://pmc.ncbi.nlm.nih.gov/articles/PMC3742005
- Smartphone audiometry accuracy: https://pmc.ncbi.nlm.nih.gov/articles/PMC8196774, https://pmc.ncbi.nlm.nih.gov/articles/PMC7201107
- Licences: https://arxiv.org/pdf/2103.02313 (openMHA), https://certification.oshwa.org/us002660.html (Tympan)
