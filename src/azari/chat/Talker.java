package azari.chat;

import arc.Core;
import arc.Events;
import arc.func.Cons;
import arc.math.Mathf;
import arc.struct.ObjectMap;
import arc.util.Strings;
import arc.util.Time;
import arc.util.Timer;
import azari.AzariMod;
import azari.Task;
import azari.ai.AzariAI;
import azari.ai.Scanner;
import mindustry.game.EventType.*;
import mindustry.gen.Building;
import mindustry.gen.Call;
import mindustry.gen.Player;
import mindustry.world.Block;

import static mindustry.Vars.*;

/** Голос Азари: отвечает в чате и иногда комментирует то, что видит. */
public class Talker {
    private static final String TAUGHT = "azari-phrases";
    /** Минимальная пауза между репликами по своей инициативе, в тиках. */
    private static float quiet() {
        return 60f * (Core.settings.getBool("azari-chatty", false) ? 45f : 180f);
    }

    private final AzariMod mod;
    private final ObjectMap<String, String> taught = new ObjectMap<>();
    public final LLM llm = new LLM();
    private final Phrases phrases = loadPhrases();
    private long lastAsked;
    private float cooldown, watchTime;
    private String topic;
    private String lastHeard = "";
    private long lastHeardAt;
    private int lastEnemies;

    /** Заданный ею вопрос, на который ещё можно ответить. */
    private String asked;
    private long askedAt;

    /** Последняя реплика: рисуется над головой. */
    public String bubble = "";
    public float bubbleTime;
    /** Сюда реплики попадают в одиночной игре (свой чат мода). */
    public Cons<String> localChat = line -> {};

    public Talker(AzariMod mod) {
        this.mod = mod;
        load();

        // на хосте сообщения приходят из обычного чата игры
        Events.on(PlayerChatEvent.class, e -> {
            if (AzariMod.stopped || !net.server() || e.message == null) return;
            if (!Intents.mentions(e.message) && !(waiting() && !e.message.startsWith("/"))) return;
            hear(e.message, e.player);
        });
        Events.on(BlockDestroyEvent.class, e -> {
            Building b = e.tile.build;
            if (b != null && b.team == mod.team() && sees(b.x, b.y)) remark("destroyed", 0.5f, b.block.localizedName);
        });
        Events.on(WaveEvent.class, e -> remark("wave", 0.7f, state.wave));
    }

    public void reset() {
        cooldown = 60f * 20f;
        bubbleTime = 0f;
        lastEnemies = 0;
        asked = null;
    }

    private boolean sees(float x, float y) {
        return mod.companion != null && Scanner.sees(mod.companion, x, y);
    }

    /** Игрок что-то построил или сломал у неё на глазах. */
    public void sawBuild(Block block, float x, float y, boolean breaking) {
        if (sees(x, y)) remark(breaking ? "youBreak" : "youBuild", 0.25f, block.localizedName);
    }

    public void update() {
        cooldown -= Time.delta;
        bubbleTime -= Time.delta;
        if ((watchTime -= Time.delta) > 0f || cooldown > 0f || mod.companion == null) return;
        watchTime = 60f * 6f;

        var scan = mod.scanner;
        int enemies = scan.enemies;
        if (enemies > 0 && lastEnemies == 0) remark("enemies", 0.9f, enemies);
        lastEnemies = enemies;

        if (player == null || player.dead() || !sees(player.x, player.y)) return;
        var u = player.unit();
        if (u.mineTile != null && u.mineTile.drop() != null) remark("youMine", 0.2f, u.mineTile.drop().localizedName);
        else if (u.isShooting && !u.activelyBuilding()) remark("youShoot", 0.2f);
        else if (mod.companion.within(player, 80f)) remark("together", 0.05f);
    }

    /** Реплика по своей инициативе: не всегда и не слишком часто. */
    public void remark(String id, float chance, Object... args) {
        if (AzariMod.stopped || cooldown > 0f || mod.companion == null || !state.isGame() || !Core.settings.getBool("azari-talk", true)) return;
        if (!Mathf.chance(chance)) return;
        say(line(id, args));
    }

    /** Случайный вариант фразы из перевода; варианты разделены знаком |. */
    public String line(String id, Object... args) {
        // по-русски — большой набор из файла, на других языках — короткий из перевода
        String text = Core.settings.getString("locale", "default").startsWith("ru") || (Core.settings.getString("locale", "default").equals("default") && java.util.Locale.getDefault().getLanguage().equals("ru"))
                ? phrases.random(id) : null;
        if (text != null) topic = phrases.lastTopic;
        if (text == null) {
            String[] variants = Core.bundle.get("azari.say." + id).split("\\|");
            text = variants[Mathf.random(variants.length - 1)];
        }
        for (int i = 0; i < args.length; i++) text = text.replace("{" + i + "}", String.valueOf(args[i]));
        return text;
    }

    private static Phrases loadPhrases() {
        try (var in = Talker.class.getResourceAsStream("/phrases/ru.txt")) {
            return new Phrases(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            arc.util.Log.err("[Azari] phrases", e);
            return new Phrases("");
        }
    }

    /** Ответ на реплику игрока: от ИИ, если он настроен, иначе заготовленный. */
    private void answer(String text, Player from, String scripted) {
        if (!llm.ready() || llm.busy || Time.timeSinceMillis(lastAsked) < 3000) {
            reply(scripted);
            return;
        }
        lastAsked = Time.millis();
        String name = from != null ? Strings.stripColors(from.name) : Core.settings.getString("name", "");
        int bond = mod.bond.levelOf(from);
        llm.ask(prompt(scripted) + " " + Core.bundle.get("azari.ai.bond" + bond), (name.isEmpty() ? "" : name + ": ") + text,
                said -> {
                    if (!AzariMod.stopped && state.isGame()) say(said);
                },
                error -> {
                    if (!AzariMod.stopped && state.isGame()) say(scripted);
                });
    }

    /** Кто такая Азари и что она сейчас видит. */
    private String prompt(String scripted) {
        AzariAI ai = mod.ai();
        var scan = mod.scanner;
        var core = mod.team().core();
        StringBuilder items = new StringBuilder();
        if (core != null) content.items().each(i -> {
            if (core.items.get(i) > 0) items.append(i.localizedName).append(' ').append(core.items.get(i)).append(", ");
        });
        return Core.bundle.format("azari.ai.mode", azari.Mode.current().title()) + " " + mod.monitor.economy.power() + " " + Core.bundle.format("azari.ai.system",
                ai == null ? "?" : ai.describe(), ai == null ? 100 : (int) (ai.mind.energy * 100), mod.progress.level(),
                scan.stalled.size, scan.emptyTurrets.size, scan.damaged.size, scan.enemies, state.wave,
                items.length() == 0 ? "-" : items.toString(), scripted);
    }

    /** Сообщение по делу: проблема или собственная стройка. Паузу болтовни не ждёт. */
    public void report(String id, Object... args) {
        if (AzariMod.stopped || mod.companion == null || !state.isGame() || !Core.settings.getBool("azari-talk", true)) return;
        say(line(id, args));
    }

    private boolean waiting() {
        return asked != null && Time.timeSinceMillis(askedAt) < 45000;
    }

    public void showBubble(String text) {
        bubble = text;
        bubbleTime = 60f * 6f;
    }

    /** Заготовленный отклик на ответ игрока. */
    private String reaction(String topic, String text) {
        if (topic.equals("plan")) return line("ansPlan");
        if (topic.equals("how")) {
            int mood = Intents.mood(text);
            if (mood != 0) return line(mood > 0 ? "ansGood" : "ansBad");
        }
        int yes = Intents.yesNo(text);
        return line(yes > 0 ? "ansYes" : yes < 0 ? "ansNo" : "ansOther");
    }

    /** Факты об игровом блоке, предмете или юните, названном в сообщении. */
    private String info(String text) {
        String s = " " + Intents.normalize(text);
        mindustry.ctype.UnlockableContent best = null;
        int length = 0;
        for (var list : new arc.struct.Seq[]{content.blocks(), content.items(), content.units(), content.liquids()}) {
            for (Object o : list) {
                var c = (mindustry.ctype.UnlockableContent) o;
                String name = Intents.normalize(c.localizedName);
                if (name.length() < 3 || name.length() <= length) continue;
                boolean all = true;
                // окончания в русском меняются, сравниваем основы
                for (String word : name.split(" ")) all &= s.contains(" " + word.substring(0, Math.max(Math.min(3, word.length()), word.length() - 2)));
                if (all) {
                    best = c;
                    length = name.length();
                }
            }
        }
        if (best == null) return null;
        StringBuilder facts = new StringBuilder();
        if (best instanceof Block block && block.requirements.length > 0) {
            facts.append(Core.bundle.get("azari.cost"));
            for (var stack : block.requirements) facts.append(' ').append(stack.item.localizedName).append(' ').append(stack.amount).append(';');
            facts.append(' ');
        }
        if (best.description != null) {
            String d = Strings.stripColors(best.description);
            facts.append(d.length() > 140 ? d.substring(0, 140) + "…" : d);
        }
        if (best instanceof mindustry.type.Item item) {
            int uses = content.blocks().count(b -> {
                for (var stack : b.requirements) if (stack.item == item) return true;
                return false;
            });
            facts.append(' ').append(Core.bundle.format("azari.itemFacts", item.hardness, uses));
        }
        if (best instanceof mindustry.type.UnitType type) facts.append(' ').append(Core.bundle.format("azari.unitFacts", (int) type.health, type.speed));
        String said = facts.toString().trim();
        return line("info", best.localizedName, said.isEmpty() ? Core.bundle.get("azari.noFacts") : said);
    }

    private String work(AzariAI ai, Intents.Intent intent, String text) {
        azari.ai.Factory.Result result;
        String name = "";
        if (intent == Intents.Intent.make) {
            var item = content.item(Intents.product(text));
            name = item.localizedName;
            result = ai.produce(mod, item);
        } else if (intent == Intents.Intent.power) {
            result = ai.power(mod);
        } else if (intent == Intents.Intent.liquid) {
            var liquid = Intents.normalize(text).matches(".*(нефт|oil).*") ? mindustry.content.Liquids.oil : mindustry.content.Liquids.water;
            name = liquid.localizedName;
            result = ai.liquid(mod, liquid);
        } else {
            result = ai.upgradeBelts(mod);
        }
        if (result.project == null) return line(result.problem, result.detail);
        return switch (intent) {
            case make -> line("factoryStart", name);
            case power -> line("powerStart");
            case liquid -> line("liquidStart", name);
            default -> line("beltUpgrade", result.detail);
        };
    }

    public void say(String text) {
        cooldown = quiet();
        showBubble(text);
        if (!headless && mod.companion != null) azari.Look.speak.at(mod.companion.x, mod.companion.y);
        azari.social.Net.sendBubble(text);
        if (text.contains("?")) {
            asked = topic == null ? "yesno" : topic;
            askedAt = Time.millis();
            llm.remember(text);
        }
        topic = null;
        String message = "[#57cdbe]Azari[white]: " + text;
        if (net.server()) Call.sendMessage(message);
        else if (!headless) localChat.get(message);
    }

    /** Отвечает с паузой, как будто печатает. */
    public void reply(String text) {
        Timer.schedule(() -> Core.app.post(() -> {
            if (!AzariMod.stopped && state.isGame()) say(text);
        }), Mathf.random(0.8f, 2f));
    }

    public void hear(String raw, Player from) {
        String text = Strings.stripColors(raw).trim();
        // на хосте одно сообщение может прийти дважды
        if (text.equals(lastHeard) && Time.timeSinceMillis(lastHeardAt) < 500) return;
        lastHeard = text;
        lastHeardAt = Time.millis();

        AzariAI ai = mod.ai();
        if (ai == null) return;
        // приказывать и учить может только хозяин игры
        boolean owner = from == null || from == player;
        String pending = waiting() ? asked : null;
        asked = null;
        String known = taught.get(Intents.normalize(text));
        if (known != null) {
            reply(known);
            return;
        }
        // ответ на её вопрос, если это не просьба и не другой вопрос
        Intents.Intent intent = Intents.match(text);
        if (pending != null && !text.contains("?") && (intent == Intents.Intent.unknown || intent == Intents.Intent.praise || intent == Intents.Intent.scold)) {
            answer(text, from, reaction(pending, text));
            return;
        }

        switch (intent) {
            case teach -> {
                if (!owner) return;
                String[] lesson = Intents.lesson(text);
                if (taught.size >= 100 && !taught.containsKey(lesson[0])) {
                    reply(line("memoryFull"));
                    return;
                }
                taught.put(lesson[0], lesson[1].length() > 150 ? lesson[1].substring(0, 150) : lesson[1]);
                save();
                reply(line("learned"));
            }
            // позвать может хозяин или тот, кого она уже считает другом
            case follow -> answer(text, from, !owner && mod.bond.levelOf(from) < 2 ? line("notYou") : ai.askFollow(from) ? line("follow") : line("tooTired"));
            case mine -> {
                if (!owner) {
                    answer(text, from, line("notYou"));
                    return;
                }
                var item = content.item(Intents.ore(text));
                var plan = ai.mine(mod, item);
                String said;
                if (plan.project == null) said = plan.problem.equals("mineNoRes") ? line("mineNoRes", item.localizedName, plan.missing) : line(plan.problem, item.localizedName);
                else if (plan.drills < plan.possible) said = line("minePartial", item.localizedName, plan.drills, plan.possible, plan.missing);
                else said = line("mineStart", item.localizedName, plan.drills);
                reply(said); // цифры передаются точно, без пересказа ИИ
            }
            case turret -> {
                if (owner) answer(text, from, ai.buildTurret(mod) ? line("willBuild") : line("cantBuild"));
                else answer(text, from, line("notYou"));
            }
            case fix, feed -> {
                if (!owner && mod.bond.levelOf(from) < 2) answer(text, from, line("notYou"));
                else answer(text, from, ai.order(mod, intent == Intents.Intent.fix ? Task.repair : Task.ammo) ? line("willDo") : line("nothingToDo"));
            }
            case info -> {
                String facts = info(text);
                answer(text, from, facts != null ? facts : line("unknown"));
            }
            case free -> {
                if (!owner) return;
                ai.release();
                answer(text, from, line("free"));
            }
            case build -> {
                if (!owner) return;
                Core.settings.put("azari-build", true);
                answer(text, from, ai.startProject(mod) ? line("willBuild") : line("cantBuild"));
            }
            case stopBuild -> {
                if (!owner) return;
                Core.settings.put("azari-build", false);
                ai.stopProject();
                answer(text, from, line("noBuild"));
            }
            case make, power, liquid, belts -> {
                if (!owner) {
                    answer(text, from, line("notYou"));
                    return;
                }
                reply(work(ai, intent, text)); // точные названия и числа — без пересказа ИИ
            }
            case evolve -> {
                int next = mod.progress.tier + 1;
                if (next > azari.Content.TIERS) answer(text, from, line("upgradeDone", mod.progress.tier));
                else {
                    String lack = azari.Tiers.lacking(mod.progress, next);
                    reply(lack.isEmpty() ? line("upgradeWait", next, azari.Content.reconstructors[next - 2].localizedName) : line("upgradeLocked", next, lack));
                }
            }
            case mode -> answer(text, from, line("mode", azari.Mode.current().title()));
            case rates -> {
                String rates = mod.monitor.economy.rates(5, false);
                reply(line("ratesStatus", rates == null ? Core.bundle.get("azari.rates.wait") : rates));
            }
            case powerState -> reply(line("powerStatus", mod.monitor.economy.power()));
            case report -> {
                if (!ai.analyse(mod, true)) answer(text, from, line("nothingToDo"));
            }
            case doing -> answer(text, from, line("doing", ai.describe()));
            case where -> answer(text, from, line("where", mod.companion.tileX(), mod.companion.tileY()));
            case see -> answer(text, from, line("see", mod.scanner.stalled.size, mod.scanner.emptyTurrets.size, mod.scanner.damaged.size, mod.scanner.enemies));
            case howAreYou -> answer(text, from, line(ai.mind.energy < 0.3f ? "tired" : ai.mind.curiosity > 0.8f ? "curious" : "fine"));
            case level -> answer(text, from, line("level", mod.progress.level(), mod.progress.points()));
            case who -> answer(text, from, line("who"));
            case thanks -> answer(text, from, line("welcome"));
            case praise, scold -> {
                if (!owner) {
                    mod.bond.change(from, intent == Intents.Intent.praise ? 120f : -60f);
                    answer(text, from, line(intent == Intents.Intent.praise ? "praised" : "scolded"));
                    return;
                }
                boolean good = intent == Intents.Intent.praise;
                Task rated = ai.task != Task.follow ? ai.task : ai.lastReport;
                if (rated != null) for (int i = 0; i < 4; i++) mod.teach(rated, good ? 1f : 0f, 1f);
                mod.bond.change(from, good ? 120f : -60f);
                answer(text, from, line(good ? "praised" : "scolded"));
            }
            case help -> answer(text, from, line("help"));
            case bye -> answer(text, from, line("bye"));
            case greet -> answer(text, from, line("greet"));
            default -> answer(text, from, line("unknown"));
        }
    }

    private void load() {
        for (String row : Core.settings.getString(TAUGHT, "").split("\n")) {
            int tab = row.indexOf('\t');
            if (tab > 0) taught.put(row.substring(0, tab), row.substring(tab + 1));
        }
    }

    private void save() {
        StringBuilder out = new StringBuilder();
        taught.each((k, v) -> out.append(k).append('\t').append(v.replace('\n', ' ')).append('\n'));
        Core.settings.put(TAUGHT, out.toString());
    }

    public void forget() {
        taught.clear();
        save();
    }
}
