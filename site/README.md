# AEM Job Manager site

Astro + Starlight site for the Operations Register landing page and the developer documentation portal, with a dedicated Notifications feature section on the home page.

## Source of truth

- `../docs/**/*.md` — canonical guides. Add or edit frontmatter there; the build imports the docs tree.
- `../CHANGELOG.md` — canonical changelog. The build splits the current line from the archive.
- `src/data/api-pages.json` — explicit manifest for splitting `docs/reference/api.md` into endpoint pages. Every H2 in `api.md` must be covered exactly once.
- `src/pages/index.astro` and `src/styles/` — landing page and the Operations Register visual system.

## Commands

```bash
npm install
npm run dev      # sync docs from ../docs, then start Astro dev server
npm run build    # sync docs, build, then run the internal link/anchor checker
npm run preview  # serve dist
npm run check:links
```

Generated directories (`src/content/docs`, `src/generated`, `public/raw`, `public/docs-assets`) are gitignored and recreated by `scripts/sync-docs.mjs`.

## Deploying under a subpath

The GitHub Pages workflow builds with:

```bash
SITE_BASE=/aem-job-manager/ SITE_URL=https://rohithv16.github.io npm run build
```

`SITE_BASE` must start and end with `/`. For a custom domain or root deployment, set `SITE_BASE=/`.

## Generated outputs

- `/docs/` hub, guides, API pages, changelog and changelog archive
- `/raw/docs/<route>.md` for Copy page / View as Markdown
- `/llms.txt` and `/llms-full.txt`
- `/docs-assets/` for the `.webp` diagrams, screenshots, console media and `ajm_filters.any` (`icon.svg` is copied to `src/assets/icon.svg` and `public/favicon.svg`; `banner@2x.png` becomes `public/og-banner.png`)
