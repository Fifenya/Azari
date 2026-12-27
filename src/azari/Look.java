package azari;

import arc.Core;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.graphics.g2d.TextureRegion;
import arc.math.Angles;
import arc.math.Mathf;
import arc.util.Time;
import mindustry.entities.Effect;
import mindustry.gen.Unit;
import mindustry.graphics.Layer;

import java.time.LocalDate;
import java.time.Month;

/** Внешность: фирменные эффекты в стиле игры и праздничная шапочка. */
public class Look {
    public static final Color TEAL = Color.valueOf("57cdbe"), DEEP = Color.valueOf("3aa09c"), SPARK = Color.valueOf("ffdd78");

    public static Effect trail, speak, appear, work, snow;
    private static TextureRegion hat;

    public static void load() {
        trail = new Effect(30f, e -> {
            Draw.color(TEAL, DEEP, e.fin());
            Fill.square(e.x, e.y, 1.6f * e.fout(), 45f);
        });
        speak = new Effect(24f, e -> {
            Draw.color(Color.white, TEAL, e.fin());
            Lines.stroke(2f * e.fout());
            Lines.square(e.x, e.y, 5f + e.finpow() * 9f, 45f);
        });
        appear = new Effect(45f, e -> {
            Draw.color(SPARK, TEAL, e.fin());
            Lines.stroke(2.5f * e.fout());
            Lines.circle(e.x, e.y, 4f + e.finpow() * 22f);
            Angles.randLenVectors(e.id, 10, 6f + e.finpow() * 26f, (x, y) -> Fill.square(e.x + x, e.y + y, 2.4f * e.fout(), 45f));
        });
        work = new Effect(28f, e -> {
            Draw.color(SPARK, TEAL, e.fin());
            Lines.stroke(e.fout() * 1.2f);
            Angles.randLenVectors(e.id, 4, 3f + e.finpow() * 12f, (x, y) -> Lines.lineAngle(e.x + x, e.y + y, Mathf.angle(x, y), e.fout() * 3f));
        });
        snow = new Effect(90f, e -> {
            Draw.color(Color.white, TEAL, e.fin() * 0.4f);
            Draw.alpha(e.fout());
            Fill.circle(e.x + Mathf.sin(e.time + e.id * 7, 12f, 2.5f), e.y - e.fin() * 14f, 0.8f);
        });
    }

    /** Декабрь и первые две недели января. */
    public static boolean holidays() {
        LocalDate today = LocalDate.now();
        return today.getMonth() == Month.DECEMBER || (today.getMonth() == Month.JANUARY && today.getDayOfMonth() <= 14);
    }

    private static boolean chance(float everyTicks) {
        return Mathf.chanceDelta(1f / everyTicks);
    }

    /** Вызывается каждый кадр и у хоста, и у гостя. */
    public static void update(Unit unit) {
        if (mindustry.Vars.headless) return;
        if (unit.vel.len() > 0.6f && chance(5f)) trail.at(unit.x + Mathf.range(2f), unit.y + Mathf.range(2f));
        if (unit.activelyBuilding() && chance(8f)) work.at(unit.x, unit.y);
        if (holidays() && chance(22f)) snow.at(unit.x + Mathf.range(11f), unit.y + Mathf.range(6f) + 6f);
    }

    public static void drawHat(Unit unit) {
        if (!holidays() || !Core.settings.getBool("azari-hat", true)) return;
        if (hat == null) hat = Core.atlas.find("azari-hat");
        if (!hat.found()) return;
        Draw.z(Layer.flyingUnit + 1f);
        // шапочка держится прямо и чуть покачивается
        Draw.rect(hat, unit.x + 1f, unit.y + 4.5f + Mathf.absin(14f, 0.4f), 10f, 10f, Mathf.sin(Time.time, 22f, 6f));
        Draw.reset();
    }
}
