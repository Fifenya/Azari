package azari;

import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.math.Mathf;
import arc.util.Time;
import azari.ai.AzariAI;
import mindustry.content.Items;
import mindustry.entities.bullet.BasicBulletType;
import mindustry.entities.pattern.ShootSpread;
import mindustry.gen.Bullet;
import mindustry.gen.Unit;
import mindustry.gen.UnitEntity;
import mindustry.graphics.Drawf;
import mindustry.type.*;
import mindustry.world.Block;
import mindustry.world.blocks.production.GenericCrafter;

import static mindustry.type.ItemStack.with;

/** Всё, что мод добавляет в игру: поколения Азари, Азарит, синтезатор и реконструкторы. */
public class Content {
    public static final int TIERS = 5;
    /** Поколения, индекс 0 — Т1. */
    public static final UnitType[] units = new UnitType[TIERS];
    /** Реконструкторы, индекс 0 — в Т2. */
    public static final Block[] reconstructors = new Block[TIERS - 1];
    public static Item azarite;
    public static Block synthesizer;

    public static boolean isCompanion(UnitType type) {
        for (UnitType t : units) if (t == type) return true;
        return false;
    }

    public static void load() {
        azarite = new Item("azarite", Look.TEAL) {{
            cost = 2f;
            hardness = 5;
            alwaysUnlocked = true;
        }};

        synthesizer = new GenericCrafter("synthesizer") {{
            requirements(Category.crafting, with(Items.copper, 80, Items.lead, 60, Items.silicon, 50, Items.titanium, 40));
            size = 2;
            craftTime = 120f;
            outputItem = new ItemStack(azarite, 1);
            consumeItems(with(Items.graphite, 2, Items.silicon, 2, Items.titanium, 1));
            consumePower(1.5f);
            alwaysUnlocked = true;
        }};

        reconstructors[0] = new Upgrader("reconstructor-2", 2, 0f,
                with(Items.copper, 80, Items.lead, 80, Items.silicon, 40),
                with(Items.copper, 100, Items.lead, 100, Items.silicon, 60));
        reconstructors[1] = new Upgrader("reconstructor-3", 3, 0f,
                with(Items.lead, 150, Items.silicon, 80, Items.titanium, 80),
                with(Items.silicon, 120, Items.titanium, 100, azarite, 20));
        reconstructors[2] = new Upgrader("reconstructor-4", 4, 2f,
                with(Items.silicon, 150, Items.titanium, 150, Items.thorium, 80),
                with(Items.titanium, 150, Items.plastanium, 60, azarite, 60));
        reconstructors[3] = new Upgrader("reconstructor-5", 5, 4f,
                with(Items.titanium, 250, Items.thorium, 150, Items.plastanium, 100),
                with(Items.surgeAlloy, 80, Items.phaseFabric, 60, azarite, 120));

        for (int i = 0; i < TIERS; i++) units[i] = companion(i + 1);
    }

    private static UnitType companion(int tier) {
        int up = tier - 1;
        return new UnitType(tier == 1 ? "companion" : "companion-t" + tier) {
            @Override
            public void update(Unit unit) {
                super.update(unit);
                Look.update(unit);
            }

            @Override
            public void draw(Unit unit) {
                super.draw(unit);
                Look.drawHat(unit);
            }

            {
                constructor = UnitEntity::create;
                controller = u -> new AzariAI();
                flying = true;
                lowAltitude = true;
                speed = 2.6f + 0.4f * up;
                accel = 0.08f + 0.01f * up;
                drag = 0.05f;
                rotateSpeed = 12f + 2f * up;
                health = 200f + 250f * up;
                hitSize = 8f + up * 1.5f;
                engineOffset = 6f + up;
                engineSize = 2.5f + 0.4f * up;
                itemCapacity = 30 + 10 * up;
                mineTier = tier >= 3 ? 2 : 1;
                mineSpeed = 3.5f + 1.5f * up;
                buildSpeed = 0.6f + 0.35f * up;
                fogRadius = 0f;
                drawMinimap = false;
                // не толкается с юнитом игрока: иначе физика отпихивает её при сближении
                physics = false;
                isEnemy = false;
                useUnitCap = false;
                targetable = false;
                hittable = false;
                playerControllable = false;
                logicControllable = false;
                allowedInPayloads = false;
                createWreck = false;
                createScorch = false;
                hidden = true;
                alwaysUnlocked = true;
                engineColor = Look.TEAL;
                trailColor = Look.TEAL;
                trailLength = 7 + 2 * up;
                weapons.add(tier < 3 ? blaster(tier) : starfall(tier));
            }
        };
    }

    private static Weapon blaster(int tier) {
        return new Weapon() {{
            x = 0f;
            y = 2f;
            mirror = false;
            reload = tier == 1 ? 25f : 18f;
            bullet = new BasicBulletType(3f, tier == 1 ? 9f : 15f) {{
                lifetime = 50f;
                buildingDamageMultiplier = 0.1f;
                frontColor = Color.white;
                backColor = trailColor = hitColor = Look.TEAL;
            }};
        }};
    }

    /** Собственное оружие с Т3: самонаводящиеся звёзды, на Т5 — с молниями. */
    private static Weapon starfall(int tier) {
        return new Weapon() {{
            x = 0f;
            y = 3f;
            mirror = false;
            reload = 34f - 4f * (tier - 3);
            shoot = new ShootSpread(tier, 11f);
            bullet = new BasicBulletType(3.6f, 16f + 9f * (tier - 3)) {
                @Override
                public void draw(Bullet b) {
                    drawTrail(b);
                    float spin = Time.time * 6f + b.id * 31;
                    float size = 6f + (tier - 3) * 1.5f + Mathf.absin(b.time, 3f, 1f);
                    Draw.color(Look.TEAL);
                    for (int i = 0; i < 4; i++) Drawf.tri(b.x, b.y, size * 0.6f, size, spin + i * 90f);
                    Draw.color(Look.SPARK);
                    for (int i = 0; i < 4; i++) Drawf.tri(b.x, b.y, size * 0.3f, size * 0.5f, spin + i * 90f);
                    Draw.reset();
                }

                {
                    lifetime = 55f;
                    homingPower = 0.09f;
                    homingRange = 90f;
                    pierce = true;
                    pierceCap = tier - 1;
                    trailLength = 8;
                    trailWidth = 1.8f;
                    buildingDamageMultiplier = 0.1f;
                    trailColor = hitColor = Look.TEAL;
                    if (tier >= 4) {
                        splashDamage = 14f * (tier - 3);
                        splashDamageRadius = 22f;
                    }
                    if (tier >= 5) {
                        lightning = 2;
                        lightningLength = 7;
                        lightningDamage = 14f;
                        lightningColor = Look.TEAL;
                    }
                }
            };
        }};
    }
}
