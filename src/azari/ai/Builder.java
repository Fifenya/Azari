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
import mindustry.world.blocks.production.Drill;

import static mindustry.Vars.*;

/** Собственные стройки Азари: добыча с конвейером в ядро и небольшой пост обороны. */
public class Builder {
    /** Сколько каждого ресурса она обязана оставить в ядре. */
    private static final int RESERVE = 100;
    private static final int MAX_DRILLS = 4, MAX_TURRETS = 2, MAX_PATH = 40;

    public static class Project {
        public final boolean turret;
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
        if (canDefend && turrets < MAX_TURRETS && (drills >= 1 || Mathf.chance(0.3f))) project = turretPost(unit, core);
        if (project == null && drills < MAX_DRILLS) project = drillLine(unit, core);
        return project != null && affordable(core, project) ? project : null;
    }

    /** Проект принят к работе. */
    public void started(Project project) {
        if (project.turret) turrets++;
        else drills++;
    }

    private boolean affordable(Building core, Project project) {
        if (state.rules.infiniteResources || core.team.rules().infiniteResources) return true;
        arc.struct.ObjectIntMap<Item> need = new arc.struct.ObjectIntMap<>();
        for (BuildPlan p : project.left) {
            for (ItemStack s : p.block.requirements) need.increment(s.item, Mathf.ceil(s.amount * state.rules.buildCostMultiplier));
        }
        for (var e : need) if (core.items.get(e.key) < e.value + RESERVE) return false;
        return true;
    }

    public boolean allowed(Block block) {
        return !state.rules.isBanned(block) && block.environmentBuildable() && block.unlockedNowHost();
    }

    /** Свободно ли место: можно строить, игрок сюда не целится и раньше не сносил. */
    private boolean free(Unit unit, Block block, int x, int y) {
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
    private boolean alone(int x, int y, Block block) {
        int low = -(block.size - 1) / 2 - 1, high = block.size / 2 + 1;
        for (int dx = low; dx <= high; dx++) {
            for (int dy = low; dy <= high; dy++) {
                if ((dx == low || dx == high) && (dy == low || dy == high)) continue;
                Building b = world.build(x + dx, y + dy);
                if (b != null && !(b.block instanceof mindustry.world.blocks.storage.CoreBlock)) return false;
            }
        }
        return true;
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
        while (queue.size > 0) {
            int pos = queue.removeFirst();
            int x = Point2.x(pos), y = Point2.y(pos);
            for (Point2 d : Geometry.d4) {
                if (world.build(x + d.x, y + d.y) == core) {
                    Seq<BuildPlan> result = new Seq<>();
                    int next = Point2.pack(x + d.x, y + d.y);
                    for (int at = pos; at != -1; at = parent.get(at, -1)) {
                        int ax = Point2.x(at), ay = Point2.y(at);
                        result.add(new BuildPlan(ax, ay, rotation(Point2.x(next) - ax, Point2.y(next) - ay), Blocks.conveyor));
                        next = at;
                    }
                    result.reverse();
                    return result;
                }
                int nx = x + d.x, ny = y + d.y, to = Point2.pack(nx, ny);
                boolean insideDrill = nx >= drill.x && nx <= drill.x + 1 && ny >= drill.y && ny <= drill.y + 1;
                if (!insideDrill && !parent.containsKey(to) && depth.get(pos, 0) < MAX_PATH && passable(unit, core, nx, ny)) {
                    parent.put(to, pos);
                    depth.put(to, depth.get(pos, 0) + 1);
                    queue.addLast(to);
                }
            }
        }
        return null;
    }

    private boolean passable(Unit unit, Building core, int x, int y) {
        return free(unit, Blocks.conveyor, x, y) && alone(x, y, Blocks.conveyor);
    }

    private static int rotation(int dx, int dy) {
        return dx > 0 ? 0 : dy > 0 ? 1 : dx < 0 ? 2 : 3;
    }

    /** Турель со стеночкой со стороны, откуда приходят волны. */
    private Project turretPost(Unit unit, Building core) {
        Block turret = Blocks.duo, wall = Blocks.copperWall;
        if (!allowed(turret) || !allowed(wall) || spawner.getSpawns().isEmpty()) return null;
        int near = indexer.findTile(unit.team, core.x, core.y, 20f * tilesize, b -> b instanceof Turret.TurretBuild) == null ? 0 : 1;
        if (near > 0 && Mathf.chance(0.5f)) return null;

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
