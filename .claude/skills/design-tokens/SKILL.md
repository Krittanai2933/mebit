---
name: design-tokens
description: Quick reference to the mebit/Mapboss design tokens (colors, type, radii, shadows) and where the full app design reference lives. Use when building any UI for mobile-signer-ffi's demo app, or any other screen/dashboard in this project that should look on-brand.
---

# mebit design tokens

Full screens/flows/product reasoning: `docs/design-notes.md`. Full token file: `design-reference/colors_and_type.css`. There are no logo files in the repo yet (`docs/04-open-items.md` item 106). This skill is just the cheat sheet.

## Core palette

The brand palette (Orbit Navy `#002B49`, Mercury Gold `#FFBD59`, and the rest) is in `docs/DESIGN.md`; the CSS variables are in `design-reference/colors_and_type.css`. Take values from those two files, and see `docs/04-open-items.md` items 107 and 108 for where they still disagree with Penpot.

## Type

The app uses Penpot's typefaces: **Noto Sans Thai** (OFL, Thai with Latin) for text and **Montserrat Bold** for the large Amount and Balance numbers. `--font-display`, `--font-body` and `--font-label` resolve to Noto Sans Thai, and `--font-amount` to Montserrat. The files are in `design-reference/fonts/`. Compose loads `Res.font.noto_sans_thai` through the theme and `Res.font.montserrat_bold` through `amountFontFamily()`. Thai carries substance; English is reserved for uppercase signposting labels.

## Radii & shadows

`--radius-lg` (24px, the same value as `--org-radius-card`) is the signature soft card corner, especially on dark surfaces. `--shadow-card` / `--shadow-soft` / `--shadow-float` give three elevation tiers — see `design-reference/colors_and_type.css` for exact values.

## Before building a new screen

1. Check the Penpot `Organize` page first. `docs/design-notes.md` maps its flows, so the screen you need may already exist as a board.
2. Take tokens from `Organize · Design System`, `docs/DESIGN.md` and `design-reference/colors_and_type.css`.
