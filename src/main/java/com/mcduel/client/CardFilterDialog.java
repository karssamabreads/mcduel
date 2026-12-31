package com.mcduel.client;

import com.mcduel.card.CardFilter;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static com.mcduel.client.TerminalPanel.*;

/** Shared modal. Edits are local until Apply; the parent keeps its search and scroll position. */
final class CardFilterDialog {
    private static final int ROW = 22;
    private static final String[] LIMITS=com.mcduel.card.CardRules.LIMITS.toArray(String[]::new);
    private static final String[] RARITIES=com.mcduel.card.CardRules.RARITIES.toArray(String[]::new);
    private final Font font;
    private final Consumer<CardFilter> apply;
    private final Runnable cancel;
    private final List<Target> targets = new ArrayList<>();
    private final EditBox[] numbers = new EditBox[6];
    private record Target(int x, int y, int width, Runnable action) {
        boolean contains(double px, double py) { return px >= x && px < x + width && py >= y && py < y + 17; }
    }
    private CardFilter draft;
    private EditBox focus;
    private int x, y, w, h, mx, my, first, visible, rows;
    private boolean invalid, showNumbers;

    CardFilterDialog(Font font, CardFilter current, Consumer<CardFilter> apply, Runnable cancel) {
        this.font = font;
        this.apply = apply;
        this.cancel = cancel;
        draft = current.copy();
        for (int i = 0; i < numbers.length; i++) {
            var hint = Component.literal(i % 2 == 0 ? "最小" : "最大");
            var box = new EditBox(font, 0, 0, 44, 17, hint);
            box.setHint(hint);
            box.setMaxLength(6);
            box.setFilter(value -> value.matches("[0-9]{0,6}"));
            if (draft.range[i] >= 0) box.setValue(Integer.toString(draft.range[i]));
            box.setResponder(value -> invalid = false);
            numbers[i] = box;
        }
    }

    private void confirm() {
        for (int i = 0; i < numbers.length; i++) {
            String value = numbers[i].getValue();
            draft.range[i] = value.isEmpty() ? -1 : Integer.parseInt(value);
            if (i % 2 == 1 && draft.range[i] >= 0 && draft.range[i] < draft.range[i - 1]) {
                invalid = true;
                first = rows - visible;
                targets.clear();
                return;
            }
        }
        apply.accept(draft);
    }

    private void center(GuiGraphics g, String label, int cx, int top, int color) {
        g.drawString(font, label, cx - font.width(label) / 2, top, color, false);
    }

    private void button(GuiGraphics g, int left, int top, int width, String label, boolean active, Runnable action) {
        var target = new Target(left, top, width, action);
        targets.add(target);
        boolean hover = target.contains(mx, my);
        g.fill(left, top, left + width, top + 17, hover ? WHITE : active ? CYAN : EDGE);
        g.fill(left + 1, top + 1, left + width - 1, top + 16, active ? CYAN : hover ? 0xff245272 : PANEL);
        center(g, label, left + width / 2, top + 5, active ? INK : WHITE);
    }

    private int line(int index) { return y + 27 + (index - first) * ROW; }
    private boolean shown(int index) { return index >= first && index < first + visible; }

    private void row(GuiGraphics g, int index, String label, String[] names, int cols, int mask, IntConsumer set) {
        int cell = (w - 66) / cols;
        for (int i = 0; i < names.length; i++) {
            int row = index + i / cols;
            if (!shown(row)) continue;
            int bit = 1 << i, top = line(row);
            if (i % cols == 0 && row == Math.max(first, index)) g.drawString(font, label, x + 8, top + 5, CYAN, false);
            button(g, x + 52 + i % cols * cell, top, cell - 3, names[i], (mask & bit) != 0, () -> set.accept(mask ^ bit));
        }
    }

    void render(GuiGraphics g, int width, int height, int mouseX, int mouseY, float dt) {
        mx = mouseX; my = mouseY;
        targets.clear();
        w = Math.min(560, width - 10);
        int raceCols = Math.clamp((w - 66) / 47, 4, 6);
        int ranges = 7 + Math.ceilDiv(CardFilter.RACES.length, raceCols);
        rows = ranges + 3;
        visible = Math.clamp((height - 90) / ROW, 3, rows);
        first = Math.clamp(first, 0, rows - visible);
        h = 80 + visible * ROW;
        x = (width - w) / 2; y = (height - h) / 2;
        g.fill(x, y, x + w, y + h, EDGE);
        g.fillGradient(x + 1, y + 1, x + w - 1, y + h - 1, 0xff113346, INK);
        g.fill(x + 1, y + 1, x + w - 1, y + 21, PANEL);
        g.drawString(font, "筛选卡片", x + 8, y + 7, WHITE, false);
        if (visible < rows) {
            g.drawString(font, "滚轮浏览", x + w - 49, y + 7, SOFT, false);
            int track = visible * ROW - 5, size = track * visible / rows;
            int cursor = y + 27 + (track - size) * first / (rows - visible);
            g.fill(x + w - 9, y + 27, x + w - 6, y + 27 + track, EDGE);
            g.fill(x + w - 9, cursor, x + w - 6, cursor + size, CYAN);
        }
        row(g, 0, "卡片种类", CardFilter.TYPES, 3, draft.types, v -> draft.types = v);
        row(g, 1, "禁限", LIMITS, 4, draft.limits, v -> draft.limits = v);
        row(g, 2, "罕贵度", RARITIES, 3, draft.rarities, v -> draft.rarities = v);
        row(g, 3, "怪兽类型", CardFilter.FORMS, 9, draft.forms, v -> draft.forms = v);
        row(g, 4, "魔法类型", CardFilter.SPELLS, 6, draft.spells, v -> draft.spells = v);
        row(g, 5, "陷阱类型", CardFilter.TRAPS, 3, draft.traps, v -> draft.traps = v);
        row(g, 6, "属性", CardFilter.ATTRS, 7, draft.attrs, v -> draft.attrs = v);
        row(g, 7, "种族", CardFilter.RACES, raceCols, draft.races, v -> draft.races = v);
        if (shown(ranges)) {
            g.fill(x + 8, line(ranges), x + w - 14, line(ranges) + 1, EDGE);
            center(g, "数值留空不限，星级含阶级和连接值", width / 2, line(ranges) + 7, CYAN);
        }
        showNumbers = shown(ranges + 2);
        if (!showNumbers) setFocus(null);
        for (int i = 0; i < 3; i++) {
            int cx = x + 5 + (w - 18) * (2 * i + 1) / 6;
            if (shown(ranges + 1)) center(g, i == 0 ? "星级" : i == 1 ? "攻击力" : "守备力", cx, line(ranges + 1) + 5, WHITE);
            if (showNumbers) for (int j = 0; j < 2; j++) {
                var box = numbers[i * 2 + j];
                box.setPosition(cx - 46 + j * 48, line(ranges + 2));
                box.render(g, mx, my, dt);
            }
        }
        int footer = y + h - 27;
        center(g, invalid ? "最大值不能小于最小值" : "细分类型可混选，其他条件同时生效", width / 2, footer - 17, invalid ? 0xffff8986 : SOFT);
        button(g, x + 10, footer, 68, "清空条件", false, () -> {
            draft = new CardFilter();
            for (var box : numbers) box.setValue("");
            invalid = false;
        });
        button(g, x + w - 158, footer, 60, "取消", false, cancel);
        button(g, x + w - 90, footer, 80, "应用筛选", true, this::confirm);
    }

    private void setFocus(EditBox next) {
        if (focus != null) focus.setFocused(false);
        focus = next;
        if (next != null) next.setFocused(true);
    }

    boolean click(double px, double py, int button) {
        if (button == 1) { cancel.run(); return true; }
        if (button != 0) return true;
        setFocus(null);
        if (showNumbers) for (var box : numbers) if (box.isMouseOver(px, py)) {
            setFocus(box); box.mouseClicked(px, py, button); return true;
        }
        for (var target : targets) if (target.contains(px, py)) {
            target.action.run(); targets.clear(); return true;
        }
        return true;
    }

    boolean scroll(double delta) {
        if (delta != 0) {
            first = Math.clamp(first + (delta < 0 ? 1 : -1), 0, rows - visible);
            setFocus(null); targets.clear(); showNumbers = false;
        }
        return true;
    }

    boolean key(int key, int scan, int mods) {
        if (key == 256) cancel.run();
        else if (key == 257 || key == 335) confirm();
        else if (focus != null) focus.keyPressed(key, scan, mods);
        return true;
    }

    boolean typed(char c, int mods) { return focus != null && focus.charTyped(c, mods); }
}
