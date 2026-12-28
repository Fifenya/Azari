package azari.ai;

import arc.Core;
import arc.math.Mathf;
import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.struct.IntIntMap;
import arc.struct.IntQueue;
import arc.struct.IntSet;
import arc.struct.Seq;
import mindustry.content.Blocks;
import mindustry.entities.units.BuildPlan;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.Tile;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.distribution.Conveyor;
import mindustry.world.blocks.distribution.Junction;
import mindustry.world.blocks.production.Drill;

import static mindustry.Vars.*;

/** Собственные стройки Азари: добыча с конвейером в ядро и небольшой пост обороны. */
public class Builder {
    private static final int MAX_DRILLS = 4, MAX_TURRETS = 2, MAX_PATH = 40;

    public static class Project {
        public final boolean turret;
        /** Линия по просьбе или улучшение. */
        public boolean factory;
        /** Это доска с отчётом. */
        public boolean note;
        /** Ещё не построенные блоки по порядку. */
        public final Seq<BuildPlan> left = new Seq<>();

        Project(boolean turret) {
            this.turret = turret;
        }
    }

    /** Что она сама поставила и что игрок снёс: туда она больше не лезет. */
    public final IntSet mine = new IntSet(), rejected = new IntSet();
    private int drills, turrets;

    public void reset() {
        mine.clear();
        rejected.clear();
        drills = turrets = 0;
    }

    public Project plan(Unit unit, boolean canDefend) {
        Building core = unit.closestCore();
        if (core == null || !Core.settings.getBool("azari-build", true)) return null;
        Project project = null;
        if (canDefend && turrets < MAX_TURRETS && (drills >= 1 || Mathf.chance(0.3f))) project = turretPost(unit, core, false);
        if (project == null && drills < MAX_DRILLS) project = drillLine(unit, core);
        return project != null && affordable(core, project) ? project : null;
    }

    /** Проект принят к работе. */
    public void started(Project project) {
        if (project.factory || project.note) return;
        if (project.turret) turrets++;
        else drills++;
    }

    private boolean affordable(Building core, Project project) {
        if (state.rules.infiniteResources || core.team.rules().infiniteResources) return true;
        arc.struct.ObjectIntMap<Item> need = new arc.struct.ObjectIntMap<>();
        for (BuildPlan p : project.left) {
            for (ItemStack s : p.block.requirements) need.increment(s.item, Mathf.ceil(s.amount * state.rules.buildCostMultiplier));
        }
        for (var e : need) if (core.items.get(e.key) < e.value + azari.Mode.current().reserve()) return false;
        return true;
    }

    public boolean allowed(Block block) {
        return !state.rules.isBanned(block) && block.environmentBuildable() && block.unlockedNowHost();
    }

    /** Свободно ли место: можно строить, игрок сюда не целится и раньше не сносил. */
    boolean free(Unit unit, Block block, int x, int y) {
        if (!Build.validPlace(block, unit.team, x, y, 0)) return false;
        int low = -(block.size - 1) / 2, high = block.size / 2;
        for (int dx = low; dx <= high; dx++) {
            for (int dy = low; dy <= high; dy++) {
                if (rejected.contains(Point2.pack(x + dx, y + dy))) return false;
                if (player != null && !player.dead()) {
                    for (BuildPlan p : player.unit().plans) {
                        if (Math.abs(p.x - x - dx) <= 1 && Math.abs(p.y - y - dy) <= 1) return false;
                    }
                }
            }
        }
        return true;
    }

    /** Нет ли рядом чужих построек, чтобы не лить ресурсы в линии игрока. */
    /** Соседняя лента или перекрёсток, которые ничего не высыплют на клетку (x, y). */
    private boolean harmless(Building b, int x, int y) {
        if (Math.abs(b.tileX() - x) + Math.abs(b.tileY() - y) != 1) return true;
        int towards = rotation(x - b.tileX(), y - b.tileY());
        if (b.block instanceof Conveyor) return b.rotation != towards;
        if (b.block instanceof Junction) {
            // перекрёсток пропускает насквозь: опасен, если с другой стороны в него входит лента
            Building far = world.build(2 * b.tileX() - x, 2 * b.tileY() - y);
            return far == null || !(far.block instanceof Conveyor) || far.rotation != towards;
        }
        return false;
    }

    /** Направление ленты на клетке: из своего плана или уже стоящей; -1, если ленты нет. */
    private int beltAt(Unit unit, int x, int y, IntIntMap planned) {
        int own = planned == null ? -1 : planned.get(Point2.pack(x, y), -1);
        if (own != -1) return own;
        Building b = world.build(x, y);
        return b != null && b.team == unit.team && b.block instanceof Conveyor ? b.rotation : -1;
    }

    /**
     * Можно ли пересечь ленту на клетке (x, y), двигаясь в сторону d: нужен прямой участок поперёк пути,
     * иначе перекрёсток разорвал бы чужой поворот или слияние.
     */
    boolean crossable(Unit unit, int x, int y, Point2 d, IntIntMap planned) {
        if (!allowed(Blocks.junction)) return false;
        int rot = beltAt(unit, x, y, planned);
        if (rot == -1 || (d.x != 0) != (rot % 2 == 1)) return false;
        Point2 along = Geometry.d4[rot];
        int ahead = beltAt(unit, x + along.x, y + along.y, planned);
        return beltAt(unit, x - along.x, y - along.y, planned) == rot && ahead != -1 && ahead != (rot + 2) % 4
                && free(unit, Blocks.junction, x, y);
    }

    /**
     * Ленты от клетки pos назад по дереву поиска, с перекрёстками там, где путь перепрыгнул чужую линию.
     * Порядок: от источника к приёмнику.
     */
    Seq<BuildPlan> trace(IntIntMap parent, IntIntMap jumps, int pos, int next, Block belt) {
        Seq<BuildPlan> out = new Seq<>();
        for (int at = pos; at != -1; at = parent.get(at, -1)) {
            int ax = Point2.x(at), ay = Point2.y(at);
            out.add(new BuildPlan(ax, ay, rotation(Point2.x(next) - ax, Point2.y(next) - ay), belt));
            next = at;
            int junction = jumps.get(at, -1);
            if (junction != -1) {
                out.add(new BuildPlan(Point2.x(junction), Point2.y(junction), 0, Blocks.junction));
                next = junction;
            }
        }
        out.reverse();
        return out;
    }

    /** Уже стоящий потребитель, к которому как раз ведётся труба. */
    Building feeding;

    private boolean alone(int x, int y, Block block) {
        int low = -(block.size - 1) / 2 - 1, high = block.size / 2 + 1;
        for (int dx = low; dx <= high; dx++) {
            for (int dy = low; dy <= high; dy++) {
                if ((dx == low || dx == high) && (dy == low || dy == high)) continue;
                Building b = world.build(x + dx, y + dy);
                if (b != null && b != feeding && !(b.block instanceof mindustry.world.blocks.storage.CoreBlock)
                        && !(block instanceof Conveyor && harmless(b, x, y))) return false;
            }
        }
        return true;
    }

    /** Итог расчёта добычи по просьбе: проект и сколько буров влезло бы и по карману. */
    public static class MinePlan {
        public Project project;
        public int drills, possible;
        /** Чего не хватает до полной схемы, словами. */
        public String missing = "";
        /** Ситуация для реплики, если проекта нет. */
        public String problem;
    }

    /** Буры без энергии, от быстрого к простому. */
    private Seq<Drill> drillsFor(Item item) {
        return Seq.with((Drill) Blocks.pneumaticDrill, (Drill) Blocks.mechanicalDrill).select(d -> d.tier >= item.hardness && allowed(d));
    }

    /**
     * Самая производительная схема без энергии: прямой конвейер вдоль залежи, буры 2×2 по обе стороны,
     * каждый захватывает как можно больше нужной руды, затем лента до ядра.
     */
    public MinePlan mine(Unit unit, Item item) {
        MinePlan result = new MinePlan();
        Building core = unit.closestCore();
        if (core == null || !allowed(Blocks.conveyor)) {
            result.problem = "mineNoOre";
            return result;
        }
        Seq<Drill> types = drillsFor(item);
        if (types.isEmpty()) {
            result.problem = "mineNoDrill";
            return result;
        }

        for (Drill drill : types) {
            Seq<BuildPlan> full = layout(unit, core, item, drill);
            if (full == null) {
                result.problem = "mineNoOre";
                return result;
            }
            int possible = full.count(p -> p.block == drill);
            // сколько буров по карману: убираем самые дальние по ходу ленты
            Seq<BuildPlan> fit = full.copy();
            while (fit.count(p -> p.block == drill) > 0 && !missing(core, fit).isEmpty()) trim(fit, drill);
            int drills = fit.count(p -> p.block == drill);
            // быстрый бур берём, только если на него хватает целиком; иначе простой
            if (drill != types.peek() && drills < possible) continue;

            result.possible = possible;
            result.drills = drills;
            if (drills == 0) {
                Seq<BuildPlan> one = full.copy();
                while (one.count(p -> p.block == drill) > 1) trim(one, drill);
                result.missing = missing(core, one);
                result.problem = "mineNoRes";
                return result;
            }
            result.missing = missing(core, full);
            result.project = new Project(false);
            result.project.left.addAll(fit);
            return result;
        }
        result.problem = "mineNoOre";
        return result;
    }

    /** Порядок в плане: сначала лента от ядра, потом буры от ближнего к дальнему. */
    private void trim(Seq<BuildPlan> plans, Block drill) {
        int last = -1;
        for (int i = 0; i < plans.size; i++) if (plans.get(i).block == drill) last = i;
        if (last >= 0) plans.remove(last);
        // хвост ленты за последним буром не нужен
        int keep = -1;
        for (BuildPlan d : plans) {
            if (d.block != drill) continue;
            for (int i = 0; i < plans.size; i++) {
                BuildPlan c = plans.get(i);
                if (c.block == Blocks.conveyor && touches(d, c.x, c.y)) {
                    keep = Math.max(keep, i);
                    break;
                }
            }
        }
        for (int i = plans.size - 1; i > keep; i--) if (plans.get(i).block == Blocks.conveyor) plans.remove(i);
    }

    private static boolean touches(BuildPlan drill, int x, int y) {
        boolean alongX = x >= drill.x && x <= drill.x + 1, alongY = y >= drill.y && y <= drill.y + 1;
        return (alongX && (y == drill.y - 1 || y == drill.y + 2)) || (alongY && (x == drill.x - 1 || x == drill.x + 2));
    }

    String missing(Building core, Seq<BuildPlan> plans) {
        if (state.rules.infiniteResources || core.team.rules().infiniteResources) return "";
        arc.struct.ObjectIntMap<Item> need = new arc.struct.ObjectIntMap<>();
        for (BuildPlan p : plans) {
            for (ItemStack s : p.block.requirements) need.increment(s.item, Mathf.ceil(s.amount * state.rules.buildCostMultiplier));
        }
        StringBuilder out = new StringBuilder();
        for (var e : need) {
            int lack = e.value - core.items.get(e.key);
            if (lack > 0) out.append(out.length() == 0 ? "" : ", ").append(e.key.localizedName).append(' ').append(lack);
        }
        return out.toString();
    }

    private Seq<BuildPlan> layout(Unit unit, Building core, Item item, Drill drill) {
        // залежи поблизости, склеенные из соседних клеток
        IntSet seen = new IntSet();
        Seq<Seq<Tile>> patches = new Seq<>();
        for (int dx = -70; dx <= 70; dx++) {
            for (int dy = -70; dy <= 70; dy++) {
                Tile start = world.tile(core.tileX() + dx, core.tileY() + dy);
                if (start == null || start.drop() != item || start.build != null || start.solid() || !seen.add(start.pos())) continue;
                Seq<Tile> patch = Seq.with(start);
                for (int i = 0; i < patch.size && patch.size < 200; i++) {
                    for (Point2 d : Geometry.d8) {
                        Tile n = patch.get(i).nearby(d.x, d.y);
                        if (n != null && n.drop() == item && n.build == null && !n.solid() && seen.add(n.pos())) patch.add(n);
                    }
                }
                patches.add(patch);
            }
        }
        patches.sort(p -> -p.size / (1f + p.first().dst(core) / tilesize / 40f));

        // из готовых схем берём ту, что даёт больше руды под бурами на единицу затрат
        Seq<BuildPlan> best = null;
        float bestValue = 0f;
        for (int i = 0; i < Math.min(patches.size, 10); i++) {
            Seq<BuildPlan> plan = trunk(unit, core, item, drill, patches.get(i));
            if (plan == null) continue;
            int ore = 0, belts = 0;
            for (BuildPlan p : plan) {
                if (p.block == drill) ore += covered(p.x, p.y, item);
                else belts++;
            }
            float value = ore / (1f + belts / 30f);
            if (value > bestValue) {
                bestValue = value;
                best = plan;
            }
        }
        return best;
    }

    private Seq<BuildPlan> trunk(Unit unit, Building core, Item item, Drill drill, Seq<Tile> patch) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = 0, maxY = 0;
        for (Tile t : patch) {
            minX = Math.min(minX, t.x);
            minY = Math.min(minY, t.y);
            maxX = Math.max(maxX, t.x);
            maxY = Math.max(maxY, t.y);
        }
        int bestScore = 0;
        Seq<Point2> bestLine = null;
        Seq<BuildPlan> bestDrills = null;
        for (int axis = 0; axis < 2; axis++) {
            boolean horizontal = axis == 0;
            int from = horizontal ? minX : minY, to = horizontal ? maxX : maxY;
            for (int offset = (horizontal ? minY : minX) - 1; offset <= (horizontal ? maxY : maxX) + 1; offset++) {
                // непрерывный отрезок свободных клеток под ленту
                Seq<Point2> line = new Seq<>();
                for (int at = from - 1; at <= to + 2; at++) {
                    int x = horizontal ? at : offset, y = horizontal ? offset : at;
                    if (at <= to + 1 && line.size < 20 && passable(unit, core, x, y)) {
                        line.add(new Point2(x, y));
                        continue;
                    }
                    if (line.isEmpty()) continue;
                    IntSet used = new IntSet();
                    for (Point2 p : line) used.add(Point2.pack(p.x, p.y));
                    Seq<BuildPlan> drills = new Seq<>();
                    int score = place(unit, item, drill, line, horizontal, used, drills);
                    if (score > bestScore) {
                        bestScore = score;
                        bestLine = line;
                        bestDrills = drills;
                    }
                    line = new Seq<>();
                }
            }
        }
        if (bestLine == null) return null;

        // ресурс должен ехать к тому концу, что ближе к ядру
        Point2 a = bestLine.first(), b = bestLine.peek();
        if (core.dst2(a.x * tilesize, a.y * tilesize) < core.dst2(b.x * tilesize, b.y * tilesize)) bestLine.reverse();
        Point2 end = bestLine.peek();

        IntSet blocked = new IntSet();
        for (Point2 p : bestLine) blocked.add(Point2.pack(p.x, p.y));
        for (BuildPlan d : bestDrills) {
            for (int dx = 0; dx < 2; dx++) for (int dy = 0; dy < 2; dy++) blocked.add(Point2.pack(d.x + dx, d.y + dy));
        }
        Seq<BuildPlan> road = route(unit, core, end, blocked);
        if (road == null) return null;

        Seq<BuildPlan> result = new Seq<>(road);
        result.reverse(); // от ядра к залежи
        for (int i = bestLine.size - 2; i >= 0; i--) {
            Point2 p = bestLine.get(i), next = bestLine.get(i + 1);
            result.add(new BuildPlan(p.x, p.y, rotation(next.x - p.x, next.y - p.y), Blocks.conveyor));
        }
        bestDrills.sort(d -> Mathf.dst2(d.x, d.y, end.x, end.y));
        result.addAll(bestDrills);
        return result;
    }

    /** Жадно ставит буры вдоль ленты; возвращает число клеток руды под ними. */
    private int place(Unit unit, Item item, Drill drill, Seq<Point2> line, boolean horizontal, IntSet used, Seq<BuildPlan> out) {
        Seq<int[]> spots = new Seq<>();
        for (Point2 p : line) {
            for (int side : new int[]{-2, 1}) {
                for (int shift = -1; shift <= 0; shift++) {
                    int x = horizontal ? p.x + shift : p.x + side, y = horizontal ? p.y + side : p.y + shift;
                    int ore = covered(x, y, item);
                    if (ore > 0) spots.add(new int[]{x, y, ore});
                }
            }
        }
        spots.sort(s -> -s[2]);
        int score = 0;
        for (int[] s : spots) {
            if (out.size >= 12) break; // больше одна лента не увезёт
            boolean clear = true;
            for (int dx = 0; dx < 2; dx++) for (int dy = 0; dy < 2; dy++) clear &= !used.contains(Point2.pack(s[0] + dx, s[1] + dy));
            if (!clear || !free(unit, drill, s[0], s[1]) || !alone(s[0], s[1], drill)) continue;
            for (int dx = 0; dx < 2; dx++) for (int dy = 0; dy < 2; dy++) used.add(Point2.pack(s[0] + dx, s[1] + dy));
            out.add(new BuildPlan(s[0], s[1], 0, drill));
            score += s[2];
        }
        return score;
    }

    /** Клеток нужной руды под буром; 0, если он стал бы копать что-то другое. */
    int covered(int x, int y, Item item) {
        int wanted = 0, other = 0;
        for (int dx = 0; dx < 2; dx++) {
            for (int dy = 0; dy < 2; dy++) {
                Tile t = world.tile(x + dx, y + dy);
                if (t == null || t.drop() == null) continue;
                if (t.drop() == item) wanted++;
                else other++;
            }
        }
        return wanted > other ? wanted : 0;
    }

    /** Лента от конца магистрали до ядра. Первый элемент — сам конец. */
    private Seq<BuildPlan> route(Unit unit, Building core, Point2 start, IntSet blocked) {
        IntQueue queue = new IntQueue();
        IntIntMap parent = new IntIntMap();
        int origin = Point2.pack(start.x, start.y);
        parent.put(origin, -1);
        queue.addLast(origin);
        IntIntMap jumps = new IntIntMap();
        while (queue.size > 0 && parent.size < 4000) {
            int pos = queue.removeFirst();
            int x = Point2.x(pos), y = Point2.y(pos);
            for (Point2 d : Geometry.d4) {
                if (world.build(x + d.x, y + d.y) == core) {
                    // первый элемент должен быть концом магистрали
                    return trace(parent, jumps, pos, Point2.pack(x + d.x, y + d.y), Blocks.conveyor);
                }
                int nx = x + d.x, ny = y + d.y;
                int junction = -1;
                if (crossable(unit, nx, ny, d, null) && !blocked.contains(Point2.pack(nx, ny))) {
                    junction = Point2.pack(nx, ny);
                    nx += d.x;
                    ny += d.y;
                }
                int to = Point2.pack(nx, ny);
                if (!parent.containsKey(to) && !blocked.contains(to) && passable(unit, core, nx, ny)) {
                    parent.put(to, pos);
                    if (junction != -1) jumps.put(to, junction);
                    queue.addLast(to);
                }
            }
        }
        return null;
    }

    /** Блок «Сообщение» с отчётом рядом с ядром, если на него хватает. */
    public Project note(Unit unit, String text) {
        Building core = unit.closestCore();
        Block block = Blocks.message;
        if (core == null || !Core.settings.getBool("azari-build", true) || !allowed(block)) return null;
        for (int radius = 4; radius <= 10; radius++) {
            for (int i = 0; i < 24; i++) {
                int x = core.tileX() + Mathf.round(Mathf.cosDeg(i * 15f - 90f) * radius);
                int y = core.tileY() + Mathf.round(Mathf.sinDeg(i * 15f - 90f) * radius);
                if (!free(unit, block, x, y) || !alone(x, y, block)) continue;
                Project project = new Project(false);
                project.note = true;
                project.left.add(new BuildPlan(x, y, 0, block, text));
                return missing(core, project.left).isEmpty() ? project : null;
            }
        }
        return null;
    }

    /** Турель по прямой просьбе: без лимита и запаса, но по карману. */
    public Project requestedTurret(Unit unit) {
        Building core = unit.closestCore();
        Project p = core == null ? null : turretPost(unit, core, true);
        return p != null && missing(core, p.left).isEmpty() ? p : null;
    }

    private Project drillLine(Unit unit, Building core) {
        Block drill = Blocks.mechanicalDrill, conveyor = Blocks.conveyor;
        if (!allowed(drill) || !allowed(conveyor)) return null;

        Seq<Tile> spots = new Seq<>();
        for (int dx = -30; dx <= 30; dx++) {
            for (int dy = -30; dy <= 30; dy++) {
                Tile t = world.tile(core.tileX() + dx, core.tileY() + dy);
                if (t != null && oreUnder(t, (Drill) drill) >= 2 && free(unit, drill, t.x, t.y) && alone(t.x, t.y, drill)) spots.add(t);
            }
        }
        // ближние и богатые руды — в первую очередь, с долей «настроения»
        spots.sort(t -> t.dst(core) / tilesize - oreUnder(t, (Drill) drill) * 3f + Mathf.random(6f));
        for (int i = 0; i < Math.min(spots.size, 12); i++) {
            Tile spot = spots.get(i);
            Seq<BuildPlan> path = path(unit, core, spot);
            if (path == null) continue;
            Project project = new Project(false);
            project.left.add(new BuildPlan(spot.x, spot.y, 0, drill));
            project.left.addAll(path);
            return project;
        }
        return null;
    }

    private int oreUnder(Tile t, Drill drill) {
        int count = 0;
        for (int dx = 0; dx < 2; dx++) {
            for (int dy = 0; dy < 2; dy++) {
                Tile o = world.tile(t.x + dx, t.y + dy);
                Item item = o == null ? null : o.drop();
                if (item == mindustry.content.Items.copper || item == mindustry.content.Items.lead) count++;
            }
        }
        return count;
    }

    /** Поиск в ширину от бура до ядра. */
    private Seq<BuildPlan> path(Unit unit, Building core, Tile drill) {
        IntQueue queue = new IntQueue();
        IntIntMap parent = new IntIntMap(), depth = new IntIntMap();
        int[][] around = {{-1, 0}, {-1, 1}, {2, 0}, {2, 1}, {0, -1}, {1, -1}, {0, 2}, {1, 2}};
        for (int[] a : around) {
            int x = drill.x + a[0], y = drill.y + a[1];
            if (world.build(x, y) == core) return new Seq<>(); // бур вплотную к ядру
            if (passable(unit, core, x, y)) {
                parent.put(Point2.pack(x, y), -1);
                queue.addLast(Point2.pack(x, y));
            }
        }
        IntIntMap jumps = new IntIntMap();
        IntSet inside = new IntSet();
        for (int dx = 0; dx < 2; dx++) for (int dy = 0; dy < 2; dy++) inside.add(Point2.pack(drill.x + dx, drill.y + dy));
        while (queue.size > 0) {
            int pos = queue.removeFirst();
            int x = Point2.x(pos), y = Point2.y(pos);
            for (Point2 d : Geometry.d4) {
                if (world.build(x + d.x, y + d.y) == core) return trace(parent, jumps, pos, Point2.pack(x + d.x, y + d.y), Blocks.conveyor);
                int nx = x + d.x, ny = y + d.y;
                int junction = -1;
                if (crossable(unit, nx, ny, d, null)) {
                    junction = Point2.pack(nx, ny);
                    nx += d.x;
                    ny += d.y;
                }
                int to = Point2.pack(nx, ny);
                if (!inside.contains(to) && !parent.containsKey(to) && depth.get(pos, 0) < MAX_PATH && passable(unit, core, nx, ny)) {
                    parent.put(to, pos);
                    depth.put(to, depth.get(pos, 0) + 1);
                    if (junction != -1) jumps.put(to, junction);
                    queue.addLast(to);
                }
            }
        }
        return null;
    }

    private boolean passable(Unit unit, Building core, int x, int y) {
        return passable(unit, core, Blocks.conveyor, x, y);
    }

    boolean passable(Unit unit, Building core, Block belt, int x, int y) {
        return free(unit, belt, x, y) && alone(x, y, belt);
    }

    static int rotation(int dx, int dy) {
        return dx > 0 ? 0 : dy > 0 ? 1 : dx < 0 ? 2 : 3;
    }

    /** Турель со стеночкой со стороны, откуда приходят волны. */
    private Project turretPost(Unit unit, Building core, boolean asked) {
        Block turret = Blocks.duo, wall = Blocks.copperWall;
        if (!allowed(turret) || !allowed(wall) || spawner.getSpawns().isEmpty()) return null;
        int near = indexer.findTile(unit.team, core.x, core.y, 20f * tilesize, b -> b instanceof Turret.TurretBuild) == null ? 0 : 1;
        if (!asked && near > 0 && Mathf.chance(0.5f)) return null;

        Tile spawn = spawner.getSpawns().min(t -> t.dst2(core));
        float angle = arc.math.Angles.angle(core.x, core.y, spawn.worldx(), spawn.worldy());
        for (int attempt = 0; attempt < 30; attempt++) {
            float a = angle + Mathf.range(35f), dist = Mathf.random(8f, 16f);
            int x = core.tileX() + Mathf.round(Mathf.cosDeg(a) * dist), y = core.tileY() + Mathf.round(Mathf.sinDeg(a) * dist);
            if (!free(unit, turret, x, y) || !alone(x, y, turret)) continue;
            Project project = new Project(true);
            project.left.add(new BuildPlan(x, y, 0, turret));
            int fx = x + Mathf.round(Mathf.cosDeg(a) * 2f), fy = y + Mathf.round(Mathf.sinDeg(a) * 2f);
            boolean horizontal = Math.abs(Mathf.sinDeg(a)) > Math.abs(Mathf.cosDeg(a));
            for (int i = -1; i <= 1; i++) {
                int wx = fx + (horizontal ? i : 0), wy = fy + (horizontal ? 0 : i);
                if (free(unit, wall, wx, wy)) project.left.add(new BuildPlan(wx, wy, 0, wall));
            }
            return project;
        }
        return null;
    }
}
