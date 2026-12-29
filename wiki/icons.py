"""The small pictures of the trail, 16 by 16, drawn here. One letter is one pixel."""
from PIL import Image

INK = {".": (0, 0, 0, 0)}
INK.update({k: tuple(int(v[i:i + 2], 16) for i in (0, 2, 4)) + (255,) for k, v in {
    "k": "1d1a14", "b": "8a5a23", "o": "b9802f", "y": "d6a045", "s": "d8dde0", "g": "8a9094",
    "G": "5f9e3a", "D": "7a5434", "d": "5f4027", "L": "79bd4c",
    "h": "3c4460", "H": "2a3047", "f": "d9a27c", "w": "ffffff", "e": "2b2b2b", "r": "b3262b", "R": "831a20",
    "a": "c0692b", "A": "9a4f1f", "n": "e8b48f", "p": "4f8a4a", "l": "e2c25a", "q": "b99a3a", "u": "3b62b5",
    "m": "4c4c50", "M": "35353a", "x": "6a6a70",
    "c": "9b2f2f", "C": "c04040", "t": "33ebcb", "T": "178f86", "W": "a8fff0", "z": "6b4a1f",
    "v": "7b2be0", "N": "6e2a2a", "Q": "8a3a36", "K": "4a1b1c",
}.items()})

ART = {
    "chest": """
................
.kkkkkkkkkkkkkk.
.kyyyyyyyyyyyyk.
.kyooooooooooyk.
.kyooooooooooyk.
.kyooooooooooyk.
.kbbbbbkkbbbbbk.
.kkkkkksskkkkkk.
.kyyyyksgkyyyyk.
.kyooookkooooyk.
.kyooooooooooyk.
.kyooooooooooyk.
.kyooooooooooyk.
.kbbbbbbbbbbbbk.
.kkkkkkkkkkkkkk.
................""",
    "bob": """
................
..hhhhhhhhhhhh..
..hhhhhhhhhhhh..
..hhHHHHHHHHhh..
..hHHHHHHHHHHh..
..hHffffffffHh..
..hHffffffffHh..
..hHwuffffuwHh..
..hHffffffffHh..
..hrrrrrrrrrrh..
..hrRrrrrrrRrh..
..hrrrrrrrrrrh..
..hHrrRRRRrrHh..
..hhrrrrrrrrhh..
................
................""",
    "alice": """
................
..aaaaaaaaaaaa..
..aaaaaaaaaaaa..
..aaaaAaaaaaaa..
..aaannnnaaaaa..
..aannnnnnnaaa..
..aannnnnnnnaa..
..anwpnnnnpwna..
..annnnnnnnnna..
..annnnnnnnnAa..
..AannnrrnnnAa..
..Aannnnnnnnaa..
..AAnnnnnnnAAa..
..AAnnnnnnnAAA..
................
................""",
    "leo": """
................
..llllllllllll..
..lqllllllllll..
..llllllllqlll..
..lqqllllllqql..
..lffffffffffl..
..qffffffffffq..
..ffweffffewff..
..ffffffffffff..
..ffffDDDDffff..
..ffqDffffDqff..
..ffqqqqqqqqff..
..fffqqqqqqfff..
..ffffffffffff..
................
................""",
    "ground": """
................
................
................
.LGLLGLGLLGLGLL.
.GLGGLGLGGLGLGG.
.GGDGGGDGGGGDGG.
.DGDDGDDDGDGDDG.
.DDDdDDDDDDDDdD.
.DdDDDDDdDDDDDD.
.DDDDDdDDDDdDDD.
.DDdDDDDDDDDDDd.
.DDDDDDDdDDDdDD.
.dDDDdDDDDDDDDD.
.DDDDDDDDdDDDDD.
................
................""",
    "nether": """
................
................
................
.QNQQNNQNQQNNQN.
.NQNNQKNNQNQNNQ.
.KNQNNNQKNNNQNN.
.NNKNQNNNNQNNKN.
.QNNNNKNQNNNNNQ.
.NNQNNNNNNKNQNN.
.NKNNQNNKNNNNNK.
.NNNNNNQNNNQNNN.
.QNKNNNNNNKNNNQ.
.NNNNQNKNQNNNNN.
.NQNNNNNNNNNQNK.
................
................""",
    "hopper": """
................
................
.kkkkkkkkkkkkkk.
.kxxxxxxxxxxxxk.
.kmMMMMMMMMMMmk.
.kmMkkkkkkkkMmk.
.kmMMMMMMMMMMmk.
.kmmmmmmmmmmmmk.
.kkkkmmmmmmkkkk.
....kmmmmmmk....
....kmmmmmmk....
....kkkmmkkk....
......kmmk......
......kmmk......
......kkkk......
................""",
    "box": """
................
.kkkkkkkkkkkkkk.
.kCCCCCCCCCCCCk.
.kCccccccccccCk.
.kCccccccccccCk.
.kCccccccccccCk.
.kckkkccccckkck.
.kkccckkkkkccck.
.kCcccCCCCCcccK.
.kCccccccccccck.
.kCccccccccccck.
.kCccccccccccck.
.kccccccccccccc.
.kKKKKKKKKKKKKk.
.kkkkkkkkkkkkkk.
................""",
    "sword": """
.............kkk
............kWtk
...........kWttk
..........kWttk.
.........kWttk..
........kWttk...
.......kWttk....
..kk..kWttk.....
..kTkkWttk......
...kTkttk.......
...kTTkk........
....kTTk........
...kzkkTkk......
..kzk...kk......
kkzk............
kkk.............""",
    "unknown": """
................
.....vvvvvv.....
....vvvvvvvv....
...vvv....vvv...
...vv......vv...
...........vv...
..........vvv...
........vvvv....
.......vvv......
.......vv.......
.......vv.......
................
.......vv.......
.......vv.......
................
................""",
}


def draw(name):
    rows = ART[name].strip("\n").split("\n")
    assert len(rows) == 16 and all(len(r) == 16 for r in rows), (name, [len(r) for r in rows])
    im = Image.new("RGBA", (16, 16))
    im.putdata([INK[c] for r in rows for c in r])
    return im
