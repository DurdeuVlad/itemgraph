# The ItemGraph wiki

Made for <https://durdeuvlad.github.io/itemgraph/>. A push to `main` that touches the wiki, or a new
release, builds and publishes it (`.github/workflows/wiki.yml`). A pull request only builds it.

## Build it on your computer

```
pip install -r wiki/requirements.txt
cd wiki
mkdocs serve
```

Then open <http://127.0.0.1:8000/itemgraph/>. You need the git tags: `git fetch --tags`.

The build stops on a dead link, a missing picture, a heading that does not exist, or an em dash.

## Where things are

| Path | What it is |
|---|---|
| `docs/` | the pages |
| `content/settings.yml` | the explanation of every setting. Names and defaults come from `docs/CONFIGURATION.md` of the newest release |
| `content/pictures/` | pictures made in Blender (`.webp`, 1280 by 720), for ideas a screenshot cannot show. `trail-hero.webp` replaces the picture on the front page. Real menus are real screenshots from `docs/promo/gallery` |
| `icons.py` | the small pictures of the trail, drawn as letters |
| `itemgraph_data.py` | reads the settings, draws trails and chat windows |
| `brand/`, `templates/` | the looks: the grey chest menu of the game, its slots and its chat |
| `shell/` | search, menu, page layout, checks. The same in the wikis of all Dwurdy mods |

## It describes the released version

Settings come from the newest `vX.Y.Z` tag. When a release adds a setting, the page shows it under "New
settings" with the text of the guide until `content/settings.yml` explains it. When a release removes
one, the build stops and names it. The other pages are written by hand: read the changelog and correct them at every
release. To preview the next version: `WIKI_REF=HEAD mkdocs serve`.

A trail keeps evidence and conclusions apart, like the mod: a solid line is a recorded step, a broken arc
is a conclusion. Do not draw a conclusion as a solid line.
