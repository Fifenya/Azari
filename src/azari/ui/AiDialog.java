package azari.ui;

import arc.Core;
import arc.scene.ui.TextField;
import azari.chat.LLM;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.ui.dialogs.BaseDialog;

/** Настройка разговорного ИИ. */
public class AiDialog extends BaseDialog {
    private final LLM llm;
    private TextField url, model, key;

    public AiDialog(LLM llm) {
        super("@azari.ai.title");
        this.llm = llm;
        addCloseButton();
        shown(this::rebuild);
        hidden(this::store);
    }

    private void rebuild() {
        cont.clear();
        cont.pane(t -> {
            float width = Math.min(520f, Core.graphics.getWidth() / arc.scene.ui.layout.Scl.scl() - 60f);
            t.defaults().width(width).padBottom(6f);
            t.add("@azari.ai.about").wrap().color(Pal.lightishGray).row();
            t.check("@azari.ai.enable", Core.settings.getBool("azari-ai-on", false), v -> Core.settings.put("azari-ai-on", v)).left().row();
            t.table(p -> {
                p.defaults().growX().height(44f).pad(2f);
                p.button("Ollama", () -> preset("http://localhost:11434/v1"));
                p.button("LM Studio", () -> preset("http://localhost:1234/v1"));
                p.button("OpenRouter", () -> preset("https://openrouter.ai/api/v1"));
                p.button("Groq", () -> preset("https://api.groq.com/openai/v1"));
            }).row();
            t.add("@azari.ai.url").left().row();
            url = t.field(LLM.url(), v -> {}).maxTextLength(200).get();
            t.row();
            t.add("@azari.ai.key").left().row();
            key = t.field(LLM.key(), v -> {}).maxTextLength(300).get();
            key.setPasswordMode(true);
            key.setPasswordCharacter('*');
            t.row();
            t.add("@azari.ai.model").left().row();
            model = t.field(LLM.model(), v -> {}).maxTextLength(120).get();
            t.row();
            t.button("@azari.ai.models", Icon.list, () -> {
                store();
                llm.models(ids -> {
                    BaseDialog pick = new BaseDialog("@azari.ai.model");
                    pick.addCloseButton();
                    pick.cont.pane(list -> {
                        for (String id : ids) list.button(id, () -> {
                            model.setText(id);
                            pick.hide();
                        }).width(width).height(42f).row();
                    });
                    pick.show();
                }, this::error);
            }).height(46f).row();
            t.button("@azari.ai.test", Icon.chat, () -> {
                store();
                llm.ask(Core.bundle.get("azari.ai.testSystem"), Core.bundle.get("azari.ai.testMessage"),
                        answer -> mindustry.Vars.ui.showInfo(answer), this::error);
            }).height(46f).disabled(b -> llm.busy).row();
        }).growY().scrollX(false);
    }

    private void preset(String address) {
        store();
        // чужой ключ не должен уйти на другой сервис
        if (!address.equals(LLM.url())) {
            Core.settings.put("azari-ai-key", "");
            Core.settings.put("azari-ai-model", "");
        }
        Core.settings.put("azari-ai-url", address);
        rebuild();
    }

    private void store() {
        if (url == null) return;
        Core.settings.put("azari-ai-url", url.getText().trim());
        Core.settings.put("azari-ai-key", key.getText().trim());
        Core.settings.put("azari-ai-model", model.getText().trim());
    }

    private void error(String message) {
        mindustry.Vars.ui.showErrorMessage(Core.bundle.format("azari.ai.error", message));
    }
}
