# Motion

The console moves for three reasons only: to say **what changed**, **where you came from** and
**is it working**. Anything else is decoration and does not belong here.

All motion is CSS or the Web Animations API. **No motion library is allowed** — not
`framer-motion`, not GSAP, not `motion`. A clientlib is served through the AEM CDN and a
`style-src` CSP blocks `<style>` injection from JS; both facts point the same way: keyframes live in
`ui.frontend/src/styles.css`, the clientlib ships them, and the browser does the work. Adding a
dependency to `ui.frontend/package.json` for animation is out of scope by policy (see
`docs/plans/README.md`, rule 8, and roadmap rule "Motion is CSS/WAAPI only").

---

## Token scale

Declared on `.ajm-shell` in `styles.css`; `.ajm-shell--dark` overrides colour only, so both themes
share one scale. Nothing may hard-code a duration or an easing.

| Token | Value | Use |
|---|---|---|
| `--ajm-t-fast` | `90ms` | colour/background changes, focus rings, micro-feedback |
| `--ajm-t-base` | `160ms` | the default: an element entering or leaving, a chip appearing |
| `--ajm-t-slow` | `240ms` | the largest surface move (a panel, progress interpolation) |
| `--ajm-t-flash` | `240ms` | the one-shot tint on a row whose state changed (F4.4) |
| `--ajm-ease` | `cubic-bezier(0.2, 0, 0, 1)` | enter / move: fast out, long settle |
| `--ajm-ease-out` | `cubic-bezier(0.4, 0, 1, 1)` | exit: leaves quickly, no bounce |
| `--ajm-t-pulse` | `1600ms` | the reduced-motion "working" pulse |
| `--ajm-t-spin` | `900ms` | continuous spinner rotation |
| `--ajm-t-shimmer` | `1400ms` | the loading skeleton sweep |

The last three are affordance rhythms, not transitions: they describe a state that is *ongoing*, so
they are slower than any single state change and are never used for enter/exit.

### Distances

| Token | Value | Use |
|---|---|---|
| `--ajm-d-1` | `2px` | the smallest travel: a chip settling, a 1 px overshoot |
| `--ajm-d-2` | `6px` | the default travel: a row appearing, a toast entering |
| `--ajm-d-3` | `12px` | the largest travel: a panel edge |

`90 / 160 / 240` is the whole scale. If a new animation feels like it needs `400ms`, it is probably
two `240ms` steps, or it is decoration.

### The budget

**No state transition may declare more than `240ms`.** That is `MOTION_BUDGET_MS` in
`src/lib/motion.ts`, and it is enforced, not documented into existence:

- `src/test/motion-budget.test.ts` reads `styles.css`, resolves every `--ajm-t-*` token and fails if a
  transition token is above `240ms`; it also fails on a raw `ms`/`s` value in any `animation:` or
  `transition:` declaration (only `0s`, the off/reduce switch, is allowed).
- `assertMotionBudget(ms, name)` is the JavaScript twin: `JobTable` and `Toast` call it for the
  durations they hand to the DOM, and it runs at module load in development.
- The same test asserts `canAnimate()` is `false` for `data-motion="subtle"`, `data-motion="off"` and
  `prefers-reduced-motion: reduce`, so "an animation ran with motion off" fails a test rather than
  needing an eye.

The three affordance rhythms (`--ajm-t-pulse`, `--ajm-t-spin`, `--ajm-t-shimmer`) and the one-shot
state tint are exempt by name: they describe a state that is *ongoing* or an event that must be
noticed once, not a transition between two states. Everything else is bounded by the ceiling.

---

## The three levels

| Level | What it means | What you see |
|---|---|---|
| `full` (default) | the whole grammar | spinner, skeleton shimmer, toast enter, and every F4.2–F4.8 animation |
| `subtle` | no entrance/exit motion | the spinner and the skeleton shimmer stay (they are status, not decoration); toasts and other enter/exit animations snap in |
| `off` | completely static | nothing animates or transitions; under OS reduced motion only, loading affordances still pulse |

`off` does not mean "broken": the refresh button is still disabled while refreshing, the skeleton is
still visible, and every value still updates. It means "do not move without me asking".

### Where the preference is stored and how it resolves

Requested level, highest precedence first:

1. `localStorage` under the shared key `aem.jobmanager.motion` (`{v:1,value:"off"|"subtle"|"full"}`),
   which every console on the origin shares.
2. `localStorage` under the instance-scoped key `ajm.<instanceId>.motion`, using `meta.instanceId`.
   Two dashboards on the same origin do not share this one; it is the key older builds wrote, so it
   is still read when the shared key is absent.
3. `full`.

A `?motion=` in the URL is **not** resolved live: a link carrying it is adopted once at startup into
the shared key and then stripped from the address bar, so an old runbook link still works but the
URL never becomes the source of truth. Filters are treated the same way — only `?job=` stays.

The **effective** level is then computed:

```
effective = osReduce && requested !== 'off' ? 'subtle' : requested
```

### The OS wins

If `prefers-reduced-motion: reduce` is active, the effective motion is **at most `subtle`**,
regardless of what the user picked or what is stored. An OS setting is an accessibility statement
about the person using the device, so it outranks a per-site preference. `off` is already below
`subtle` and therefore stays `off`.

This is enforced twice, on purpose:

- `src/lib/motion.ts` (`resolveEffectiveMotion`) clamps the value before it reaches the DOM;
- `styles.css` repeats the clamp under `@media (prefers-reduced-motion: reduce)`, so the CSS is
  honest even if the script fails to load.

The header control keeps showing the user's *choice* as pressed, and a screen-reader-only note plus
a tooltip explain that the OS is currently capping it.

The resolved value lands on the shell as `data-motion="full|subtle|off"` — one attribute, no
per-component state, so a component never needs to know about the preference.

### The control

`ui.frontend/src/components/Header.tsx` renders a three-button segmented group (`role="group"`,
`aria-label="Motion"`, each button `aria-pressed`) as the last item in the header actions — after
refresh, auto-refresh and theme. It is a preference, not a workflow action: it must remain
keyboard-reachable, but it does not sit in the tab row or next to the job actions. Changing it
persists to `localStorage` and takes effect immediately. It is **not** mirrored into the URL: the
address bar carries the open job only, so a per-browser preference never ends up in a shared link.

---

## The gate

Decorative motion is declared **only** inside:

```css
@media (prefers-reduced-motion: no-preference) {
  /* animations */
}
```

There is no blanket `@media (prefers-reduced-motion: reduce) { * { animation-duration: .01ms } }`
rule. That pattern freezes the spinner into a static glyph, so a reduced-motion user loses the
"working" signal entirely. Instead, reduced motion gets its own block that zeroes transitions and
replaces the loading affordances with an opacity pulse:

```css
@media (prefers-reduced-motion: reduce) {
  .ajm-shell .ajm-spin,
  .ajm-shell .ajm-icon-button--spin svg,
  .ajm-shell .ajm-skeleton span {
    animation: ajm-pulse var(--ajm-t-pulse) var(--ajm-ease-out) infinite !important;
  }
}
```

One pulse, no rotation, no travel. It reads as activity without motion.

---

## Adding a new animation

1. **Put it in the gate.** Declare the keyframes anywhere at the top level (they are inert until
   used), but the rule that applies them goes inside `@media (prefers-reduced-motion: no-preference)`.
2. **Use a token.** `var(--ajm-t-base)` / `var(--ajm-t-fast)` / `var(--ajm-t-slow)` and
   `var(--ajm-ease)` (enter) or `var(--ajm-ease-out)` (exit). No literal `ms`/`s` values.
3. **Respect the levels.** If it is an entrance or exit, `off` and `subtle` must both suppress it —
   add the selector to the `[data-motion='subtle']` / `[data-motion='off']` rules. The blanket
   `[data-motion='off'] *` rule catches anything you forget, but write it explicitly so the intent
   is readable.
4. **Never animate a layout property.** `transform`, `opacity`, `filter` and `background-position`
   only. `width`, `height`, `top` and `left` thrash layout in a virtualized table.
5. **Never animate the shell root.** The clientlib loads inside the Granite page, so an entrance
   animation on `.ajm-shell` fires on every page load.
6. **One-shot JS animations** use WAAPI (`element.animate(...)`), then `commitStyles()` + `cancel()`
   so the object does not accumulate. Cancel on unmount. Check the effective level before animating
   — read `document.querySelector('.ajm-shell')?.getAttribute('data-motion')`, do not re-read
   `localStorage`.
7. **No `!important`** except in the reduced-motion override block.
8. **Test it** with DevTools "Emulate CSS prefers-reduced-motion: reduce", with `?motion=off` and
   with `?motion=subtle` before calling it done.

---

## Delivered motion (F4.2–F4.4, F4.6–F4.7)

| Feature | Uses |
|---|---|
| changed-since-poll row pulse (F4.4) | `--ajm-t-flash`, applied inside the gate, skipped when `data-motion` is not `full`, and capped so a batch of more than 12 changes does not strobe |
| F4.3 — progress interpolation | `var(--ajm-t-slow)` is too short for a 420 ms WAAPI curve, so it defines `--ajm-t-progress` locally on the progress element; the warning pulse uses `--ajm-t-base` and the queued sweep reuses `--ajm-t-pulse`; all of it reads `data-motion` |
| F4.4 — overlay enter/exit | `--ajm-t-base` in / `--ajm-t-fast` out with `--ajm-ease-out`, inside `@starting-style` under the gate |

Anything added later that does not appear in the gate, or that hard-codes a duration, is a bug
against this document.
