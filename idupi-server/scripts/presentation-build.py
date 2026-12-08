#!/usr/bin/env python
"""Build a .pptx presentation from images using an existing template.

Presentations F1: `idupi-desk present` opens the owner's template so the deck
keeps its layouts and theme, then writes a title slide plus one slide per image
(fitted, aspect preserved) and saves the result. The same script creates the
neutral built-in template named "idupi" when the templates folder is empty.

Requires Python 3 with python-pptx (pip install python-pptx). See
idupi-server/docs/presentations.md.

Usage:
  python presentation-build.py --make-template OUT.pptx
  python presentation-build.py --template TEMPLATE.pptx --out OUT.pptx \
      --title "Titulo" [--subtitle "Subtitulo"] [--notes] IMAGE [IMAGE...]
"""

import argparse
import os
import sys

from pptx import Presentation
from pptx.enum.shapes import PP_PLACEHOLDER
from pptx.enum.text import PP_ALIGN
from pptx.util import Inches, Pt

try:  # Pillow ships with python-pptx; importing it directly is still explicit.
    from PIL import Image
except ImportError:  # pragma: no cover - python-pptx always brings Pillow
    Image = None

TITLE_SLIDE_NAMES = ("title slide", "portada", "título", "titulo")
BLANK_SLIDE_NAMES = ("blank", "en blanco")

SLIDE_WIDTH = Inches(13.333)
SLIDE_HEIGHT = Inches(7.5)
MARGIN_X = Inches(0.5)
TOP = Inches(0.4)
BOTTOM = Inches(0.4)
CAPTION_HEIGHT = Inches(0.55)


def _set_box(placeholder, left, top, width, height):
    placeholder.left = int(left)
    placeholder.top = int(top)
    placeholder.width = int(width)
    placeholder.height = int(height)


def make_template(out_path):
    """Writes a neutral 16:9 template with readable title and content layouts."""
    prs = Presentation()
    prs.slide_width = SLIDE_WIDTH
    prs.slide_height = SLIDE_HEIGHT
    content_left = MARGIN_X
    content_width = SLIDE_WIDTH - 2 * MARGIN_X
    for layout in prs.slide_layouts:
        for placeholder in layout.placeholders:
            kind = placeholder.placeholder_format.type
            if kind is None:
                continue
            if kind in (
                PP_PLACEHOLDER.TITLE,
                PP_PLACEHOLDER.CENTER_TITLE,
                PP_PLACEHOLDER.VERTICAL_TITLE,
            ):
                _set_box(placeholder, content_left, Inches(0.35), content_width, Inches(1.0))
            elif kind == PP_PLACEHOLDER.SUBTITLE:
                _set_box(placeholder, content_left, Inches(1.45), content_width, Inches(0.9))
            else:
                _set_box(placeholder, content_left, Inches(2.5), content_width, Inches(4.35))
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    prs.save(out_path)
    return os.path.abspath(out_path)


def _layout_by_name(prs, names, fallback_index):
    for layout in prs.slide_layouts:
        name = (layout.name or "").lower()
        if any(needle in name for needle in names):
            return layout
    if not prs.slide_layouts:
        return None
    index = min(fallback_index, len(prs.slide_layouts) - 1)
    return prs.slide_layouts[index]


def _delete_placeholders(slide, keep_index=None):
    for placeholder in list(slide.placeholders):
        if keep_index is not None and placeholder.placeholder_format.idx == keep_index:
            continue
        element = placeholder._element
        element.getparent().remove(element)


def _set_placeholder_text(slide, idx, text):
    for placeholder in slide.placeholders:
        if placeholder.placeholder_format.idx == idx:
            placeholder.text = text
            return True
    return False


def _add_subtitle_box(slide, text):
    left = MARGIN_X
    top = int(SLIDE_HEIGHT * 0.45)
    width = SLIDE_WIDTH - 2 * MARGIN_X
    height = Inches(1.2)
    box = slide.shapes.add_textbox(left, top, width, height)
    frame = box.text_frame
    frame.word_wrap = True
    paragraph = frame.paragraphs[0]
    paragraph.text = text
    paragraph.font.size = Pt(24)
    paragraph.alignment = PP_ALIGN.CENTER


def _fit_picture(slide, image_path, box):
    left, top, width, height = box
    if Image is not None:
        with Image.open(image_path) as image:
            iw, ih = image.size
    else:  # pragma: no cover - fallback when Pillow is somehow unavailable
        iw, ih = 4, 3
    if iw <= 0 or ih <= 0:
        raise ValueError("image has no size: " + image_path)
    scale = min(width / iw, height / ih)
    draw_w = int(iw * scale)
    draw_h = int(ih * scale)
    draw_left = int(left + (width - draw_w) / 2)
    draw_top = int(top + (height - draw_h) / 2)
    slide.shapes.add_picture(image_path, draw_left, draw_top, draw_w, draw_h)


def _add_caption(slide, text):
    left = MARGIN_X
    top = int(SLIDE_HEIGHT - BOTTOM - CAPTION_HEIGHT)
    width = SLIDE_WIDTH - 2 * MARGIN_X
    box = slide.shapes.add_textbox(left, top, width, CAPTION_HEIGHT)
    frame = box.text_frame
    frame.word_wrap = True
    paragraph = frame.paragraphs[0]
    paragraph.text = text
    paragraph.font.size = Pt(14)
    paragraph.alignment = PP_ALIGN.CENTER


def build(template_path, out_path, title, subtitle, image_paths, notes=False):
    if not os.path.isfile(template_path):
        raise FileNotFoundError("template not found: " + template_path)
    for image_path in image_paths:
        if not os.path.isfile(image_path):
            raise FileNotFoundError("image not found: " + image_path)

    prs = Presentation(template_path)
    if prs.slide_width is None or prs.slide_width <= 0:
        prs.slide_width = SLIDE_WIDTH
    if prs.slide_height is None or prs.slide_height <= 0:
        prs.slide_height = SLIDE_HEIGHT

    # Title slide: the template's own title slide layout, title + subtitle.
    title_layout = _layout_by_name(prs, TITLE_SLIDE_NAMES, 0)
    if title_layout is not None:
        slide = prs.slides.add_slide(title_layout)
    else:  # pragma: no cover - every valid pptx has at least one layout
        slide = prs.slides.add_slide(prs.slide_layouts[0])
    if not _set_placeholder_text(slide, 0, title):
        _add_subtitle_box(slide, title)
    if subtitle:
        if not _set_placeholder_text(slide, 1, subtitle):
            _add_subtitle_box(slide, subtitle)

    image_layout = _layout_by_name(prs, BLANK_SLIDE_NAMES, 6)
    width = prs.slide_width
    height = prs.slide_height
    box = (
        int(MARGIN_X),
        int(TOP),
        int(width - 2 * MARGIN_X),
        int(height - TOP - BOTTOM - (CAPTION_HEIGHT if notes else 0)),
    )
    for image_path in image_paths:
        image_slide = prs.slides.add_slide(image_layout) if image_layout is not None else None
        if image_slide is None:  # pragma: no cover - defensive
            image_slide = prs.slides.add_slide(prs.slide_layouts[0])
        _delete_placeholders(image_slide)
        _fit_picture(image_slide, image_path, box)
        if notes:
            stem = os.path.splitext(os.path.basename(image_path))[0]
            _add_caption(image_slide, stem)
            image_slide.notes_slide.notes_text_frame.text = os.path.basename(image_path)

    prs.core_properties.title = title
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    prs.save(out_path)
    return len(image_paths) + 1


def main(argv):
    parser = argparse.ArgumentParser(description="Build a presentation from images")
    parser.add_argument("--make-template", dest="make_template", default=None)
    parser.add_argument("--template", default=None)
    parser.add_argument("--out", dest="out", default=None)
    parser.add_argument("--title", default=None)
    parser.add_argument("--subtitle", default=None)
    parser.add_argument("--notes", action="store_true")
    parser.add_argument("images", nargs="*")
    args = parser.parse_args(argv)

    if args.make_template:
        path = make_template(args.make_template)
        print("template:" + path)
        return 0

    if not args.template or not args.out or not args.title:
        parser.error("--template, --out and --title are required")
    if not args.images:
        parser.error("at least one image is required")
    slides = build(
        args.template,
        args.out,
        args.title,
        args.subtitle,
        args.images,
        notes=args.notes,
    )
    print("slides:" + str(slides))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except Exception as error:  # report a typed reason, never a traceback alone
        print("error:" + str(error), file=sys.stderr)
        sys.exit(2)
