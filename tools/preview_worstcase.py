#!/usr/bin/env python3
"""画面プレビュー生成 (実レイアウトの近似描画)。

通常 (360dp・フォント1.0倍) と最悪ケース (320dp・フォント1.3倍・
ステータスバー込み) を、スケジュール画面と編集画面の両方で生成し、
長いグループ名・パターン本文の折り返しとチップ・ボタンラベルの
収まりを確認する。v1.8 Compose 化後の寸法（FlatTheme: 見出し17sp/
本文14sp/ボタン15sp、週末見出し16sp、アプリ色は移行前の主色
#BF360C）に合わせた近似。プレビューは寸法確認であり描画証明では
ない。生成したら必ず開いて見ること。

アプリ色は移行前の主色 #E65100 の同系で一段濃い #BF360C
（アイコンの帯色、白文字コントラスト 5.60。2027-01-01 採用）。

出力: preview/main-360.png, preview/main-320-font13.png,
      preview/edit-360.png,
      preview/edit-320-font13.png
実行: python3 tools/preview_worstcase.py
"""
from PIL import Image, ImageDraw, ImageFont

FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
FONTB = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
BG, CARD, DARK, MUTED, BORDER = (247, 248, 250), (255, 255, 255), (33, 37, 41), (117, 117, 117), (220, 224, 228)
# アプリ色: 移行前の主色 #E65100 の同系で一段濃い #BF360C。
# デイリー緑 #00796B・周期紫 #6A1B9A と被らない。アイコン地
# #EF6C00・矢印 #E65100・帯 #BF360C と同系。
ACCENT = (191, 54, 12)
CHIP_BG = (255, 243, 224)
NAVY = (35, 47, 62)
DANGER = (198, 40, 40)
SECONDARY = (242, 244, 246)
PAST = (245, 245, 245)


class Canvas:
    """dp 座標で描く。フォントだけ font_scale 倍になる。"""

    def __init__(self, width_dp, font_scale, accent=ACCENT):
        self.w = width_dp * 2  # 2x で描画
        self.width_dp = width_dp
        self.font_scale = font_scale
        self.accent = accent
        self.img = Image.new("RGB", (self.w, 6000), BG)
        self.d = ImageDraw.Draw(self.img)

    def px(self, dp):
        return int(dp * 2)

    def font(self, sp, bold=False):
        return ImageFont.truetype(
            FONTB if bold else FONT, int(sp * 2 * self.font_scale))

    def wrap(self, text, f, maxw_px):
        lines, cur = [], ""
        for ch in text:
            if ch == "\n":
                lines.append(cur)
                cur = ""
                continue
            if self.d.textlength(cur + ch, font=f) > maxw_px and cur:
                lines.append(cur)
                cur = ch
            else:
                cur += ch
        if cur:
            lines.append(cur)
        return lines

    def block(self, x_dp, y_dp, text, sp, color, bold, maxw_dp):
        f = self.font(sp, bold)
        y = y_dp
        for line in self.wrap(text, f, self.px(maxw_dp)):
            self.d.text((self.px(x_dp), self.px(y)), line, font=f, fill=color)
            y += sp * self.font_scale * 1.35
        return y

    def text_h(self, text, sp, bold, maxw_dp):
        lines = self.wrap(text, self.font(sp, bold), self.px(maxw_dp))
        return len(lines) * sp * self.font_scale * 1.35

    def card(self, x_dp, y_dp, w_dp, h_dp, fill=CARD, outline=BORDER, width=2):
        self.d.rounded_rectangle(
            [self.px(x_dp), self.px(y_dp),
             self.px(x_dp + w_dp), self.px(y_dp + h_dp)],
            radius=22, fill=fill, outline=outline, width=width)

    def button(self, x_dp, y_dp, w_dp, label, primary=False):
        # ラベルが収まらなければ折り返して高さが伸びる（実機の
        # Material Button と同じ）。2行まで許容する。
        f = self.font(15)
        lines = self.wrap(label, f, self.px(w_dp) - 32)
        assert len(lines) <= 2, f"button label overflow: {label}"
        h = max(48, len(lines) * 15 * self.font_scale * 1.35 + 20)
        fill = self.accent if primary else SECONDARY
        self.d.rounded_rectangle(
            [self.px(x_dp), self.px(y_dp),
             self.px(x_dp + w_dp), self.px(y_dp + h)],
            radius=18, fill=fill, outline=BORDER, width=2)
        color = (255, 255, 255) if primary else NAVY
        ty = y_dp + (h - len(lines) * 15 * self.font_scale * 1.35) / 2
        for line in lines:
            tw = self.d.textlength(line, font=f)
            self.d.text(
                (self.px(x_dp) + (self.px(w_dp) - tw) / 2, self.px(ty)),
                line, font=f, fill=color)
            ty += 15 * self.font_scale * 1.35
        return y_dp + h

    def chip(self, x_dp, y_dp, label, bg, fg, bold=False, outline=BORDER):
        f = self.font(13, bold)
        w = self.d.textlength(label, font=f) / 2 + 24
        h = 13 * self.font_scale * 1.35 + 16
        self.d.rounded_rectangle(
            [self.px(x_dp), self.px(y_dp),
             self.px(x_dp + w), self.px(y_dp + h)],
            radius=int(self.px(h) / 2), fill=bg, outline=outline, width=2)
        self.d.text((self.px(x_dp) + 24, self.px(y_dp) + 16),
                    label, font=f, fill=fg)
        return w, h

    def header(self, action_label):
        d = self.d
        d.rectangle([0, 0, self.w, self.px(24)], fill=(255, 255, 255))
        d.text((self.px(8), self.px(5)), "12:34", font=self.font(11), fill=DARK)
        # アクションチップを右に置き、タイトルは残り幅で折り返す。
        # ヘッダー高さはタイトルの行数で伸びる（実機の Row と同じ）。
        f = self.font(13)
        chip_w = self.d.textlength(action_label, font=f) / 2 + 24
        chip_x = self.width_dp - 14 - chip_w
        title_w = chip_x - 35 - 8
        title_h = self.text_h("週末交換タスク", 21, True, title_w)
        header_h = max(58, title_h + 26)
        d.rectangle([0, self.px(24), self.w, self.px(24 + header_h)],
                    fill=(255, 255, 255))
        d.rounded_rectangle(
            [self.px(18), self.px(24 + 14), self.px(23), self.px(24 + 44)],
            radius=6, fill=self.accent)
        self.block(35, 24 + 13, "週末交換タスク", 21, DARK, True, title_w)
        self.chip(chip_x, 24 + 12, action_label, SECONDARY, NAVY)
        return 24 + header_h


def begin_layer(c):
    c._layer = Image.new("RGBA", c.img.size, (0, 0, 0, 0))
    c._base_draw = c.d
    c.d = ImageDraw.Draw(c._layer)


def end_layer(c, top, bottom, fill=CARD, outline=BORDER, width=2):
    c.d = c._base_draw
    c.card(16, top, c.width_dp - 32, bottom - top,
           fill=fill, outline=outline, width=width)
    c.img.paste(c._layer, (0, 0), c._layer)
    c.d = ImageDraw.Draw(c.img)


def group_row(c, y, name, text, next_text=None):
    inner_x, inner_w = 32, c.width_dp - 64
    chip_w = min(140, c.d.textlength(name, font=c.font(14, True)) / 2 + 20)
    text_x = inner_x + chip_w + 12
    text_w = inner_w - chip_w - 12
    # グループ名チップ（薄い橙地＋濃い橙文字）
    name_h = c.text_h(name, 14, True, chip_w - 20)
    chip_h = name_h + 10
    c.d.rounded_rectangle(
        [c.px(inner_x), c.px(y), c.px(inner_x + chip_w),
         c.px(y + chip_h)],
        radius=16, fill=CHIP_BG, outline=c.accent, width=2)
    c.block(inner_x + 10, y + 5, name, 14, ACCENT, True, chip_w - 20)
    yy = y
    yy = c.block(text_x, yy, "洗濯", 12, MUTED, True, text_w)
    yy = c.block(text_x, yy, text, 16, DARK, False, text_w)
    if next_text:
        yy = c.block(text_x, yy + 8, "次の週", 12, MUTED, True, text_w)
        yy = c.block(text_x, yy, next_text, 14, MUTED, False, text_w)
    return max(y + chip_h, yy)


def weekend_block(c, y, head, label, anchor, past, groups):
    inner_x, inner_w = 32, c.width_dp - 64
    begin_layer(c)
    yy = y + 12
    f = c.font(13, True)
    label_w = c.d.textlength(label, font=f) / 2 + 20
    head_h = c.text_h(head, 16, True, inner_w - label_w - 8)
    c.block(inner_x, yy, head, 16, MUTED if past else DARK, True,
            inner_w - label_w - 8)
    c.chip(inner_x + inner_w - label_w, yy, label,
           c.accent if anchor else CHIP_BG,
           (255, 255, 255) if anchor else MUTED, bold=True,
           outline=c.accent if anchor else BORDER)
    yy += max(head_h, 13 * c.font_scale * 1.35 + 8)
    for i, (name, text, nxt) in enumerate(groups):
        if i > 0:
            c.d.line([c.px(inner_x), c.px(yy + 12),
                      c.px(inner_x + inner_w), c.px(yy + 12)],
                     fill=BORDER, width=2)
            yy += 12
        yy = group_row(c, yy + 12, name, text, nxt)
    yy += 12
    end_layer(c, y, yy,
              fill=PAST if past else CARD,
              outline=c.accent if anchor else BORDER,
              width=4 if anchor else 2)
    return yy


GROUPS = [
    ("シーツ・カバー類", "シーツ（白）\nまくらカバー（白）",
     "シーツ（青）\nまくらカバー（青）"),
    ("タオル", "バスタオル（青）\nフェイスタオル（青）", None),
    ("キッチンスポンジ", "スポンジ（青）", None),
]
GROUPS_LONG = [
    ("シーツ・カバー類（長いグループ名の折り返し確認）",
     "シーツ（白）\nまくらカバー（白）\n掛け布団カバー（白）",
     "シーツ（青）\nまくらカバー（青）"),
    ("タオル", "バスタオル（青）\nフェイスタオル（青）", None),
    ("キッチンスポンジ", "スポンジ（青）", None),
]


def render_schedule(width_dp, font_scale, out, accent=ACCENT):
    c = Canvas(width_dp, font_scale, accent)
    y = c.header("編集・同期") + 14
    y = c.block(16, y,
                "直近の週末が先頭に表示されます。上へスクロールすると"
                "過去の週末、下へスクロールすると先の週末が見られます。",
                12, MUTED, False, width_dp - 32)
    y += 12
    y = weekend_block(c, y, "1月2日（金）〜1月4日（日）の交換タスク",
                      "直近の週末", True, False, GROUPS_LONG)
    y += 12
    y = weekend_block(c, y, "1月9日（金）〜1月11日（日）の交換タスク",
                      "次の週末", False, False, GROUPS)
    y += 12
    y = weekend_block(c, y, "12月26日（金）〜12月28日（日）の交換タスク",
                      "前の週末", False, True, GROUPS)
    img = c.img.crop((0, 0, c.w, c.px(y + 16)))
    img.save(out)
    print("wrote", out, img.size)


def chip_row(c, y, labels):
    """FlowRow 相当: 自然幅のチップを並べ、収まらなければ折り返す。"""
    inner_x, inner_w = 32, c.width_dp - 64
    x, yy = inner_x, y
    row_h = 0
    for label, danger in labels:
        f = c.font(13)
        w = c.d.textlength(label, font=f) / 2 + 24
        h = 13 * c.font_scale * 1.35 + 16
        assert w <= inner_w, f"chip label overflow: {label}"
        if x + w > inner_x + inner_w and x > inner_x:
            x = inner_x
            yy += row_h + 8
            row_h = 0
        c.d.rounded_rectangle(
            [c.px(x), c.px(yy), c.px(x + w), c.px(yy + h)],
            radius=int(c.px(h) / 2), fill=SECONDARY, outline=BORDER, width=2)
        tw = c.d.textlength(label, font=f)
        c.d.text((c.px(x) + (c.px(w) - tw) / 2, c.px(yy + 8)), label,
                 font=f, fill=DANGER if danger else NAVY)
        x += w + 8
        row_h = max(row_h, h)
    return yy + row_h


def render_edit(width_dp, font_scale, out, accent=ACCENT):
    c = Canvas(width_dp, font_scale, accent)
    y = c.header("スケジュールに戻る") + 14
    y = c.block(16, y, "グループとパターンの編集", 17, DARK, True,
                width_dp - 32)
    y = c.block(16, y + 4,
                "変更は自動で保存され、同期ファイルにも書き出されます。"
                "パターンの個数がそのまま一回りの周期になります"
                "（例：6パターンなら6週で1回り）。",
                12, MUTED, False, width_dp - 32)
    # グループ編集カード
    y += 14
    top = y
    inner_x, inner_w = 32, width_dp - 64
    begin_layer(c)
    yy = top + 14
    c.block(inner_x, yy, "シーツ・カバー類", 18, DARK, True, inner_w - 130)
    c.block(inner_x + inner_w - 130, yy + 3, "4パターン・4週で1回り",
            13, MUTED, False, 130)
    yy += max(c.text_h("シーツ・カバー類", 18, True, inner_w - 130), 24)
    yy = c.block(inner_x, yy + 10,
                 "今週末（1月2日（金）〜1月4日（日））のパターン",
                 13, DARK, True, inner_w)
    yy = c.block(inner_x, yy + 4, "シーツ（白）\nまくらカバー（白）",
                 15, DARK, False, inner_w - 70)
    c.chip(inner_x + inner_w - 62, yy - 40, "変更", SECONDARY, NAVY)
    yy = c.block(inner_x, yy + 4,
                 "変更すると、前後の週末のパターンも合わせてずれます。",
                 12, MUTED, False, inner_w)
    yy = chip_row(c, yy + 10,
                  [("上へ", False), ("下へ", False),
                   ("名前を変更", False), ("削除", True)])
    yy = c.button(inner_x, yy + 12, inner_w,
                  "次の週のパターンを表示：オン", primary=True)
    # パターン行
    for num, text, anchor in [
            (1, "シーツ（白）\nまくらカバー（白）", True),
            (2, "シーツ（青）\nまくらカバー（青）", False)]:
        yy += 10
        ptop = yy
        outer_layer = c._layer
        begin_layer(c)  # パターン内容用レイヤー
        py = ptop + 10
        c.d.rounded_rectangle(
            [c.px(inner_x + 12), c.px(py), c.px(inner_x + 40),
             c.px(py + 24)],
            radius=20, fill=c.accent)
        c.d.text((c.px(inner_x + 20), c.px(py + 3)), str(num),
                 font=c.font(13, True), fill=(255, 255, 255))
        py2 = c.block(inner_x + 50, py, text, 15, DARK, False,
                      inner_w - 50 - (70 if anchor else 12))
        if anchor:
            c.chip(inner_x + inner_w - 64, py, "今週末", CHIP_BG,
                   ACCENT, bold=True, outline=c.accent)
        py = max(py2, py + 24)
        # 内側チップ行（パターン枠の中）
        saved = c.width_dp
        yy = chip_row(c, py + 10,
                      [("上へ", False), ("下へ", False),
                       ("編集", False), ("削除", True)])
        c.width_dp = saved
        yy += 10
        # パターン枠を外側レイヤーに描いてから内容を重ねる
        pattern_layer = c._layer
        c._layer = outer_layer
        c.d = ImageDraw.Draw(outer_layer)
        c.card(inner_x, ptop, inner_w, yy - ptop, fill=SECONDARY)
        outer_layer.paste(pattern_layer, (0, 0), pattern_layer)
        c.d = ImageDraw.Draw(outer_layer)
    yy = c.button(inner_x, yy + 12, inner_w, "パターンを追加")
    c._base_draw = ImageDraw.Draw(c.img)  # 入れ子レイヤーで上書きされた分を戻す
    end_layer(c, top, yy + 14)
    y = yy + 14
    y += 18
    y = c.button(16, y, width_dp - 32, "グループを追加", primary=True)
    img = c.img.crop((0, 0, c.w, c.px(y + 16)))
    img.save(out)
    print("wrote", out, img.size)


if __name__ == "__main__":
    render_schedule(360, 1.0, "preview/main-360.png")
    render_schedule(320, 1.3, "preview/main-320-font13.png")
    render_edit(360, 1.0, "preview/edit-360.png")
    render_edit(320, 1.3, "preview/edit-320-font13.png")
