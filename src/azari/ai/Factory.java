package azari.ai;

import arc.func.Boolf;
import arc.math.Mathf;
import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.struct.IntIntMap;
import arc.struct.IntQueue;
import arc.struct.IntSet;
import arc.struct.ObjectIntMap;
import arc.struct.Seq;
import mindustry.world.blocks.production.Drill;
import azari.Content;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.entities.units.BuildPlan;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.consumers.*;

import static mindustry.Vars.*;

/**
 * Планировщик производственных линий: завод, подача сырья (разгрузчик из ядра или свой бур),
 * жидкости (помпа и трубы), энергия (генераторы и узлы) и вывоз в ядро.
 */
public class Factory {
    /** Неудача: ситуация для реплики и пояснение. */
    private static class Fail extends RuntimeException {
        final String id, detail;

        Fail(String id, String detail) {
            super(id, null, false, false);
            this.id = id;
            this.detail = detail;
        }
    }

    public static class Result {
        public Builder.Project project;
        public String problem, detail = "";
    }

    /** Чем производится предмет (только Серпуло и Азарит). */
    public static Block crafter(Item item) {
        if (item == Items.graphite) return Blocks.graphitePress;
        if (item == Items.silicon) return Blocks.siliconSmelter;
        if (item == Items.metaglass) return Blocks.kiln;
        if (item == Items.plastanium) return Blocks.plastaniumCompressor;
        if (item == Items.phaseFabric) return Blocks.phaseWeaver;
        if (item == Items.surgeAlloy) return Blocks.surgeSmelter;
        if (item == Items.pyratite) return Blocks.pyratiteMixer;
        if (item == Items.blastCompound) return Blocks.blastMixer;
        if (item == Items.sporePod) return Blocks.cultivator;
        if (item == Content.azarite) return Content.synthesizer;
        return null;
    }

    private final Builder builder;
    private Unit unit;
    private Building core;
    private Seq<BuildPlan> plans;
    /** Клетки под будущими блоками и кольца вокруг машин, через которые чужая лента не идёт. */
    private IntSet used, belts;
    /** Клетка машины -> её номер: чужая лента рядом с машиной не идёт, иначе машина сыплет не туда. */
    private IntIntMap machines;
    private int machineCount;
    /** Направления уже запланированных конвейеров. */
    private IntIntMap planned;
    /** Брать ли сырьё из ядра разгрузчиками. */
    private boolean unload = true;

    public Factory(Builder builder) {
        this.builder = builder;
    }

    private void start(Unit unit) {
        this.unit = unit;
        core = unit.closestCore();
        plans = new Seq<>();
        used = new IntSet();
        belts = new IntSet();
        machines = new IntIntMap();
        machineCount = 0;
        planned = new IntIntMap();
    }

    private Result finish(Result result) {
        String lack = builder.missing(core, plans);
        if (!lack.isEmpty()) {
            result.problem = "factoryNoRes";
            result.detail = lack;
        } else {
            result.project = new Builder.Project(false);
            result.project.factory = true;
            result.project.left.addAll(plans);
        }
        return result;
    }

    public Result produce(Unit unit, Item item) {
        Result result = new Result();
        Block machine = crafter(item);
        start(unit);
        if (core == null || machine == null || !builder.allowed(machine) || !builder.allowed(Blocks.conveyor)) {
            result.problem = "factoryFail";
            result.detail = machine == null ? "?" : machine.localizedName;
            return result;
        }
        // сначала разгрузчиками; если они не по карману или не помещаются — своими бурами
        String lack = null;
        Fail last = new Fail("factoryFail", "нет места");
        for (boolean fromCore : new boolean[]{true, false}) {
            unload = fromCore;
            int tries = 0;
            for (int radius = 5; radius <= 18 && tries < 40; radius++) {
                for (int i = 0; i < 16 && tries < 40; i++) {
                    int x = core.tileX() + Mathf.round(Mathf.cosDeg(i * 22.5f) * radius);
                    int y = core.tileY() + Mathf.round(Mathf.sinDeg(i * 22.5f) * radius);
                    start(unit);
                    if (!fits(machine, x, y)) continue;
                    tries++;
                    try {
                        assemble(machine, x, y);
                        String missing = builder.missing(core, plans);
                        if (missing.isEmpty()) {
                            unload = true;
                            return finish(result);
                        }
                        if (lack == null) lack = missing;
                        tries += 7;
                    } catch (Fail f) {
                        last = f;
                    }
                }
            }
        }
        unload = true;
        result.problem = lack != null ? "factoryNoRes" : last.id;
        result.detail = lack != null ? lack : last.detail;
        return result;
    }

    private void assemble(Block machine, int x, int y) {
        Seq<Point2> area = put(machine, x, y, null);
        float power = machine.consPower == null ? 0f : machine.consPower.usage;
        for (Consume c : machine.consumers) {
            if (c.optional || c.booster) continue;
            if (c instanceof ConsumeItems items) {
                for (ItemStack stack : items.items) supply(stack.item, area);
            } else if (c instanceof ConsumeLiquid liquid) {
                pipe(liquid.liquid, area);
            } else if (c instanceof ConsumeLiquids liquids) {
                for (var stack : liquids.liquids) pipe(stack.liquid, area);
            }
        }
        // вывоз: либо завод стоит у ядра, либо лента до него
        if (!nextTo(area, b -> b == core)) {
            Seq<BuildPlan> out = route(area, coreTiles());
            if (out == null) throw new Fail("factoryFail", "не провести ленту в ядро");
            plans.addAll(out);
        }
        if (power > 0f) generate(area, power);
    }

    /** Подать предмет к машине. */
    private void supply(Item item, Seq<Point2> target) {
        IntSet goal = tiles(target);
        // из ядра, если есть разгрузчик и запас
        if (unload && builder.allowed(Blocks.unloader) && core.items.get(item) > 0) {
            for (Point2 spot : ring(core.tileX(), core.tileY(), core.block)) {
                if (!fitsSource(Blocks.unloader, spot.x, spot.y, goal)) continue;
                Seq<Point2> source = Seq.with(spot);
                reserve(source);
                Seq<BuildPlan> line = touches(spot, goal) ? new Seq<>() : route(source, goal);
                if (line != null) {
                    plans.addAll(line);
                    plans.add(new BuildPlan(spot.x, spot.y, 0, Blocks.unloader, item));
                    return;
                }
                release(source);
            }
        }
        // своим буром, если это руда или песок
        Drill drill = item.hardness <= ((Drill) Blocks.mechanicalDrill).tier ? (Drill) Blocks.mechanicalDrill : (Drill) Blocks.pneumaticDrill;
        if (drill.tier >= item.hardness && builder.allowed(drill)) {
            Seq<Point2> spots = new Seq<>();
            Point2 near = target.first();
            for (int dx = -30; dx <= 30; dx++) {
                for (int dy = -30; dy <= 30; dy++) {
                    int x = near.x + dx, y = near.y + dy;
                    if (builder.covered(x, y, item) >= 2 && fitsSource(drill, x, y, goal)) spots.add(new Point2(x, y));
                }
            }
            spots.sort(p -> Mathf.dst(p.x, p.y, near.x, near.y) - builder.covered(p.x, p.y, item) * 2f);
            // до двух буров на одно сырьё
            int placed = 0;
            for (int i = 0; i < Math.min(spots.size, 16) && placed < 2; i++) {
                Point2 spot = spots.get(i);
                if (!fitsSource(drill, spot.x, spot.y, goal)) continue;
                Seq<Point2> source = area(drill, spot.x, spot.y);
                reserve(source);
                boolean direct = false;
                for (Point2 p : source) direct |= touches(p, goal);
                Seq<BuildPlan> line = direct ? new Seq<>() : route(source, goal);
                if (line == null) {
                    release(source);
                    continue;
                }
                plans.add(new BuildPlan(spot.x, spot.y, 0, drill));
                plans.addAll(line);
                placed++;
            }
            if (placed > 0) return;
        }
        throw new Fail("factoryNoInput", item.localizedName);
    }

    /** Помпа на жидкости и трубы до машины. */
    private void pipe(Liquid liquid, Seq<Point2> target) {
        Block pump = Blocks.mechanicalPump, conduit = Blocks.conduit;
        if (!builder.allowed(pump) || !builder.allowed(conduit)) throw new Fail("factoryNoLiquid", liquid.localizedName);
        Seq<Point2> sources = new Seq<>();
        Point2 near = target.first();
        for (int dx = -40; dx <= 40; dx++) {
            for (int dy = -40; dy <= 40; dy++) {
                Tile t = world.tile(near.x + dx, near.y + dy);
                if (t != null && t.floor().liquidDrop == liquid && fits(pump, t.x, t.y)) sources.add(new Point2(t.x, t.y));
            }
        }
        sources.sort(p -> Mathf.dst(p.x, p.y, near.x, near.y));
        IntSet goal = tiles(target);
        for (int i = 0; i < Math.min(sources.size, 12); i++) {
            Point2 spot = sources.get(i);
            Seq<Point2> source = Seq.with(spot);
            reserve(source);
            Seq<BuildPlan> line = touches(spot, goal) ? new Seq<>() : route(source, goal, conduit);
            if (line == null) {
                release(source);
                continue;
            }
            plans.add(new BuildPlan(spot.x, spot.y, 0, pump));
            plans.addAll(line);
            return;
        }
        throw new Fail("factoryNoLiquid", liquid.localizedName);
    }

    /** Генераторы на нужную мощность и узлы от них к потребителю. */
    private void generate(Seq<Point2> target, float usage) {
        Block node = Blocks.powerNode, combustion = Blocks.combustionGenerator, solar = Blocks.solarPanel;
        if (!builder.allowed(node)) throw new Fail("factoryNoPower", node.localizedName);
        Seq<Point2> generators = new Seq<>();

        if (builder.allowed(combustion)) {
            int count = Math.min(6, Mathf.ceil(usage / 1f));
            for (int n = 0; n < count; n++) {
                Point2 spot = freeNear(combustion, target.first());
                if (spot == null) break;
                Seq<Point2> source = Seq.with(spot);
                reserve(source);
                try {
                    supply(Items.coal, source);
                } catch (Fail f) {
                    release(source);
                    break;
                }
                plans.add(new BuildPlan(spot.x, spot.y, 0, combustion));
                generators.add(spot);
            }
        }
        if (generators.isEmpty() && builder.allowed(solar)) {
            int count = Math.min(16, Mathf.ceil(usage / 0.12f));
            for (int n = 0; n < count; n++) {
                Point2 spot = freeNear(solar, target.first());
                if (spot == null) break;
                reserve(Seq.with(spot));
                plans.add(new BuildPlan(spot.x, spot.y, 0, solar));
                generators.add(spot);
            }
        }
        if (generators.isEmpty()) throw new Fail("factoryNoPower", combustion.localizedName);

        // сеть узлов: сначала у потребителя, потом шагами к каждому генератору
        Seq<Point2> nodes = new Seq<>();
        Seq<Point2> ends = Seq.with(target.first());
        ends.addAll(generators);
        for (Point2 end : ends) {
            for (int guard = 0; guard < 12; guard++) {
                Point2 closest = nodes.min(p -> Mathf.dst2(p.x, p.y, end.x, end.y));
                if (closest != null && Mathf.dst(closest.x, closest.y, end.x, end.y) <= 5f) break;
                float fx = closest == null ? end.x : closest.x + (end.x - closest.x) * 4.5f / Mathf.dst(closest.x, closest.y, end.x, end.y);
                float fy = closest == null ? end.y : closest.y + (end.y - closest.y) * 4.5f / Mathf.dst(closest.x, closest.y, end.x, end.y);
                Point2 spot = freeNear(node, new Point2(Mathf.round(fx), Mathf.round(fy)));
                if (spot == null) throw new Fail("factoryNoPower", node.localizedName);
                reserve(Seq.with(spot));
                nodes.add(spot);
                plans.add(new BuildPlan(spot.x, spot.y, 0, node));
            }
        }
    }

    private Point2 freeNear(Block block, Point2 at) {
        for (int r = 1; r <= 5; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != r) continue;
                    int x = at.x + dx, y = at.y + dy;
                    if (fits(block, x, y) && !nextTo(area(block, x, y), b -> true)) return new Point2(x, y);
                }
            }
        }
        return null;
    }

    // ---------- отдельные просьбы: энергия и жидкость ----------

    public Result power(Unit unit) {
        Result result = new Result();
        start(unit);
        Building hungry = core == null ? null : unit.team.data().buildings
                .select(b -> Scanner.sees(unit, b.x, b.y) && b.block.consPower != null && b.power != null && b.power.status < 0.9f)
                .min(b -> unit.dst2(b));
        try {
            if (core == null) throw new Fail("factoryFail", "?");
            if (hungry != null) {
                Seq<Point2> area = area(hungry.block, hungry.tileX(), hungry.tileY());
                reserve(area);
                generate(area, hungry.block.consPower.usage);
            } else {
                Point2 spot = freeNear(Blocks.powerNode, new Point2(core.tileX() + 6, core.tileY() + 6));
                if (spot == null) throw new Fail("factoryFail", "нет места");
                generate(Seq.with(spot), 2f);
            }
            return finish(result);
        } catch (Fail f) {
            result.problem = f.id;
            result.detail = f.detail;
            return result;
        }
    }

    public Result liquid(Unit unit, Liquid liquid) {
        Result result = new Result();
        start(unit);
        Building thirsty = core == null ? null : unit.team.data().buildings
                .select(b -> Scanner.sees(unit, b.x, b.y) && b.block.hasLiquids && b.liquids != null && b.block.consumesLiquid(liquid) && b.liquids.get(liquid) < 1f)
                .min(b -> unit.dst2(b));
        if (thirsty == null) {
            result.problem = "nothingToDo";
            return result;
        }
        try {
            Seq<Point2> area = area(thirsty.block, thirsty.tileX(), thirsty.tileY());
            reserve(area);
            builder.feeding = thirsty;
            pipe(liquid, area);
            return finish(result);
        } catch (Fail f) {
            result.problem = f.id;
            result.detail = f.detail;
            return result;
        } finally {
            builder.feeding = null;
        }
    }

    /** Титановые конвейеры поверх обычных: сколько хватает титана, ближние первыми. */
    public Result upgradeBelts(Unit unit, int limit, Boolf<Building> which) {
        Result result = new Result();
        start(unit);
        Block better = Blocks.titaniumConveyor;
        if (core == null || !builder.allowed(better)) {
            result.problem = "factoryFail";
            result.detail = better.localizedName;
            return result;
        }
        Seq<Building> old = unit.team.data().buildings.select(b -> b.block == Blocks.conveyor && Scanner.sees(unit, b.x, b.y) && which.get(b));
        old.sort(b -> unit.dst2(b));
        String lack = "";
        for (Building b : old) {
            if (plans.size >= limit) break;
            plans.add(new BuildPlan(b.tileX(), b.tileY(), b.rotation, better));
            String missing = builder.missing(core, plans);
            if (!missing.isEmpty()) {
                plans.pop();
                lack = missing;
                break;
            }
        }
        if (plans.isEmpty()) {
            result.problem = old.isEmpty() ? "nothingToDo" : "factoryNoRes";
            result.detail = lack;
            return result;
        }
        return finish(result);
    }

    // ---------- геометрия ----------

    private static Seq<Point2> area(Block block, int x, int y) {
        Seq<Point2> out = new Seq<>();
        int low = -(block.size - 1) / 2, high = block.size / 2;
        for (int dx = low; dx <= high; dx++) for (int dy = low; dy <= high; dy++) out.add(new Point2(x + dx, y + dy));
        return out;
    }

    private static Seq<Point2> ring(int x, int y, Block block) {
        IntSet inside = tiles(area(block, x, y));
        IntSet seen = new IntSet();
        Seq<Point2> out = new Seq<>();
        for (Point2 p : area(block, x, y)) {
            for (Point2 d : Geometry.d4) {
                int pos = Point2.pack(p.x + d.x, p.y + d.y);
                if (!inside.contains(pos) && seen.add(pos)) out.add(new Point2(p.x + d.x, p.y + d.y));
            }
        }
        return out;
    }

    private static IntSet tiles(Seq<Point2> area) {
        IntSet out = new IntSet();
        for (Point2 p : area) out.add(Point2.pack(p.x, p.y));
        return out;
    }

    private static boolean touches(Point2 p, IntSet goal) {
        for (Point2 d : Geometry.d4) if (goal.contains(Point2.pack(p.x + d.x, p.y + d.y))) return true;
        return false;
    }

    private boolean nextTo(Seq<Point2> area, Boolf<Building> what) {
        for (Point2 p : area) {
            for (Point2 d : Geometry.d4) {
                Building b = world.build(p.x + d.x, p.y + d.y);
                if (b != null && what.get(b)) return true;
            }
        }
        return false;
    }

    private boolean fits(Block block, int x, int y) {
        for (Point2 p : area(block, x, y)) if (used.contains(Point2.pack(p.x, p.y))) return false;
        return builder.free(unit, block, x, y);
    }

    /** Машина, выдающая ресурс, не должна касаться чужих лент. */
    private boolean fitsSource(Block block, int x, int y, IntSet goal) {
        if (!fits(block, x, y)) return false;
        for (Point2 p : area(block, x, y)) {
            for (Point2 d : Geometry.d4) if (belts.contains(Point2.pack(p.x + d.x, p.y + d.y))) return false;
        }
        return true;
    }

    private void reserve(Seq<Point2> area) {
        machineCount++;
        for (Point2 p : area) {
            used.add(Point2.pack(p.x, p.y));
            machines.put(Point2.pack(p.x, p.y), machineCount);
        }
    }

    private void release(Seq<Point2> area) {
        for (Point2 p : area) {
            used.remove(Point2.pack(p.x, p.y));
            machines.remove(Point2.pack(p.x, p.y), 0);
        }
    }

    private IntSet coreTiles() {
        return tiles(area(core.block, core.tileX(), core.tileY()));
    }

    private Seq<Point2> put(Block block, int x, int y, Object config) {
        Seq<Point2> area = area(block, x, y);
        reserve(area);
        plans.add(new BuildPlan(x, y, 0, block, config));
        return area;
    }

    private Seq<BuildPlan> route(Seq<Point2> source, IntSet goal) {
        return route(source, goal, Blocks.conveyor);
    }

    /** Поиск в ширину от машины-источника до клетки, принимающей груз. */
    private Seq<BuildPlan> route(Seq<Point2> source, IntSet goal, Block belt) {
        IntSet own = tiles(source);
        IntSet allowed = new IntSet();
        for (Point2 p : source) allowed.add(machines.get(Point2.pack(p.x, p.y), 0));
        for (var it = goal.iterator(); it.hasNext; ) allowed.add(machines.get(it.next(), 0));
        IntQueue queue = new IntQueue();
        IntIntMap parent = new IntIntMap();
        for (Point2 p : source) {
            for (Point2 d : Geometry.d4) {
                int x = p.x + d.x, y = p.y + d.y, pos = Point2.pack(x, y);
                if (!own.contains(pos) && !parent.containsKey(pos) && open(belt, x, y, allowed)) {
                    parent.put(pos, -1);
                    queue.addLast(pos);
                }
            }
        }
        IntIntMap jumps = new IntIntMap();
        while (queue.size > 0 && parent.size < 3000) {
            int pos = queue.removeFirst();
            int x = Point2.x(pos), y = Point2.y(pos);
            // первая же клетка у цели — конец пути: мимо приёмника лента не идёт
            for (Point2 d : Geometry.d4) {
                if (goal.contains(Point2.pack(x + d.x, y + d.y))) {
                    Seq<BuildPlan> out = builder.trace(parent, jumps, pos, Point2.pack(x + d.x, y + d.y), belt);
                    for (BuildPlan p : out) {
                        int at = Point2.pack(p.x, p.y);
                        // перекрёсток встаёт на место запланированного конвейера
                        if (p.block == Blocks.junction) {
                            plans.remove(o -> o.x == p.x && o.y == p.y);
                            planned.remove(at, 0);
                        } else if (belt == Blocks.conveyor) {
                            planned.put(at, p.rotation);
                        }
                        used.add(at);
                        belts.add(at);
                    }
                    return out;
                }
            }
            for (Point2 d : Geometry.d4) {
                int nx = x + d.x, ny = y + d.y;
                int junction = -1;
                if (belt == Blocks.conveyor && builder.crossable(unit, nx, ny, d, planned)) {
                    junction = Point2.pack(nx, ny);
                    nx += d.x;
                    ny += d.y;
                }
                int to = Point2.pack(nx, ny);
                if (!parent.containsKey(to) && open(belt, nx, ny, allowed)) {
                    parent.put(to, pos);
                    if (junction != -1) jumps.put(to, junction);
                    queue.addLast(to);
                }
            }
        }
        return null;
    }

    private boolean open(Block belt, int x, int y, IntSet allowed) {
        if (used.contains(Point2.pack(x, y)) || !builder.passable(unit, core, belt, x, y)) return false;
        for (Point2 d : Geometry.d4) {
            int machine = machines.get(Point2.pack(x + d.x, y + d.y), 0);
            if (machine != 0 && !allowed.contains(machine)) return false;
        }
        return true;
    }
}
