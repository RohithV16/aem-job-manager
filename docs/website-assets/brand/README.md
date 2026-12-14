# Brand assets

One mark, one banner, one component icon. All three are hand-authored SVG — no exported design
tool output, no embedded raster, no external font. Text in the banner uses the system sans and mono
stacks the console already ships, so it renders identically in a browser and in ImageMagick.

| File | What it is | Where it is used |
|---|---|---|
| `icon.svg` | The mark, `viewBox="0 0 40 40"`, glyph inside 4–36, a #101828 tile with #84adff on the active queue row | `site/index.html` favicon (`site/assets/icon.svg` is a copy), `ui.frontend/src/assets/icon.svg` (a copy bundled into the console clientlib: rail avatar, loading tile, tab favicon), README and docs; scales from 16 px to any size |
| `cq-icon.svg` | The AEM **component icon**: `viewBox="0 0 20 20"`, full-canvas `#707070` plate, pictogram only (no text), glyph inside 2–18 | `ui.apps/.../components/dashboard/cq:icon.svg` — rendered by the component browser and the policy dialogs at 20 px |
| `banner.svg` | `viewBox="0 0 1280 640"`: breadcrumb strip, mark, wordmark, one-liner, mono chip, and a state→bucket legend | Source for the PNGs; scales losslessly |
| `banner.png` / `banner@2x.png` | 1280×640 and 2560×1280 rasters of `banner.svg` | `banner@2x.png` sits at the top of the README (GitHub social preview also reads it) |
| `icons.html` | One self-contained page: all ten directions at 16/20/40 px on white, `#707070` and `#0b0e14`, plus their component icons at 20 px — every mark inlined as an SVG `<symbol>` | Open it directly; no server or sibling assets needed. Downloads each direction's SVG |

## Where AEM shows it

| Surface | What renders | How |
|---|---|---|
| Tools → General → Job Manager (Coral shell nav) | CoralUI `viewList` glyph | nav item `icon="viewList"` in `apps/cq/core/content/nav/tools/general/aem-job-manager` — that property only accepts CoralUI icon names, so the custom SVG cannot be used here |
| Component browser / policy dialogs | `cq:icon.svg` at 20 px on the grey plate | `cq:icon.svg` as an `nt:file` under the dashboard component (Adobe's SVG rule: 20×20, `#707070` background, no text) |
| Console rail avatar, loading tile | `icon.svg` at 26 and 32 px | `ui.frontend/src/assets/icon.svg` bundled by Vite; the same asset is inlined or served under `/etc.clientlibs` |
| Console browser tab | `icon.svg` as the favicon | `main.tsx` replaces Granite's `favicon.ico` link with the bundled asset as soon as the bundle runs |

## What the mark is

Three queue rows with the middle row accented and one solid advance arrow: *a job queue, and one
step forward on it*. That is the product's claim — visibility, then a gated action — and it survives
the two environments that actually matter:

- at **20 px on `#707070`** (the AEM component browser): three 2 px rows, 3 px gaps and the arrow land
  on whole pixels; the accent row is `#c7d7fe` at 3.44:1 and the white rows at 4.95:1. `#175cd3`
  measures 1.21:1 on that grey and is deliberately *not* used in `cq-icon.svg`.
- at **16 px** in a tab strip or a favicon: the rows still separate; nothing thinner than 2 units
  carries meaning.

## The banner's claims

Every label is a statement the code makes: `ACTIVE`/`ERROR`/`GIVEN_UP`/`DROPPED` are the raw
`JobState` values the servlet exposes as `slingState`, and `in progress` / `execution failed` /
`retries exhausted` / `no consumer` are the buckets they normalise to. There are **no figures** in
the banner on purpose — a number in a shipped image goes stale and nothing fails when it does.
`Tools > Operations > Jobs` is the real navigation path (`/apps/cq/core/content/nav/tools/general`).

## Changing direction

Ten directions were drawn for this pack (monogram, queue gates, terminal, blueprint, isometric,
control room, Swiss, modern SaaS, line art, AEM native); the sources live in the session scratch
directory under `ajm-brand/candidates/`, one folder per direction, each with `icon.svg`,
`cq-icon.svg`, `banner.svg`, rendered PNGs and a `NOTES.md`. To adopt another direction:

```bash
C=<candidate dir>
cp "$C/icon.svg"      docs/website-assets/brand/icon.svg
cp "$C/icon.svg"      site/assets/icon.svg
cp "$C/cq-icon.svg"   docs/website-assets/brand/cq-icon.svg
cp "$C/cq-icon.svg"   "ui.apps/src/main/content/jcr_root/apps/aem-job-manager/components/dashboard/cq:icon.svg"
cp "$C/banner.svg"    docs/website-assets/brand/banner.svg
# then re-render banner.png and banner@2x.png at 1280×640 (1×) and 2560×1280 (2×)
```

The site masthead inlines the same glyph as an 18 px SVG painting `currentColor`, so it inverts with
the theme without a second asset; that is the one place a direction swap also needs a hand edit
(`site/index.html`, two `.brand__mark` spans).

## Constraints this pack obeys

- No text inside `icon.svg` or `cq-icon.svg` — pictogram only.
- No `<image>`, `<script>`, `<style>` or external `href` in any of the three SVGs; they render in
  `<img>`, in a favicon slot, and after FileVault has turned `cq:icon.svg` into an `nt:file`.
- Banner text is real `<text>`, ≥12 px at 1×, ≥4.5:1 against its own surface.
- Apache-2.0, like the rest of the repository.
