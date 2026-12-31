"""生成桌面图标：4 种图形 × 5 种纸色 = 20 个自适应图标（背景 / 前景 / 单色三层，全是矢量）。

用法（在仓库根目录）:
    python tools/gen_launcher_icons.py                 # 写 app/src/main/res 下的图标资源
    python tools/gen_launcher_icons.py --preview x.html # 另出一张 SVG 预览（和写进资源的是同一份几何）

图形和纸色的意思、桌面入口（activity-alias）怎么对应，见 app/.../util/AppIcon.kt。
改图形就改这里再跑一遍，生成的 XML 别手改。

网格照 Android 自适应图标：每层 108 × 108，桌面只露中间 72（18..90），图形收在直径 66 的安全区附近。
单色层（Android 13 的主题图标）由系统按主题色着色，只看形状和透明度，所以画成单色、再缩一圈。
"""
import argparse
import os
from typing import NamedTuple

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
WHITE = "#FFFFFF"


class Paper(NamedTuple):
    key: str
    top: str
    bottom: str
    light: str
    mid: str
    deep: str
    base: str
    ink: str
    pearl: str
    tint: str
    shadow: str

    @property
    def dark(self):
        return self.key in ("inkblue", "night")


# 纸底取阅读器纸张，彩纸依次由亮到暗四阶。玻璃高光与阴影随纸色变化。
PAPERS = [
    Paper("paper", "#F8F2E1", "#EDE3C8", "#EBC29C", "#D19570", "#B3654A", "#874935",
          "#533729", "#FFFCF5", "#ECDBC4", "#96694A"),
    Paper("white", "#FFFFFF", "#EEF1F5", "#A7CFE7", "#7CA8D2", "#587FB2", "#3B5D8C",
          "#263C58", "#FCFEFF", "#DBE6F2", "#476080"),
    Paper("bamboo", "#DDF0DE", "#C2E1C6", "#B6D1A5", "#84AF8F", "#4F8C74", "#336554",
          "#25453A", "#F9FFF9", "#D5E3D8", "#4B6A5B"),
    Paper("inkblue", "#1B2333", "#0D121B", "#BDD0E0", "#8EAAC6", "#647EAB", "#405878",
          "#213453", "#E9F2FB", "#8EA2BD", "#000000"),
    Paper("night", "#262626", "#121212", "#E9D9BC", "#D1B18A", "#B18462", "#835A43",
          "#4F3527", "#F8EDDD", "#BEA992", "#000000"),
]


# ---------- 图元：一份几何，两种写法（VectorDrawable / SVG） ----------
class Linear:
    def __init__(self, x1, y1, x2, y2, stops):
        self.x1, self.y1, self.x2, self.y2 = x1, y1, x2, y2
        self.stops = [(o, c, a[0] if a else 1) for o, c, *a in stops]


def gradient(x1, y1, x2, y2, *colors):
    return Linear(x1, y1, x2, y2, [(round(i / (len(colors) - 1), 2), c) for i, c in enumerate(colors)])


class Path:
    def __init__(self, d, fill=None, alpha=1.0, stroke=None, width=0.0, stroke_alpha=1.0, evenodd=False):
        self.d, self.fill, self.alpha = d, fill, alpha
        self.stroke, self.width, self.stroke_alpha, self.evenodd = stroke, width, stroke_alpha, evenodd


class Group:
    def __init__(self, children, rotate=0, scale=1, pivot=(36, 36), tx=0, ty=0, clip=None):
        self.children, self.rotate, self.scale, self.pivot = children, rotate, scale, pivot
        self.tx, self.ty, self.clip = tx, ty, clip


def full(fill):
    return Path("M0,0 H108 V108 H0 Z", fill)


def background(p):
    return full(gradient(0, 0, 0, 108, p.top, p.bottom))


# ---------- 材质 ----------
# 图形按桌面可见的 72 × 72 画，最后平移到 108 × 108 的自适应图标中央。
def shadow(d, color, opacity, dy=2.2, radius=2, dx=0):
    """投影从接触面向外渐淡，偏移量随描边宽度增加，避免实心投影的硬边。"""
    bands = [(.6, .13), (1.25, .16), (1.95, .16), (2.7, .12), (3.45, .06), (4.35, .025)]
    halo = []
    for width, alpha in bands:
        offset = min(width / 2.1, 1)
        edge = Path(d, stroke=color, width=round(radius * width, 3), stroke_alpha=round(opacity * alpha, 3))
        halo.append(Group([edge], tx=round(dx * offset, 3), ty=round(dy * offset, 3)))
    return Group(halo)


def card(d, color, p):
    edge = Linear(40, 10, 39, 46, [(0, WHITE, .48), (1, WHITE, 0)])
    return [shadow(d, p.shadow, .25), Path(d, color, stroke=edge, width=.55)]


def frosted(d, color, center, spread):
    """模拟玻璃下的散射。外沿到内侧叠加同一彩纸的渐变，中心保留原色。"""
    bands = [(2, .035), (1.6, .05), (1.2, .085), (.8, .13), (.4, .19), (0, .26),
             (-.4, .33), (-.8, .4), (-1.2, .47), (-1.6, .55), (-2, 1)]
    return [Group([Path(d, color, alpha)], scale=round(1 + offset * spread, 4), pivot=center)
            for offset, alpha in bands]


def glass(p, d, underneath, milk):
    """玻璃内先重铺纸底与偏折的彩纸，再盖乳白层、反光和两道边缘高光。"""
    paper = Path("M-18 -18H90V90H-18Z", gradient(0, -18, 0, 90, p.top, p.bottom))
    front = Linear(26, 14, 51, 62, [
        (0, p.pearl), (.45, p.pearl, .92), (.76, p.tint if p.dark else p.pearl, .74 if p.dark else .52),
        (1, p.pearl, .88),
    ])
    sheen = Linear(24, 18, 48, 57, [
        (0, WHITE, .69), (.31, WHITE, .1), (.57, WHITE, 0), (.82, p.light, .08), (1, WHITE, .23),
    ])
    inner = Linear(36, 17, 36, 63, [(0, WHITE, .86), (.5, WHITE, .01), (1, WHITE, .28)])
    rim = Linear(24, 18, 51, 59, [(0, WHITE), (.32, WHITE, .93), (.68, WHITE, .33), (1, WHITE, .82)])
    return [
        shadow(d, p.shadow, .46 if p.dark else .20, 2.35, 2.4),
        shadow(d, p.shadow, .42 if p.dark else .18, 1.05, .95),
        Group([
            paper, underneath,
            Path(d, front, milk), Path(d, sheen),
            Path(d, stroke=WHITE, width=3, stroke_alpha=.09),
            Path(d, stroke=inner, width=1.65, stroke_alpha=.65),
        ], clip=d),
        Path(d, stroke=rim, width=.78),
    ]


# ---------- 四种图形 ----------
BACK = "M22 11H39A8 8 0 0 1 47 19V44A8 8 0 0 1 39 52H22A8 8 0 0 1 14 44V19A8 8 0 0 1 22 11Z"
FRONT = "M33 21H51A8 8 0 0 1 59 29V54A8 8 0 0 1 51 62H33A8 8 0 0 1 25 54V29A8 8 0 0 1 33 21Z"


def fg_glass(p):
    color = gradient(22, 11, 40, 48, p.light, p.mid, p.deep)
    back = Group(card(BACK, color, p), rotate=-13, pivot=(30, 32))
    # 抵消前页的旋转，让透过玻璃的后页和露出的部分对齐。
    diffused = Group(frosted(BACK, color, (30, 32), .075), rotate=-13, pivot=(30, 32), ty=.9)
    beneath = Group([diffused], rotate=-9, pivot=(42, 42))
    front = glass(p, FRONT, beneath, .61 if p.dark else .45)
    lines = Path("M33 38H51M33 46H44.16", stroke=p.ink, width=4, stroke_alpha=.82)
    return [back, Group([*front, lines], rotate=9, pivot=(42, 42))]


LEFT = "M11 21Q11 18 14 18.6C25 20 31 24 36 30V59C31 52 23 49 14 48Q11 47.5 11 44Z"
RIGHT = "M36 31C41 23 49 16 59 14Q61.5 13.4 61.5 16V40Q61.5 43.5 58.5 44.5C48 47 41.8 51.2 36 59Z"
BOOK = ("M10 30Q10 27 13 27.4C23 28.5 30.5 31.6 36 36C42 31.6 49 28.5 59 27.4Q62 27 62 30"
        "V49Q62 52 59.4 52.4C50 53.2 43 56.5 37.4 60Q36 61 34.6 60C29 56.5 22 53.2 12.6 52.4Q10 52 10 49Z")


def fg_book(p):
    right = gradient(60, 13, 38, 58, p.light, p.mid, p.deep)
    left = gradient(10, 17, 36, 57, p.light, p.mid, p.deep)
    # 在玻璃下把两页作为一个轮廓柔化，避免书脊露出一条纸底。
    color = gradient(36, 11, 36, 60, p.light, p.mid, p.deep)
    beneath = Group(frosted(LEFT + RIGHT, color, (36, 34), .075), ty=.9)
    fold = Linear(31, 35, 41, 35, [(0, p.base, 0), (.5, p.base, .19), (1, p.base, 0)])
    return [Group([
        *card(RIGHT, right, p), Path(LEFT, left),
        *glass(p, BOOK, beneath, .54 if p.dark else .39),
        Path(BOOK, fold), Path("M36 36.3V60", stroke=WHITE, width=.87, stroke_alpha=.93),
    ], scale=.952, ty=-1.08)]


COVER = "M15 18Q15 12 21 12H49Q56 12 56 19V53Q56 60 49 60H22Q15 60 15 53Z"
SHEET = "M13 18Q13 11.6 19.4 11.6H49Q55 11.6 55 18V34C55 47 46 54.6 34 54.6H19.4Q13 54.6 13 48.2Z"
CORNER = "M32 54.6Q39.7 53.8 38 45Q36.6 36.7 45.7 38C52 39 54 36.9 55 33C55 48 44 54.6 32 54.6Z"
RIBBON = "M22.4 11.6H33V35L27.7 31.3L22.4 35Z"


def fg_curl(p):
    cover = gradient(22, 13, 49, 57, p.light, p.mid, p.deep)
    page = gradient(29, 11, 42, 56, p.pearl, p.pearl, p.tint)
    curl = gradient(38, 38, 50, 51, p.pearl, p.tint)
    return [Group([
        Group(card(COVER, cover, p), tx=2, ty=.3),
        shadow(SHEET, p.ink, .33, 1.5, 1.8),
        Path(SHEET, page, stroke=p.pearl, width=.52, stroke_alpha=.94),
        Group([
            shadow(CORNER, p.ink, .22, -1.1, 1.2, -1.7),
            Path(CORNER, curl, stroke=p.pearl, width=.46, stroke_alpha=.85),
        ], clip=SHEET),
        Path(RIBBON, gradient(28, 12, 26, 35, p.light, p.mid, p.deep)),
    ], rotate=-9, scale=.973)]


DROP = ("M36 9.8C38.5 9.8 53.5 27.6 53.5 36.9C53.5 47.5 45.2 54.5 36 54.5"
        "C26.8 54.5 18.5 47.5 18.5 36.9C18.5 27.6 33.5 9.8 36 9.8Z")
POOL = ("M10.8 37Q10.1 34 13.6 34.9C23 38.5 30 38.7 37 36C43.9 33.8 48.1 30.4 59.2 31.7"
        "Q62.6 32.1 62 35Q60.4 60 36 60.3Q13.2 60.3 10.8 37Z")


def fg_ink(p):
    color = gradient(29, 12, 43, 53, p.light, p.mid, p.deep, p.base)
    beneath = Group(frosted(DROP, color, (36, 37), .094), ty=.9)
    return [Group([
        *card(DROP, color, p), *glass(p, POOL, beneath, .52 if p.dark else .32),
    ], tx=-.4, ty=-1.15)]


FG = {"glass": fg_glass, "book": fg_book, "curl": fg_curl, "ink": fg_ink}


def foreground(shape, p):
    return Group(FG[shape](p), tx=18, ty=18)


def mono(shape, scale=.8):
    """主题图标和通知只保留轮廓，在纸页、书脊和水面之间留出负形。"""
    if shape == "glass":
        rear = "M20 51Q14 50 14 44V19Q14 11 22 11H39Q45 11 46 16L34 14Q23 13 22 23Z"
        lines = ("M33 35.8H51a2.2 2.2 0 0 1 0 4.4H33a2.2 2.2 0 0 1 0 -4.4Z"
                 "M33 43.8H44a2.2 2.2 0 0 1 0 4.4H33a2.2 2.2 0 0 1 0 -4.4Z")
        body = [
            Group([Path(rear, WHITE, .6)], rotate=-13, pivot=(30, 32)),
            Group([Path(FRONT + lines, WHITE, evenodd=True)], rotate=9, pivot=(42, 42)),
        ]
    elif shape == "book":
        pages = ("M11 21Q11 18 14 18.6C25 20 31 24 36 30C41 23 49 16 59 14Q61.5 13.4 61.5 16"
                 "V24Q48 24 36 31.5Q25 25 11 24Z")
        leaf = "M10 30Q10 27 13 27.4Q25 29 34 36V60Q24 53.5 13 52.5Q10 52 10 49Z"
        right = "M62 30Q62 27 59 27.4Q47 29 38 36V60Q48 53.5 59 52.5Q62 52 62 49Z"
        body = [Group([Path(pages, WHITE, .6), Path(leaf + right, WHITE)], scale=.952, ty=-1.08)]
    elif shape == "curl":
        page = ("M13 18Q13 11.6 19.4 11.6H22V35L27.5 31L33 35V11.6H49Q55 11.6 55 18V33"
                "Q55 36 51 36H44Q36 36 36 44V50Q36 54.6 32 54.6H19.4Q13 54.6 13 48.2Z")
        flap = "M40 54V44Q40 40 44 40H54Q51 51 40 54Z"
        body = [Group([Path(page + flap, WHITE)], rotate=-9, scale=.973)]
    else:
        tip = "M36 9.8C38 9.8 48 22 51 28.5C39 30 33 37 19 33C21 24 33.5 9.8 36 9.8Z"
        body = [Group([Path(tip, WHITE), Path(POOL, WHITE, .78)], tx=-.4, ty=-1.15)]
    return [Group(body, tx=18, ty=18, scale=scale)]


# ---------- VectorDrawable ----------
def argb(color, alpha=1):
    return f"#{round(alpha * 255):02X}" + color[1:].upper()


def vd_color(attr, value, indent):
    pad = " " * indent
    if isinstance(value, Linear):
        items = "\n".join(f'{pad}            <item android:offset="{o:g}" android:color="{argb(c, a)}" />'
                          for o, c, a in value.stops)
        return (f'{pad}    <aapt:attr name="android:{attr}">\n'
                f'{pad}        <gradient android:type="linear" android:startX="{value.x1}" android:startY="{value.y1}" '
                f'android:endX="{value.x2}" android:endY="{value.y2}">\n{items}\n'
                f'{pad}        </gradient>\n{pad}    </aapt:attr>\n')
    return None


def vd_node(node, indent):
    pad = " " * indent
    if isinstance(node, Group):
        attrs = []
        if node.rotate:
            attrs += [f'android:rotation="{node.rotate}"']
        if node.scale != 1.0:
            attrs += [f'android:scaleX="{node.scale}"', f'android:scaleY="{node.scale}"']
        if node.rotate or node.scale != 1.0:
            attrs += [f'android:pivotX="{node.pivot[0]}"', f'android:pivotY="{node.pivot[1]}"']
        if node.tx:
            attrs += [f'android:translateX="{node.tx}"']
        if node.ty:
            attrs += [f'android:translateY="{node.ty}"']
        inner = f'{pad}    <clip-path android:pathData="{node.clip}" />\n' if node.clip else ""
        inner += "".join(vd_node(c, indent + 4) for c in node.children)
        return f'{pad}<{" ".join(["group", *attrs])}>\n{inner}{pad}</group>\n'
    attrs = [f'android:pathData="{node.d}"']
    children = ""
    if node.fill is not None:
        if isinstance(node.fill, Linear):
            children += vd_color("fillColor", node.fill, indent)
        else:
            attrs.append(f'android:fillColor="{argb(node.fill)}"')
        if node.alpha != 1.0:
            attrs.append(f'android:fillAlpha="{node.alpha}"')
        if node.evenodd:
            attrs.append('android:fillType="evenOdd"')
    if node.stroke is not None:
        if isinstance(node.stroke, Linear):
            children += vd_color("strokeColor", node.stroke, indent)
        else:
            attrs.append(f'android:strokeColor="{argb(node.stroke)}"')
        attrs += [f'android:strokeWidth="{node.width}"', 'android:strokeLineCap="round"', 'android:strokeLineJoin="round"']
        if node.stroke_alpha != 1.0:
            attrs.append(f'android:strokeAlpha="{node.stroke_alpha}"')
    joined = ("\n" + pad + "    ").join(attrs)
    if children:
        return f'{pad}<path\n{pad}    {joined}>\n{children}{pad}</path>\n'
    return f'{pad}<path\n{pad}    {joined} />\n'


HEADER = "<!-- 由 tools/gen_launcher_icons.py 生成，改图形改脚本再跑一遍，别手改 -->\n"


def vector(nodes, size=108):
    body = "".join(vd_node(n, 4) for n in nodes)
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + HEADER +
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    xmlns:aapt="http://schemas.android.com/aapt"\n'
            f'    android:width="{size}dp"\n    android:height="{size}dp"\n'
            '    android:viewportWidth="108"\n    android:viewportHeight="108">\n' + body + '</vector>\n')


def adaptive(bg, fg, mono_name):
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + HEADER +
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            f'    <background android:drawable="@drawable/{bg}" />\n'
            f'    <foreground android:drawable="@drawable/{fg}" />\n'
            f'    <monochrome android:drawable="@drawable/{mono_name}" />\n'
            '</adaptive-icon>\n')


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    # 仓库里资源文件是 LF 入库；Windows 工作区由 git 按 autocrlf 转，这里统一写 LF
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def generate():
    drawable = os.path.join(RES, "drawable")
    mipmap = os.path.join(RES, "mipmap-anydpi-v26")
    for p in PAPERS:
        write(os.path.join(drawable, f"ic_launcher_bg_{p.key}.xml"), vector([background(p)]))
        # 图标选择面板的纸色色点和对应的彩纸取同一组渐变色。
        accent = full(gradient(0, 0, 108, 108, p.light, p.mid, p.deep))
        write(os.path.join(drawable, f"ic_launcher_accent_{p.key}.xml"), vector([accent]))
    for shape in FG:
        write(os.path.join(drawable, f"ic_launcher_mono_{shape}.xml"), vector(mono(shape)))
        # 通知没有自适应图标蒙版，直接用单色层会留下过多透明边。
        write(os.path.join(drawable, f"ic_stat_inkwell_{shape}.xml"), vector(mono(shape, scale=1.35), size=24))
        for p in PAPERS:
            fg = f"ic_launcher_fg_{shape}_{p.key}"
            write(os.path.join(drawable, fg + ".xml"), vector([foreground(shape, p)]))
            write(os.path.join(mipmap, f"ic_launcher_{shape}_{p.key}.xml"),
                  adaptive(f"ic_launcher_bg_{p.key}", fg, f"ic_launcher_mono_{shape}"))
    print(f"wrote {len(FG) * len(PAPERS)} icons to {RES}")


# ---------- SVG 预览 ----------
def svg_paint(value, defs, gid):
    if isinstance(value, Linear):
        stops = "".join(f'<stop offset="{o}" stop-color="{c}" stop-opacity="{a}"/>' for o, c, a in value.stops)
        defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{value.x1}" y1="{value.y1}" '
                    f'x2="{value.x2}" y2="{value.y2}">{stops}</linearGradient>')
        return f"url(#{gid})"
    return value


def svg_node(node, defs, prefix):
    if isinstance(node, Group):
        px, py = node.pivot
        t = []
        if node.tx or node.ty:
            t.append(f"translate({node.tx},{node.ty})")
        if node.rotate:
            t.append(f"rotate({node.rotate} {px} {py})")
        if node.scale != 1.0:
            t.append(f"translate({px},{py}) scale({node.scale}) translate({-px},{-py})")
        clip = ""
        if node.clip:
            defs.append(f'<clipPath id="{prefix}clip"><path d="{node.clip}"/></clipPath>')
            clip = f' clip-path="url(#{prefix}clip)"'
        inner = "".join(svg_node(c, defs, f"{prefix}{i}_") for i, c in enumerate(node.children))
        return f'<g transform="{" ".join(t)}"{clip}>{inner}</g>'
    a = [f'd="{node.d}"']
    if node.fill is not None:
        a.append(f'fill="{svg_paint(node.fill, defs, prefix + "f")}" fill-opacity="{node.alpha}"')
        if node.evenodd:
            a.append('fill-rule="evenodd"')
    else:
        a.append('fill="none"')
    if node.stroke is not None:
        a.append(f'stroke="{svg_paint(node.stroke, defs, prefix + "s")}" stroke-width="{node.width}" '
                 f'stroke-linecap="round" stroke-linejoin="round" stroke-opacity="{node.stroke_alpha}"')
    return f'<path {" ".join(a)}/>'


def svg_icon(nodes, size, uid, crop=True):
    defs = []
    body = "".join(svg_node(n, defs, f"{uid}_{i}_") for i, n in enumerate(nodes))
    box = "18 18 72 72" if crop else "0 0 108 108"
    return (f'<svg viewBox="{box}" width="{size}" height="{size}"><defs>{"".join(defs)}</defs>{body}</svg>')


def preview(out):
    names = {"glass": "叠页", "book": "展页", "curl": "卷角", "ink": "墨池"}
    papers = {"paper": "暖纸", "white": "净白", "bamboo": "青竹", "inkblue": "墨蓝", "night": "夜色"}
    rows = []
    for shape in FG:
        cells = []
        for p in PAPERS:
            nodes = [background(p), foreground(shape, p)]
            cells.append(f'<div class="c"><div class="t">{svg_icon(nodes, 104, f"{shape}{p.key}")}</div>'
                         f'<span>{papers[p.key]}</span></div>')
        small = svg_icon([background(PAPERS[0]), foreground(shape, PAPERS[0])], 40, f"{shape}s")
        themed = svg_icon([full("#DCE5F4"), *mono(shape)], 104, f"{shape}m").replace(WHITE, "#2F4A78")
        cells.append(f'<div class="c"><div class="t">{small}</div><span>40px</span></div>')
        cells.append(f'<div class="c"><div class="t">{themed}</div><span>单色层</span></div>')
        rows.append(f'<div class="r"><b>{names[shape]}</b>{"".join(cells)}</div>')
    html = ('<!DOCTYPE html><html><head><meta charset="utf-8"><style>'
            'body{font-family:"Microsoft YaHei",sans-serif;background:#ececec;padding:24px;width:1080px}'
            '.r{display:flex;gap:18px;align-items:flex-end;background:#fff;border-radius:16px;padding:16px 20px;margin-bottom:12px}'
            '.r b{width:48px;align-self:center}.c{display:flex;flex-direction:column;align-items:center;gap:6px;font-size:12px;color:#666}'
            '.t{border-radius:23%;overflow:hidden;line-height:0;box-shadow:0 1px 2px rgba(0,0,0,.12)}'
            '</style></head><body>' + "".join(rows) + '</body></html>')
    with open(out, "w", encoding="utf-8") as f:
        f.write(html)
    print("wrote", out)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--preview", help="另出一张 SVG 预览 html（不写资源）")
    args = ap.parse_args()
    if args.preview:
        preview(args.preview)
    else:
        generate()
