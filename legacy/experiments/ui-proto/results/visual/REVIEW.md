# Visual gate — 2026-12-19

Compared the supplied 1920×1080 home and details screenshots with mockup-home.png and mockup-details.png. Synthetic poster text can duplicate the overlaid caption and is not counted as a defect. Static images cannot establish animation timing, exact scale or the presence of a shadow where it blends into the dark background; ✓ below means visually consistent, not a runtime verification.

| Effect | Compose | Web | Flutter |
| --- | --- | --- | --- |
| Right backdrop behind rail and rows | ✓ visible right, fades left | ✓ visible right, fades left | ✓ visible right, fades left |
| Left scrim | ✓ darkens left | ✓ darkens left | ✓ darkens left |
| Bottom scrim | ✓ fades to dark | ✓ fades to dark | ✓ fades to dark |
| Rail scrim | ✓ dark rail area | ✓ dark rail area | ✓ dark rail area |
| Rows overlap backdrop zone | ✓ first row over fading area | ✓ first row over fading area | ✓ first row over fading area |
| Row title one line, uncovered | ✓ visible | ✓ visible | ✓ visible |
| Caption and bottom gradient on cards | ✓ visible cards | ✓ visible cards | ✓ visible cards |
| Focus ring, shadow, scale 1.1 | ✗ ring clipped at left and bottom; shadow/scale not reliably verifiable | ✗ ring clipped at bottom; shadow/scale not reliably verifiable | ✓ ring visible; shadow/scale not reliably verifiable |
| Plasma P logo | ✗ absent | ✓ colored mark | ✗ plain letter P, not the Plasma mark |
| Details full-bleed backdrop and scrims | ✓ visible right with fading | ✓ visible right with fading | ✓ visible right with fading |

Verdicts: **Compose fails** (missing logo and clipped focus ring); **Web fails** (clipped focus ring); **Flutter fails** (plain P instead of the Plasma logo). The screenshots show broadly similar dark backdrop composition, but cannot prove the gradient layers independently or establish animation, exact scale and shadow. Expanded rail, crossfade and player effects were not captured in the supplied pairs. Per the gate, no TV measurements were attempted.

## Coordinator waiver — 2026-12-19

The coordinator authorizes the TV measurements despite the known missing/plain Plasma logo and the clipped focus rings, judging these cosmetic defects immaterial to compositing load. The coordinator accepts the heavy effects for this comparison; the static-image limitations above remain applicable. The defects remain open and the original observations are retained.
