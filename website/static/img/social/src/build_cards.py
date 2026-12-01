"""Generate the zio.dev social cards (GitHub, Open Graph, LinkedIn, X) in light and dark.

The layout follows the ZIO library brand cards (ZIO Query, Config and Blocks):
logo, tagline, supporting line, a labelled list row and the address.

Rebuild after changing the copy or the logo:

    cd website/static/img/social/src
    python3 build_cards.py      # writes one HTML page per card, plus overview.html
    # render each page to ../<name>.png at its exact size, for example:
    chromium --headless=old --disable-gpu --hide-scrollbars --virtual-time-budget=8000 \
      --window-size=1280,640 --screenshot=../zio-social-github-light.png \
      "file://$PWD/zio-social-github-light.html"

Use --headless=old: --headless=new shrinks the viewport and clips the bottom of the card.
The logo is ../../zio.png; png_bbox.py measures its ink box for the crop constants below.
"""
import html
import os

HERE = os.path.dirname(os.path.abspath(__file__))
LOGO = "../../zio.png"  # website/static/img/zio.png

# ---- tokens (template tokens from the ZIO Query sheet; accent from zio.dev custom.css) ----
THEMES = {
    "light": dict(bg="#FFFFFF", border="1px solid #E3E6EC", ink="#101521", muted="#566074",
                  accent="#DC2626", wm_opacity=0.09),
    "dark": dict(bg="#101521", border="none", ink="#F4F5F8", muted="#A7AEBD",
                 accent="#F87171", wm_opacity=0.14),
}

# ---- copy (tagline = website/docusaurus.config.js; supporting line = README feature list) ----
TAGLINE = ["Type-safe, composable asynchronous", "and concurrent programming for Scala"]
SUPPORTING = "Resource-safe and testable, on non-blocking fibers"
LABEL = "Comes with"
LIST = ["Fibers", "STM", "Streams", "Test", "ZLayer", "Schedule", "and more"]  # the list is a sample, not the full set
ADDRESS = "zio.dev"

# ---- logo geometry: ink box of the logo (2757 x 1123), measured by png_bbox.py ----
IMG_W, IMG_H = 2757, 1123
INK_X0, INK_Y0, INK_X1, INK_Y1 = 77, 224, 2577, 1036
Z_X1 = 1440  # right edge of the Z (left of the I) for the watermark crop

LOGO_H = 160
WM_H = 380
WM_RIGHT = -150

# ---- cards: (file stem, label, page w, page h, layout w, layout h) ----
CARDS = [
    ("github", "GitHub social preview", 1280, 640, 1280, 640),
    ("og", "Open Graph", 1200, 630, 1200, 630),
    ("linkedin", "LinkedIn", 1200, 627, 1200, 627),
    ("x", "X summary large image", 1200, 600, 1200, 600),
    ("x-1600x900", "X summary large image, 16:9", 1600, 900, 1200, 675),
]


def crop(x0, y0, x1, y1, height):
    """CSS crop of the logo PNG: a box of the ink region scaled to `height`."""
    s = height / (y1 - y0)
    return dict(w=(x1 - x0) * s, h=height, img_w=IMG_W * s, img_h=IMG_H * s, left=-x0 * s, top=-y0 * s)


def card_div(t, W, H):
    logo = crop(INK_X0, INK_Y0, INK_X1, INK_Y1, LOGO_H)
    wm = crop(INK_X0, INK_Y0, Z_X1, INK_Y1, WM_H)
    tagline_top = H / 2 - 38          # template H/2 + 10, moved up 48 for the two-line tagline
    line = 42.5                       # 38 px at line-height 1.12
    supporting_top = tagline_top + 2 * line + 11
    logo_top = tagline_top - 24 - LOGO_H
    wm_top = (H - WM_H) / 2
    label_top, rule_top, list_top = H - 170, H - 128, H - 104
    sep = " &#160;·&#160; "
    e = html.escape
    return f"""<div class="card" style="width: {W}px; height: {H}px; background: {t['bg']}; border: {t['border']}; color: {t['ink']}">
  <div class="crop" aria-hidden="true" style="right: {WM_RIGHT}px; top: {wm_top:.2f}px; width: {wm['w']:.2f}px; height: {wm['h']:.2f}px; opacity: {t['wm_opacity']}"><img src="{LOGO}" alt="" style="width: {wm['img_w']:.2f}px; height: {wm['img_h']:.2f}px; left: {wm['left']:.2f}px; top: {wm['top']:.2f}px"></div>
  <div class="crop" role="img" aria-label="ZIO" style="left: 96px; top: {logo_top:.2f}px; width: {logo['w']:.2f}px; height: {logo['h']:.2f}px"><img src="{LOGO}" alt="" style="width: {logo['img_w']:.2f}px; height: {logo['img_h']:.2f}px; left: {logo['left']:.2f}px; top: {logo['top']:.2f}px"></div>
  <div class="t tagline" style="top: {tagline_top:.2f}px; color: {t['ink']}">{e(TAGLINE[0])}<br>{e(TAGLINE[1])}</div>
  <div class="t supporting" style="top: {supporting_top:.2f}px; color: {t['muted']}">{e(SUPPORTING)}</div>
  <div class="t small" style="top: {label_top}px; color: {t['muted']}">{e(LABEL)}</div>
  <div class="rule" style="top: {rule_top}px; background: {t['accent']}"></div>
  <div class="t small" style="top: {list_top}px; color: {t['muted']}">{sep.join(e(x) for x in LIST)}</div>
  <div class="t small address" style="top: {list_top}px; color: {t['muted']}">{e(ADDRESS)}</div>
</div>"""


CSS = """
body { margin: 0; }
.card { position: relative; overflow: hidden; box-sizing: border-box; font-family: 'Sora', Inter, sans-serif; }
.crop { position: absolute; overflow: hidden; }
.crop img { position: absolute; display: block; max-width: none; }
.t { position: absolute; left: 96px; white-space: nowrap; line-height: 1; }
.tagline { font-size: 38px; font-weight: 600; letter-spacing: -0.01em; line-height: 1.12; }
.supporting { font-size: 29px; font-weight: 400; }
.small { font-size: 25px; font-weight: 400; }
.address { left: auto; right: 96px; }
.rule { position: absolute; left: 96px; width: 64px; height: 3px; border-radius: 2px; }
"""

FONTS = ('<link rel="preconnect" href="https://fonts.googleapis.com">\n'
         '<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Sora:wght@400;600&amp;display=block">')


def page(title, body, extra_css=""):
    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>{html.escape(title)}</title>
{FONTS}
<style>{CSS}{extra_css}</style>
</head>
<body>
{body}
</body>
</html>
"""


def card_page(t, pw, ph, lw, lh):
    div = card_div(t, lw, lh)
    if (pw, ph) == (lw, lh):
        return div
    s = pw / lw
    return f'<div style="width: {pw}px; height: {ph}px; overflow: hidden"><div style="transform: scale({s:.6f}); transform-origin: 0 0">{div}</div></div>'


def main():
    files = []
    for stem, label, pw, ph, lw, lh in CARDS:
        for theme, t in THEMES.items():
            name = f"zio-social-{stem}-{theme}"
            body = card_page(t, pw, ph, lw, lh)
            with open(os.path.join(HERE, name + ".html"), "w") as f:
                f.write(page(f"ZIO {label} {pw}x{ph} {theme}", body))
            files.append((name, label, pw, ph, theme))

    # overview: every card at 50% (PNG exports, so the sheet shows exactly what ships)
    rows = []
    for stem, label, pw, ph, _, _ in CARDS:
        cells = []
        for theme in THEMES:
            name = f"zio-social-{stem}-{theme}"
            cells.append(f'<figure><img src="../{name}.png" width="{pw // 2}" height="{ph // 2}" alt="ZIO {html.escape(label)} card, {theme}"><figcaption>{theme} · {name}.png</figcaption></figure>')
        rows.append(f'<section><h2>{html.escape(label)} · {pw} × {ph}</h2><div class="row">{"".join(cells)}</div></section>')
    sheet_css = """
body { margin: 0; padding: 48px; background: #F5F7FA; color: #101521; font-family: 'Sora', Inter, sans-serif; }
h1 { font-size: 40px; margin: 0 0 8px; } p.lede { color: #566074; max-width: 900px; line-height: 1.5; margin: 0 0 32px; }
h2 { font-size: 20px; border-top: 2px solid #101521; padding-top: 10px; margin: 32px 0 14px; }
.row { display: flex; flex-wrap: wrap; gap: 24px; }
figure { margin: 0; } figure img { display: block; border-radius: 8px; box-shadow: 0 0 0 1px #E3E6EC; }
figcaption { font-size: 13px; color: #566074; margin-top: 8px; font-family: ui-monospace, monospace; }
"""
    body = ('<h1>zio/zio social cards</h1><p class="lede">One template (ZIO Query, Config and Blocks cards), '
            'resized per platform, in light and dark. Logo: the current brush ZIO from website/static/img/zio.png. '
            'Shown at 50%.</p>' + "".join(rows))
    with open(os.path.join(HERE, "overview.html"), "w") as f:
        f.write(page("zio/zio social cards overview", body, sheet_css))
    for name, *_ in files:
        print(name)


if __name__ == "__main__":
    main()
