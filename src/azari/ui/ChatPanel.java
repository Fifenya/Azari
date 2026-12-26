package azari.ui;

import arc.Core;
import arc.Events;
import arc.input.KeyCode;
import arc.scene.ui.TextField;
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
    private static final int LINES = 7;

    private final AzariMod mod;
    private final Seq<String> lines = new Seq<>();
    private final Table log = new Table();
    private final TextField field = new TextField("");
    private float fade;
    private boolean typing;
    private long closedFrame;

    public ChatPanel(AzariMod mod) {
        this.mod = mod;
        ui.hudGroup.fill(t -> {
            t.name = "azari-chat";
            t.bottom().left().marginBottom(mobile ? 160f : 70f).marginLeft(8f);
            t.visible(() -> !net.active() && ui.hudfrag.shown && !AzariMod.stopped);
            t.add(log).left().row();
            t.add(field).width(420f).left().visible(() -> typing);
        });
        field.setMaxLength(150);
        field.setMessageText("@azari.chat.hint");
        field.keyDown(KeyCode.enter, this::send);
        field.keyDown(KeyCode.escape, this::close);

        mod.talker.localChat = this::add;
        Events.on(WorldLoadEvent.class, e -> {
            lines.clear();
            log.clearChildren();
            close();
        });
        Events.run(Trigger.update, () -> {
            if (AzariMod.stopped) return;
            fade -= Time.delta;
            if (typing && Core.scene.getKeyboardFocus() != field) typing = false;
            if (!mobile && !net.active() && state.isGame() && !typing && !Core.scene.hasKeyboard() && !Core.scene.hasDialog()
                    && Core.graphics.getFrameId() > closedFrame + 1 && Core.input.keyTap(Binding.chat)) open();
        });
    }

    public void open() {
        if (mobile) {
            var input = new arc.Input.TextInput();
            input.maxLength = 150;
            input.accepted = this::submit;
            Core.input.getTextInput(input);
            return;
        }
        typing = true;
        fade = 60f * 15f;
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
        if (lines.size > LINES) lines.remove(0);
        fade = 60f * 15f;
        log.clearChildren();
        for (String s : lines) {
            log.table(Styles.black6, row -> row.add(s).width(420f).wrap().style(Styles.outlineLabel).left().pad(2f))
                    .left().visible(() -> typing || fade > 0f).row();
        }
    }
}
