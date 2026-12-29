#!/usr/bin/env python3
"""Generates the earlier ItemGraph logo (until 2026-12-28; the current one is a
Blender render, so running this would bring the old picture back): three chests joined in a triangle graph, with a diamond.

The art is a 32x32 pixel grid, scaled with nearest-neighbour only. This is the
logo on CurseForge and the icon in the mod list. Edit this script and rerun it;
do not edit the PNG files by hand.

Usage: python3 docs/branding/generate_logo.py
"""
import math
import os

from PIL import Image, ImageDraw

SIZE = 32
WOOD = ("#3a230f", "#5c3a1b", "#87582a", "#ad7a3d")
DARK_WOOD = ("#24160b", "#3b2613", "#55381d", "#71502b")


def rgba(value):
    value = value.lstrip("#")
    return tuple(int(value[i:i + 2], 16) for i in (0, 2, 4)) + (255,)


def layer():
    return Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))


def paste(image, top, outline):
    """Composites a layer with a one-pixel outline around its opaque pixels."""
    source = top.load()
    border = layer()
    target = border.load()
    for y in range(SIZE):
        for x in range(SIZE):
            neighbours = ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1))
            if source[x, y][3] == 0 and any(
                    0 <= a < SIZE and 0 <= b < SIZE and source[a, b][3] > 0 for a, b in neighbours):
                target[x, y] = rgba(outline)
    image.alpha_composite(border)
    image.alpha_composite(top)


def background(image, inner="#1f4f5a", outer="#081417", radius=24, steps=5):
    pixels = image.load()
    a, b = rgba(inner), rgba(outer)
    for y in range(SIZE):
        for x in range(SIZE):
            t = min(1, math.hypot(x + .5 - 16, y + .5 - 16) / radius)
            t = round(t * steps) / steps
            pixels[x, y] = tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(3)) + (255,)


def edge(image, start, end):
    line = layer()
    ImageDraw.Draw(line).line([start, end], fill=rgba("#ffd166"), width=3)
    paste(image, line, "#05060a")


def chest(image, left, top, width=8, height=7):
    material = {}
    for y in range(top, top + height):
        for x in range(left, left + width):
            material[x, y] = DARK_WOOD if y == top + 3 else WOOD
    rim = {p for p in material if any(
        n not in material for n in ((p[0] + 1, p[1]), (p[0] - 1, p[1]), (p[0], p[1] + 1), (p[0], p[1] - 1)))}
    body = layer()
    for (x, y), ramp in material.items():
        def differs(a, b):
            return material.get((a, b)) is not ramp or (a, b) in rim
        up, left_side = differs(x, y - 1), differs(x - 1, y)
        down, right_side = differs(x, y + 1), differs(x + 1, y)
        if (x, y) in rim:
            lower_right = (x + 1, y) not in material or (x, y + 1) not in material
            shade = 0 if lower_right else 1
        elif (up or left_side) and not (down or right_side):
            shade = 3
        elif (down or right_side) and not (up or left_side):
            shade = 1
        else:
            shade = 2
        body.putpixel((x, y), rgba(ramp[shade]))
    paste(image, body, "#140c05")
    lock = left + width // 2
    for x, y, colour in ((lock - 1, 3, "#fff08a"), (lock, 3, "#e2b738"),
                         (lock - 1, 4, "#bb861b"), (lock, 4, "#83570f")):
        image.putpixel((x, top + y), rgba(colour))


def diamond(image, left, top):
    colours = {"A": "#4fd0c9", "B": "#4fd0c9", "b": "#b3fff4", "a": "#1e979c"}
    gem = layer()
    for y, row in enumerate((".AAA.", "AbbbA", ".aBa.", "..a..")):
        for x, code in enumerate(row):
            if code != ".":
                gem.putpixel((left + x, top + y), rgba(colours[code]))
    paste(image, gem, "#062226")


def logo():
    image = Image.new("RGBA", (SIZE, SIZE), rgba("#000000"))
    background(image)
    edge(image, (16, 6), (6, 26))
    edge(image, (16, 6), (26, 26))
    edge(image, (6, 27), (26, 27))
    chest(image, 12, 1)
    chest(image, 1, 23)
    chest(image, 23, 23)
    diamond(image, 19, 13)
    return image.convert("RGB")


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    repo = os.path.dirname(os.path.dirname(here))
    art = logo()
    for path, size in (
            (os.path.join(repo, "common", "src", "main", "resources", "itemgraph_icon.png"), 256),
            (os.path.join(here, "curseforge_avatar_512.png"), 512),
            (os.path.join(here, "curseforge_avatar_1024.png"), 1024)):
        art.resize((size, size), Image.NEAREST).save(path)


if __name__ == "__main__":
    main()
