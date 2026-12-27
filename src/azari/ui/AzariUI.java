package azari.ui;

import arc.Core;
import arc.Events;
import arc.input.KeyBind;
import arc.input.KeyCode;
import arc.scene.ui.layout.Table;
import arc.scene.ui.layout.WidgetGroup;
import azari.AzariMod;
import azari.Skill;
import azari.Task;
import azari.update.Updater;
import mindustry.game.EventType.ClientLoadEvent;
import mindustry.game.EventType.Trigger;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Bar;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

import static mindustry.Vars.*;

/** Окно компаньона, кнопка и уведомление под миникартой. */
public class AzariUI {
    private final AzariMod mod;
    private final KeyBind menuKey = KeyBind.add("azari_menu", KeyCode.k, "azari");
    private BaseDialog dialog;
    private ChatPanel chat;
    private AiDialog aiDialog;
    /** Версия, уведомление о которой игрок закрыл крестиком. */
    private String dismissed = "";

    public AzariUI(AzariMod mod) {
        this.mod = mod;

        Events.on(ClientLoadEvent.class, e -> {
            buildHud();
            chat = new ChatPanel(mod);
            ui.settings.addCategory("Azari", Icon.units, t -> {
                t.checkPref("azari-autocheck", true);
                t.checkPref("azari-talk", true);
                t.checkPref("azari-build", true);
                t.checkPref("azari-chatty", false);
                t.checkPref("azari-hat", true);
                t.sliderPref("azari-chatsize", 100, 50, 130, 10, i -> i + "%");
                t.button("@azari.ai.title", Icon.chat, this::showAi).width(300f).height(50f).padTop(10f).row();
                t.button("@azari.open", Icon.units, this::show).width(300f).height(50f).padTop(10f).row();
            });
            mod.updater.listener = this::updateFinished;
            if (Core.settings.getBool("azari-autocheck", true)) mod.updater.check();
        });

        Events.run(Trigger.update, () -> {
            if (AzariMod.stopped) return;
            if (state.isGame() && !Core.scene.hasKeyboard() && !Core.scene.hasDialog() && Core.input.keyTap(menuKey)) show();
            if (Core.settings.getBool("azari-autocheck", true)) mod.updater.periodic();
        });
    }

    public void toast(String text) {
        if (ui.hudfrag.shown) ui.showInfoToast(text, 4f);
    }

    private void buildHud() {
        // когда миникарта включена, садимся прямо под ней (и под координатами)
        if (ui.hudGroup.find("minimap/position") instanceof Table map) {
            map.row();
            map.table(this::fillPanel).right().name("azari-panel");
        }
        // когда миникарта выключена — в тот же правый верхний угол
        ui.hudGroup.fill(t -> {
            t.name = "azari-panel-nomap";
            t.top().right();
            t.visible(() -> !Core.settings.getBool("minimap") && ui.hudfrag.shown);
            t.table(this::fillPanel);
        });
    }

    private void fillPanel(Table panel) {
        panel.right();
        panel.button(b -> {
            b.image(Icon.unitsSmall).size(16f).padRight(4f);
            b.label(() -> mod.progress.points() > 0 ? "Azari [accent]+" + mod.progress.points() : "Azari").style(Styles.outlineLabel);
        }, Styles.cleart, this::show).height(30f).minWidth(90f).right();
        panel.row();
        // в одиночной игре у чата нет своей кнопки
        panel.collapser(c -> c.button(Icon.chatSmall, Styles.cleari, () -> chat.open()).size(36f), () -> mobile && !net.active()).right();
        panel.row();

        // ненавязчивая плашка о новой версии
        panel.collapser(note -> {
            note.background(Styles.black6);
            note.button(b -> b.label(() -> Core.bundle.format("azari.update.available", mod.updater.latest)).style(Styles.outlineLabel).color(Pal.accent),
                Styles.cleart, this::showUpdate).height(30f).padLeft(4f);
            note.button(Icon.cancelSmall, Styles.emptyi, () -> dismissed = mod.updater.latest).size(30f);
        }, () -> mod.updater.hasUpdate() && !mod.updater.latest.equals(dismissed)).right();
    }

    public void show() {
        if (AzariMod.stopped) return;
        if (dialog == null) {
            dialog = new BaseDialog("@azari.title");
            dialog.addCloseButton();
            dialog.shown(this::rebuild);
            dialog.hidden(mod.progress::save);
        }
        dialog.show();
    }

    public void showAi() {
        if (AzariMod.stopped) return;
        if (aiDialog == null) aiDialog = new AiDialog(mod.talker.llm);
        aiDialog.show();
    }

    private void rebuild() {
        dialog.cont.clear();
        dialog.cont.pane(t -> {
            float width = Math.min(520f, Core.graphics.getWidth() / arc.scene.ui.layout.Scl.scl() - 60f);
            t.marginRight(14f); // место под полосу прокрутки
            t.defaults().width(width).padBottom(6f);

            t.label(() -> Core.bundle.format("azari.status", mod.progress.level(), mod.progress.xp,
                azari.Progress.xpForLevel(mod.progress.level() + 1), mod.progress.points())).wrap().row();
            t.label(() -> {
                var ai = mod.ai();
                return Core.bundle.format("azari.now", ai == null ? "—" : ai.describe(), mod.progress.brain.lessons);
            }).wrap().color(Pal.lightishGray).row();

            t.table(row -> {
                row.defaults().growX().height(46f).pad(2f);
                row.button("@azari.good", Icon.up, () -> feedback(1f));
                row.button("@azari.bad", Icon.down, () -> feedback(0f));
                row.button("@azari.stay", Icon.players, Styles.togglet, () -> {
                    var ai = mod.ai();
                    if (ai == null) return;
                    if (ai.following()) ai.release();
                    else if (!ai.askFollow(null)) ui.showInfoFade("@azari.say.tooTired.button");
                }).checked(b -> mod.ai() != null && mod.ai().following());
            }).row();

            t.button("@azari.ai.title", Icon.chat, this::showAi).height(46f).row();
            t.label(() -> {
                int next = mod.progress.tier + 1;
                String head = Core.bundle.format("azari.tier", mod.progress.tier);
                if (next > azari.Content.TIERS) return head;
                String lack = azari.Tiers.lacking(mod.progress, next);
                return head + "  →  T" + next + ": " + (lack.isEmpty() ? azari.Content.reconstructors[next - 2].localizedName : lack);
            }).wrap().color(Pal.accent).row();
            t.label(() -> {
                var ai = mod.ai();
                if (ai == null || ai.analysis.isEmpty()) return "";
                long minutes = arc.util.Time.timeSinceMillis(ai.analysedAt) / 60000;
                return Core.bundle.format("azari.report.age", minutes) + "\n" + ai.analysis;
            }).wrap().row();

            t.add("@azari.skills").color(Pal.accent).padTop(10f).row();
            for (Skill s : Skill.values()) {
                t.table(Tex.pane, row -> {
                    row.table(info -> {
                        info.left();
                        info.add(s.title() + "  [accent]" + mod.progress.of(s) + "/" + Skill.MAX_LEVEL).left().row();
                        info.add(s.description()).left().wrap().growX().color(Pal.lightishGray).row();
                        if (!mod.progress.unlocked(s)) {
                            StringBuilder need = new StringBuilder();
                            for (Skill r : s.requires) need.append(need.length() == 0 ? "" : " / ").append(r.title());
                            info.add(Core.bundle.format("azari.requires", need)).left().wrap().growX().color(Pal.remove);
                        }
                    }).growX();
                    row.button("+" + " (" + s.cost + ")", () -> {
                        if (mod.progress.upgrade(s)) rebuild();
                    }).size(80f, 50f).disabled(b -> !mod.progress.canUpgrade(s));
                }).row();
            }

            t.add("@azari.mind").color(Pal.accent).padTop(10f).row();
            for (Task task : Task.values()) {
                if (task == Task.follow) continue;
                t.add(new Bar(task::title, () -> Pal.accent, () -> {
                    if (!state.isGame()) return 0f;
                    return mod.progress.brain.predict(mod.observer.features(mod.team(), mod.scanner))[task.ordinal()];
                })).height(22f).padBottom(3f).row();
            }

            t.add(Core.bundle.format("azari.version", mod.updater.current)).padTop(10f).row();
            t.label(() -> mod.updater.status()).wrap().color(Pal.lightishGray).row();
            t.button("@azari.update.check", Icon.refresh, () -> mod.updater.check()).height(46f).row();
            t.button("@azari.update.install", Icon.download, this::showUpdate).height(46f).disabled(b -> !mod.updater.hasUpdate() || mod.updater.busy).row();
            t.button("@azari.reset", Icon.trash, () -> ui.showConfirm("@azari.reset", "@azari.reset.confirm", () -> {
                mod.progress.reset();
                mod.talker.forget();
                mod.talker.llm.forget();
                rebuild();
            })).height(46f).padTop(14f).row();
        }).growY().scrollX(false);
    }

    private void feedback(float value) {
        var ai = mod.ai();
        if (ai == null || ai.task == Task.follow) {
            ui.showInfoFade("@azari.nothing");
            return;
        }
        // несколько повторов: слово игрока весит больше наблюдений
        for (int i = 0; i < 4; i++) mod.teach(ai.task, value, 1f);
        ui.showInfoFade("@azari.thanks");
    }

    private void showUpdate() {
        Updater u = mod.updater;
        if (!u.hasUpdate()) return;
        BaseDialog d = new BaseDialog("@azari.update.title");
        d.cont.add(Core.bundle.format("azari.update.versions", u.current, u.latest)).row();
        d.cont.pane(p -> p.add(u.notes).width(440f).wrap().left()).maxHeight(260f).pad(10f).row();
        d.cont.add("@azari.update.hint").width(440f).wrap().color(Pal.lightishGray);
        d.buttons.defaults().size(200f, 54f);
        d.buttons.button("@cancel", d::hide);
        d.buttons.button("@azari.update.install", Icon.download, () -> {
            d.hide();
            mod.progress.save();
            u.install();
            ui.showInfoFade("@azari.update.downloading");
        });
        d.show();
    }

    private void updateFinished(String error) {
        if (error != null) {
            ui.showErrorMessage(Core.bundle.format("azari.update.failed", error));
            return;
        }
        ui.showCustomConfirm("@azari.update.title", "@azari.update.done", "@azari.update.exit", "@azari.update.later",
            () -> Core.app.exit(), () -> {});
    }
}
