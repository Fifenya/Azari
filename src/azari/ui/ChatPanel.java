package azari.ui;

import arc.Core;
import arc.Events;
import arc.input.KeyCode;
import arc.scene.event.Touchable;
import arc.scene.ui.Label;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Time;
import azari.AzariMod;
import mindustry.game.EventType.Trigger;
import mindustry.game.EventType.WorldLoadEvent;
import mindustry.input.Binding;
import mindustry.ui.Styles;

import static mindustry.Vars.*;

/** Чат для одиночной игры: обычный чат Mindustry без сети не работает. */
public class ChatPanel {
    private static final int HISTORY = 7;

    private final AzariMod mod;
    private final Seq<String> lines = new Seq<>();
    private final Table log = new Table();
    private Table frame;
    private final TextField field = new TextField("");
    private float fade, width;
    private boolean typing;
    private long closedFrame;
    private int layout;

    public ChatPanel(AzariMod mod) {
        this.mod = mod;
        ui.hudGroup.fill(t -> {
            frame = t;
            t.name = "azari-chat";
            t.visible(() -> !net.active() && ui.hudfrag.shown && !AzariMod.stopped);
            t.add(log).left().row();
            t.add(field).width(420f).left().visible(() -> typing).update(f -> t.getCell(f).width(width));
        });
        field.setMaxLength(150);
        field.setMessageText("@azari.chat.hint");
        field.keyDown(KeyCode.enter, this::send);
        field.keyDown(KeyCode.escape, this::close);
        // касание по чату прячет его
        log.touchable = Touchable.enabled;
        log.tapped(() -> fade = 0f);

        mod.talker.localChat = this::add;
        Events.on(WorldLoadEvent.class, e -> {
            lines.clear();
            log.clearChildren();
            close();
        });
        Events.run(Trigger.update, () -> {
            if (AzariMod.stopped) return;
            fade -= Time.delta;
            // поворот экрана или смена размера в настройках
            int now = Core.graphics.getWidth() * 31 + Core.graphics.getHeight() + Core.settings.getInt("azari-chatsize", 100) * 7919;
            if (now != layout) {
                layout = now;
                rebuild();
            }
            if (typing && Core.scene.getKeyboardFocus() != field) typing = false;
            if (!mobile && !net.active() && state.isGame() && !typing && !Core.scene.hasKeyboard() && !Core.scene.hasDialog()
                    && Core.graphics.getFrameId() > closedFrame + 1 && Core.input.keyTap(Binding.chat)) open();
        });
    }

    private static boolean portrait() {
        return Core.graphics.getHeight() > Core.graphics.getWidth();
    }

    private void rebuild() {
        float screen = Core.graphics.getWidth() / Scl.scl();
        float size = Core.settings.getInt("azari-chatsize", 100) / 100f;
        // на вертикальном экране телефона чат уже, мельче и короче
        boolean narrow = portrait();
        width = Math.min(420f, screen * (narrow ? 0.62f : 0.4f)) * size;
        float font = (narrow ? 0.75f : mobile ? 0.85f : 1f) * size;
        int shown = narrow ? 3 : mobile ? 4 : HISTORY;
        int letters = narrow ? 130 : mobile ? 160 : 400;

        // на вертикальном экране низ занят меню блоков, поэтому чат — слева сверху, под волнами
        frame.margin(0f).marginLeft(8f);
        if (narrow) frame.top().left().marginTop(mobile ? 190f : 130f);
        else frame.bottom().left().marginBottom(mobile ? 160f : 70f);
        frame.invalidate();

        log.clearChildren();
        for (int i = Math.max(0, lines.size - shown); i < lines.size; i++) {
            String s = lines.get(i);
            Label label = new Label(s.length() > letters ? s.substring(0, letters) + "…" : s, Styles.outlineLabel);
            label.setWrap(true);
            label.setFontScale(font);
            log.table(Styles.black6, row -> row.add(label).width(width).left().pad(2f)).left().visible(() -> typing || fade > 0f).row();
        }
        log.invalidateHierarchy();
    }

    private void showLines() {
        fade = 60f * (portrait() ? 8f : 15f);
    }

    public void open() {
        if (mobile) {
            showLines();
            var input = new arc.Input.TextInput();
            input.maxLength = 150;
            input.accepted = this::submit;
            Core.input.getTextInput(input);
            return;
        }
        typing = true;
        showLines();
        Core.scene.setKeyboardFocus(field);
    }

    private void close() {
        typing = false;
        closedFrame = Core.graphics.getFrameId();
        field.setText("");
        if (Core.scene.getKeyboardFocus() == field) Core.scene.setKeyboardFocus(null);
    }

    private void send() {
        String text = field.getText().trim();
        close();
        submit(text);
    }

    public void submit(String text) {
        if (text.isEmpty()) return;
        String name = Core.settings.getString("name", "");
        add("[accent]" + (name.isEmpty() ? Core.bundle.get("azari.chat.you") : name) + "[white]: " + text);
        mod.talker.hear(text, null);
    }

    public void add(String line) {
        lines.add(line);
        if (lines.size > HISTORY) lines.remove(0);
        showLines();
        rebuild();
    }
}
