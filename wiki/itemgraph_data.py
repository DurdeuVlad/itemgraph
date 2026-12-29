"""Everything the wiki takes from ItemGraph itself.

The settings come from docs/CONFIGURATION.md of the newest released version
(the git tag), never from the working tree, so the wiki does not describe
something that nobody can download yet. Set WIKI_REF to build another version.
"""
import html
import re
import sys
from pathlib import Path

import yaml
from PIL import Image

sys.path[:0] = [str(Path(__file__).parent), str(Path(__file__).parent / "shell")]
import icons  # noqa: E402
from base import Base, png  # noqa: E402

E = html.escape
SETTINGS = "docs/CONFIGURATION.md"
LABELS = ("OBSERVED", "INFERRED", "AMBIGUOUS", "UNRESOLVED")


def cells(line):
    return [c.strip().replace("\\|", "|") for c in re.split(r"(?<!\\)\|", line.strip())[1:-1]]


def plain(markdown):
    """One table cell as HTML: links lose their target, `x` becomes code."""
    text = E(re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", markdown), quote=False)
    return re.sub(r"`([^`]+)`", r"<code>\1</code>", text)


class Wiki(Base):
    ARCHIVE = [SETTINGS]
    LOGO = "common/src/main/resources/itemgraph_icon.png"

    def __init__(self, root):
        super().__init__(root)
        self.settings = self.read_settings()
        self.words = yaml.safe_load((self.root / "content/settings.yml").read_text("utf-8"))
        gone = [k for g in self.words.values() for k in g["keys"] if k not in self.settings]
        if gone:
            raise SystemExit(f"content/settings.yml names settings that {self.ref} does not have: "
                             + ", ".join(gone))

    def read_settings(self):
        """All setting tables of the guide, by NeoForge name."""
        out, head = {}, None
        for line in self.tree[SETTINGS].decode("utf-8").splitlines():
            if not line.startswith("|"):
                head = None
                continue
            row = cells(line)
            if head is None:
                head = row
            elif set(row[0]) <= set("-: "):
                continue
            elif head[0] in ("Switch", "List"):
                out[row[0].strip("`")] = {
                    "fabric": row[1], "default": row[2] if head[0] == "Switch" else "empty",
                    "text": row[3] if head[0] == "Switch" else row[2],
                    "values": "`true` or `false`" if head[0] == "Switch" else row[3],
                    "reload": "At once by command"}
            elif len(head) == 6 and head[1] == "NeoForge TOML path":
                key = re.match(r"`([^`]+)`", row[1])[1]
                kind, _, default = row[3].partition(" / ")
                out[key] = {"fabric": row[2], "default": default, "text": row[0],
                            "values": row[4], "reload": row[5],
                            "database": "database file" in row[1]}
        return out

    # ---- macros --------------------------------------------------------

    def m_settings(self, link, group):
        """The settings of one group: own words from content/settings.yml, numbers from the release."""
        out = []
        for key, text in self.words[group]["keys"].items():
            s = self.settings[key]
            meta = [f"Default: {plain(s['default'])}", f"Fabric: {plain(s['fabric'])}"]
            meta.append("Works at once with <code>/ig config</code>"
                        if s["reload"].startswith("At once") else E(s["reload"].replace("Restart", "Needs a restart")))
            anchor = key.replace(".", "-").replace("_", "-")
            out.append(f'<div class="setting"><h3 id="{anchor}"><code>{key}</code></h3><p>{plain(text)}</p>'
                       f'<p class="meta">{"<br>".join(meta)}</p></div>')
        return "\n".join(out)

    def m_check_settings(self, link):
        """Fails when the release has a setting that no group explains."""
        known = {k for g in self.words.values() for k in g["keys"]}
        missing = [k for k in self.settings if k not in known]
        if not missing:
            return ""
        rows = "".join(f'<div class="setting"><h3><code>{k}</code></h3><p>{plain(self.settings[k]["text"])}. '
                       f'{plain(self.settings[k]["values"])}</p></div>' for k in missing)
        print("WARNING content/settings.yml does not explain:", ", ".join(missing))
        return f"<h2 id=\"new-settings\">New settings</h2>{rows}"

    def m_label(self, link, name):
        return f'<span class="label {name.lower()}">{name}</span>'

    def m_chat(self, link, command, *lines):
        """A command and its answer, coloured like the chat."""
        out = [f'<div class="cmd">{E(command)}</div>'] if command else []
        for line in lines:
            text = E(line, quote=False)
            text = re.sub(r"\[inferred[^\]]*\]|\[INFERRED[^\]]*\]", r'<i class="inferred">\g<0></i>', text)
            text = re.sub(r"\[ambiguous\]", r'<i class="ambiguous">\g<0></i>', text)
            text = re.sub(r"\[partly unknown\]", r'<i class="unknown">\g<0></i>', text)
            text = re.sub(r"\[-?\d+ -?\d+ -?\d+\]", r"<u>\g<0></u>", text)
            out.append(f"<div>{text}</div>")
        return f'<div class="chat">{"".join(out)}</div>'

    def m_trail(self, link, *steps):
        """Slots joined by lines, each a recorded step. A step is (icon, name, text). A fourth
        part such as "from Bob" draws the broken arc of a conclusion over the last two lines."""
        out = []
        for icon, name, text, *arc in steps:
            how = ' class="arc"' if arc else ""
            why = f"<em>{E(arc[0])}</em>" if arc else ""
            out.append(f'<li{how}><div class="slot"><img class="px" src="{link(f"icons/{icon}.png")}" '
                       f'width="48" height="48" alt=""></div>'
                       f"<div><b>{E(name)}</b><span>{E(text)}</span>{why}</div></li>")
        return f'<ol class="trail">{"".join(out)}</ol>'

    def home_trail(self):
        return self.m_trail(lambda p: p,
                            ("chest", "Your chest", "-153 64 291"),
                            ("bob", "Bob", "took it out"),
                            ("ground", "The ground", "Bob threw it"),
                            ("alice", "Alice", "picked it up", "from Bob"),
                            ("nether", "The ground", "she dropped it"),
                            ("leo", "Leo", "picked it up", "from Alice"),
                            ("chest", "A chest", "Leo put it in"),
                            ("hopper", "Below it", "hoppers moved it down"))

    def hero(self):
        own = self.root / "content/pictures/trail-hero.webp"
        return "pictures/trail-hero.webp" if own.exists() else "shots/01-stolen.webp"

    def files(self):
        out = super().files()
        for name in icons.ART:
            out[f"icons/{name}.png"] = png(icons.draw(name))
        return out
